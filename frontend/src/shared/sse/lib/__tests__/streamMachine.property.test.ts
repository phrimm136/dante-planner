import fc from 'fast-check'
import { describe, expect, it } from 'vitest'

import { Duration, Instant } from '@/lib/time'
import { APP_STREAM_POLICY, commentStreamPolicy } from '../streamPolicies'
import {
  initialState,
  linkOf,
  step,
  wakeOf,
  type StreamEvent,
  type StreamPolicy,
  type StreamState,
} from '../streamMachine'

const RUNS = 300
const ORIGIN = Instant.ofMonotonicMs(0)
const MAX_SERVER_WAIT_MS = 120000
const MAX_GAP_MS = 60000
const FLOAT_ROUNDING_MS = 1e-6

interface Command {
  readonly event: StreamEvent
  readonly timing: 'onTime' | number
  readonly random: number
}

interface Frame {
  readonly now: number
  readonly state: StreamState
  readonly largestFloor: number
}

const serverWait = fc.integer({ min: 0, max: MAX_SERVER_WAIT_MS }).map(Duration.ofMs)

const event: fc.Arbitrary<StreamEvent> = fc.oneof(
  { arbitrary: fc.constant<StreamEvent>({ kind: 'wake' }), weight: 6 },
  { arbitrary: fc.constant<StreamEvent>({ kind: 'opened' }), weight: 4 },
  { arbitrary: fc.constant<StreamEvent>({ kind: 'bytes' }), weight: 4 },
  { arbitrary: fc.constant<StreamEvent>({ kind: 'closed' }), weight: 3 },
  {
    arbitrary: serverWait.map((wait): StreamEvent => ({ kind: 'retryDeclared', wait })),
    weight: 1,
  },
  {
    arbitrary: serverWait.map((floor): StreamEvent => ({ kind: 'rateLimited', floor })),
    weight: 2,
  },
  { arbitrary: fc.constant<StreamEvent>({ kind: 'notFound' }), weight: 1 },
  { arbitrary: fc.constant<StreamEvent>({ kind: 'unauthorized' }), weight: 1 },
)

const command: fc.Arbitrary<Command> = fc.record({
  event,
  timing: fc.oneof(fc.constant<'onTime'>('onTime'), fc.integer({ min: 0, max: MAX_GAP_MS })),
  random: fc.double({ min: 0, max: 1, noNaN: true }),
})

const policy: fc.Arbitrary<StreamPolicy> = fc.constantFrom(
  APP_STREAM_POLICY,
  commentStreamPolicy(() => {}),
)

const msOf = (instant: Instant) => instant.since(ORIGIN).toMs()

function wakeTarget(state: StreamState, streamPolicy: StreamPolicy, now: number): number {
  const wake = wakeOf(state, streamPolicy)
  return wake.kind === 'at' ? Math.max(now, msOf(wake.at)) : now
}

function linkId(state: StreamState): number {
  const link = linkOf(state)
  return link.kind === 'connection' ? link.id : 0
}

function simulate(streamPolicy: StreamPolicy, commands: readonly Command[]): readonly Frame[] {
  const first: Frame = { now: 0, state: initialState(streamPolicy, ORIGIN), largestFloor: 0 }
  return commands.reduce(
    (trace: readonly Frame[], { event: next, timing, random }) => {
      const last = trace.at(-1) ?? first
      const now =
        timing === 'onTime' ? wakeTarget(last.state, streamPolicy, last.now) : last.now + timing
      const { state } = step(
        last.state,
        next,
        { now: Instant.ofMonotonicMs(now), random },
        streamPolicy,
      )
      const floor = next.kind === 'rateLimited' ? next.floor.toMs() : 0
      return trace.concat([{ now, state, largestFloor: Math.max(last.largestFloor, floor) }])
    },
    [first],
  )
}

function pairs(trace: readonly Frame[]): readonly (readonly [Frame, Frame])[] {
  return trace.slice(1).flatMap((next, i) => {
    const previous = trace[i]
    return previous === undefined ? [] : [[previous, next] as const]
  })
}

const scenario = fc.tuple(policy, fc.array(command, { maxLength: 120 }))

describe('stream machine properties', () => {
  it('halted is absorbing', () => {
    fc.assert(
      fc.property(scenario, ([streamPolicy, commands]) => {
        const escapes = pairs(simulate(streamPolicy, commands)).filter(
          ([previous, next]) => previous.state.kind === 'halted' && next.state !== previous.state,
        )
        expect(escapes).toEqual([])
      }),
      { numRuns: RUNS },
    )
  })

  it('a running stream always has a wake time', () => {
    fc.assert(
      fc.property(scenario, ([streamPolicy, commands]) => {
        const sleepers = simulate(streamPolicy, commands).filter(
          ({ state }) =>
            (wakeOf(state, streamPolicy).kind === 'never') !== (state.kind === 'halted'),
        )
        expect(sleepers).toEqual([])
      }),
      { numRuns: RUNS },
    )
  })

  it('connection ids only grow', () => {
    fc.assert(
      fc.property(scenario, ([streamPolicy, commands]) => {
        const ids = simulate(streamPolicy, commands)
          .map((frame) => linkId(frame.state))
          .filter((id) => id > 0)
        ids.slice(1).forEach((id, i) => {
          expect(id).toBeGreaterThanOrEqual(ids[i] ?? 0)
        })
        const changes = ids.filter((id, i) => i === 0 || id !== ids[i - 1])
        expect(new Set(changes).size).toBe(changes.length)
      }),
      { numRuns: RUNS },
    )
  })

  it('no back-to-back connections', () => {
    fc.assert(
      fc.property(scenario, ([streamPolicy, commands]) => {
        const steps = pairs(simulate(streamPolicy, commands))
        const isEnd = ([previous, next]: readonly [Frame, Frame]) =>
          linkId(previous.state) > 0 && linkId(next.state) === 0
        const tooSoon = steps.filter(([previous, next], i) => {
          if (linkId(next.state) === 0 || linkId(previous.state) > 0) return false
          const first = linkId(next.state) === 1
          const lastEnd = steps.slice(0, i).filter(isEnd).at(-1)
          const gapStart = first || lastEnd === undefined ? 0 : lastEnd[1].now
          const minimum = first
            ? streamPolicy.initialDelay.toMs()
            : streamPolicy.baseDelay.toMs() / 2
          return next.now - gapStart < minimum
        })
        expect(tooSoon).toEqual([])
      }),
      { numRuns: RUNS },
    )
  })

  it('a wait is bounded by twice the slowest tier, the retry floor, or twice the 429 floor', () => {
    fc.assert(
      fc.property(scenario, ([streamPolicy, commands]) => {
        const overlong = pairs(simulate(streamPolicy, commands)).filter(([previous, next]) => {
          const { state } = next
          if (state === previous.state || state.kind !== 'running') return false
          if (state.phase.kind !== 'waiting') return false
          if (previous.state.kind === 'running' && previous.state.phase.kind === 'waiting') {
            return false
          }
          const bound = Math.max(
            2 * streamPolicy.maxDelay.toMs(),
            state.retryFloor.toMs(),
            2 * next.largestFloor,
          )
          return msOf(state.phase.until) - next.now > bound + FLOAT_ROUNDING_MS
        })
        expect(overlong).toEqual([])
      }),
      { numRuns: RUNS },
    )
  })

  it('the backoff ceiling holds for any attempt count', () => {
    fc.assert(
      fc.property(
        fc.integer({ min: 0, max: 5000 }),
        fc.double({ min: 0, max: 1, noNaN: true }),
        (attempt, random) => {
          const { state } = step(
            {
              kind: 'running',
              attempt,
              retryFloor: Duration.ZERO,
              connections: 1,
              everOpened: false,
              phase: { kind: 'connecting', connection: 1, since: ORIGIN },
            },
            { kind: 'closed' },
            { now: ORIGIN, random },
            APP_STREAM_POLICY,
          )
          const waited =
            state.kind === 'running' && state.phase.kind === 'waiting'
              ? msOf(state.phase.until)
              : Number.POSITIVE_INFINITY
          expect(waited).toBeLessThanOrEqual(APP_STREAM_POLICY.maxDelay.toMs())
        },
      ),
      { numRuns: RUNS },
    )
  })
})

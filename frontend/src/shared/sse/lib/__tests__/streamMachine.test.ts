import { describe, expect, it, vi } from 'vitest'

import { Duration, Instant } from '@/lib/time'
import { APP_STREAM_POLICY, commentStreamPolicy } from '../streamPolicies'
import {
  initialState,
  linkOf,
  step,
  wakeOf,
  type Phase,
  type Running,
  type StreamEvent,
  type StreamPolicy,
  type StreamState,
} from '../streamMachine'

const ORIGIN = Instant.ofMonotonicMs(0)
const at = (ms: number) => Instant.ofMonotonicMs(ms)
const msOf = (instant: Instant) => instant.since(ORIGIN).toMs()

function running(phase: Phase, overrides: Partial<Omit<Running, 'kind' | 'phase'>> = {}): Running {
  return {
    kind: 'running',
    attempt: 0,
    retryFloor: Duration.ZERO,
    connections: phase.kind === 'waiting' ? 0 : phase.connection,
    everOpened: phase.kind === 'open',
    phase,
    ...overrides,
  }
}

const open = (since: number, lastByteAt: number, connection = 1): Phase => ({
  kind: 'open',
  connection,
  since: at(since),
  lastByteAt: at(lastByteAt),
})
const connecting = (connection = 1, since = 0): Phase => ({
  kind: 'connecting',
  connection,
  since: at(since),
})

function run(
  state: StreamState,
  event: StreamEvent,
  now: number,
  random = 0,
  policy: StreamPolicy = APP_STREAM_POLICY,
) {
  return step(state, event, { now: at(now), random }, policy)
}

function waitingUntil(state: StreamState): number {
  if (state.kind !== 'running' || state.phase.kind !== 'waiting') {
    return Number.NaN
  }
  return msOf(state.phase.until)
}

function attemptOf(state: StreamState): number {
  return state.kind === 'running' ? state.attempt : Number.NaN
}

function wakeMs(state: StreamState, policy: StreamPolicy = APP_STREAM_POLICY): number {
  const wake = wakeOf(state, policy)
  return wake.kind === 'at' ? msOf(wake.at) : Number.NaN
}

describe('stream machine', () => {
  it('starts waiting out the initial delay with no connection', () => {
    const state = initialState(APP_STREAM_POLICY, at(1000))

    expect(waitingUntil(state)).toBe(1500)
    expect(linkOf(state)).toEqual({ kind: 'none' })
  })

  it('a silent open stream is reconnected', () => {
    const state = running(open(0, 10000))

    const next = run(state, { kind: 'wake' }, 35000)

    expect(waitingUntil(next.state)).toBe(35500)
    expect(attemptOf(next.state)).toBe(1)
    expect(linkOf(next.state)).toEqual({ kind: 'none' })
    expect(next.effects).toEqual([])
  })

  it('a wake just before the silence deadline changes nothing', () => {
    const state = running(open(0, 10000))

    const next = run(state, { kind: 'wake' }, 34999)

    expect(next.state).toBe(state)
    expect(next.effects).toEqual([])
  })

  it('a connection that never answers is abandoned', () => {
    const state = running(connecting(1, 0))

    const early = run(state, { kind: 'wake' }, 24999)
    const next = run(state, { kind: 'wake' }, 25000)

    expect(wakeMs(state)).toBe(25000)
    expect(early.state).toBe(state)
    expect(waitingUntil(next.state)).toBe(25500)
    expect(attemptOf(next.state)).toBe(1)
    expect(linkOf(next.state)).toEqual({ kind: 'none' })
    expect(next.effects).toEqual([])
  })

  it('bytes push the silence deadline', () => {
    const state = running(open(0, 10000))

    const next = run(state, { kind: 'bytes' }, 19000)

    expect(wakeMs(next.state)).toBe(44000)
    expect(linkOf(next.state)).toEqual({ kind: 'connection', id: 1 })
  })

  it('an open stream that keeps receiving bytes is never reconnected by time', () => {
    const hour = 3600000
    const heartbeat = 10000
    const silence = APP_STREAM_POLICY.silenceLimit.toMs()
    const timeline = Array.from({ length: hour / heartbeat }, (_, i) => (i + 1) * heartbeat)
      .flatMap((t): readonly { readonly t: number; readonly event: StreamEvent }[] => [
        { t, event: { kind: 'bytes' } },
        { t: t + silence, event: { kind: 'wake' } },
      ])
      .filter(({ t }) => t <= hour)
      .sort((x, y) => x.t - y.t)

    const links = timeline.reduce(
      (seen: { readonly state: StreamState; readonly ids: readonly string[] }, { t, event }) => {
        const next = run(seen.state, event, t).state
        return { state: next, ids: seen.ids.concat([JSON.stringify(linkOf(next))]) }
      },
      { state: running(open(0, 0)), ids: [] },
    ).ids

    expect(links.length).toBeGreaterThan(hour / heartbeat)
    expect(new Set(links)).toEqual(new Set([JSON.stringify({ kind: 'connection', id: 1 })]))
  })

  it('backoff has a floor and a ceiling', () => {
    const third = running(connecting(), { attempt: 3 })
    const tenth = running(connecting(), { attempt: 10 })

    expect(waitingUntil(run(third, { kind: 'closed' }, 0, 0).state)).toBe(4000)
    expect(waitingUntil(run(third, { kind: 'closed' }, 0, 1).state)).toBe(8000)
    expect(waitingUntil(run(tenth, { kind: 'closed' }, 0, 0).state)).toBe(15000)
    expect(waitingUntil(run(tenth, { kind: 'closed' }, 0, 1).state)).toBe(30000)
  })

  it('a server retry declaration is the floor', () => {
    const declared = run(
      running(connecting()),
      { kind: 'retryDeclared', wait: Duration.ofMs(20000) },
      0,
    ).state

    expect(waitingUntil(run(declared, { kind: 'closed' }, 0, 0).state)).toBe(20000)
  })

  it('a zero retry declaration clears an earlier floor', () => {
    const declared = run(
      running(connecting()),
      { kind: 'retryDeclared', wait: Duration.ofMs(20000) },
      0,
    ).state
    const cleared = run(declared, { kind: 'retryDeclared', wait: Duration.ZERO }, 0).state
    const backoffOnly = waitingUntil(run(running(connecting()), { kind: 'closed' }, 0, 0).state)

    expect(backoffOnly).toBeLessThan(20000)
    expect(waitingUntil(run(cleared, { kind: 'closed' }, 0, 0).state)).toBe(backoffOnly)
  })

  it('a stream that dies young keeps its backoff; a stable one resets it', () => {
    const state = running(open(0, 0), { attempt: 4 })

    expect(attemptOf(run(state, { kind: 'closed' }, 29999).state)).toBe(5)
    expect(attemptOf(run(state, { kind: 'closed' }, 30000).state)).toBe(1)
  })

  it('a 429 waits at least the slowest tier and spends no attempt', () => {
    const state = running(connecting(), { attempt: 2 })

    const unstated = run(state, { kind: 'rateLimited', floor: Duration.ZERO }, 0, 0).state
    const stated = run(state, { kind: 'rateLimited', floor: Duration.ofMs(45000) }, 0, 0).state

    expect(waitingUntil(unstated)).toBe(30000)
    expect(waitingUntil(stated)).toBe(45000)
    expect(attemptOf(unstated)).toBe(2)
    expect(attemptOf(stated)).toBe(2)
  })

  it('a 401 halts for good', () => {
    const refused = run(running(connecting()), { kind: 'unauthorized' }, 0)

    expect(refused.state).toEqual({ kind: 'halted' })
    expect(refused.effects).toEqual([{ kind: 'unauthorized' }])
    expect(linkOf(refused.state)).toEqual({ kind: 'none' })
    expect(wakeOf(refused.state, APP_STREAM_POLICY)).toEqual({ kind: 'never' })

    const woken = run(refused.state, { kind: 'wake' }, 100000)
    const closed = run(refused.state, { kind: 'closed' }, 100000)
    expect(woken.state).toBe(refused.state)
    expect(woken.effects).toEqual([])
    expect(closed.state).toBe(refused.state)
    expect(closed.effects).toEqual([])
  })

  it('a 404 stops the comment stream once and retries the app stream', () => {
    const report = vi.fn()
    const commentPolicy = commentStreamPolicy(report)

    const gone = run(running(connecting()), { kind: 'notFound' }, 0, 0, commentPolicy)
    const retried = run(running(connecting()), { kind: 'notFound' }, 0, 0)

    expect(gone.state).toEqual({ kind: 'halted' })
    expect(gone.effects).toEqual([{ kind: 'streamGone', report }])
    expect(waitingUntil(retried.state)).toBe(500)
    expect(retried.effects).toEqual([])
  })

  it('refetches on a reopen only', () => {
    const first = run(running(connecting(), { everOpened: false }), { kind: 'opened' }, 0)
    const again = run(running(connecting(), { everOpened: true }), { kind: 'opened' }, 0)

    expect(first.effects).toEqual([])
    expect(again.effects).toEqual([{ kind: 'refetch' }])
    expect(linkOf(again.state)).toEqual({ kind: 'connection', id: 1 })
  })

  it('each new connection has a new id', () => {
    const closed = run(running(connecting(1)), { kind: 'closed' }, 0, 0).state
    const reconnected = run(closed, { kind: 'wake' }, waitingUntil(closed)).state

    expect(linkOf(reconnected)).toEqual({ kind: 'connection', id: 2 })
  })

  it('a wake exactly at the wait end acts and an earlier one does not', () => {
    const state = initialState(APP_STREAM_POLICY, ORIGIN)

    expect(run(state, { kind: 'wake' }, 499).state).toBe(state)
    expect(linkOf(run(state, { kind: 'wake' }, 500).state)).toEqual({
      kind: 'connection',
      id: 1,
    })
  })
})

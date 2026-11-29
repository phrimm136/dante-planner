import fc from 'fast-check'
import { describe, expect, it } from 'vitest'

import { assertNever } from '@/lib/assertNever'
import type { Delivery } from '../../lib/streamRunner'
import { advanceHost, emptyHost, type Host, type HostMail, type HostPorts } from '../appStreamHost'

const PORT = fc.integer({ min: 0, max: 3 })
const NOT_RUNNING = -1
const REFETCH_EFFECT = { kind: 'effect', effect: { kind: 'refetch' } }

const WORKER_ACCOUNT = 'x'
const STATES_WORKER_DATA = '{"account":"x"}'
const STATES_WORKER: Delivery = { kind: 'event', type: 'connected', data: STATES_WORKER_DATA }

const DELIVERY: fc.Arbitrary<Delivery> = fc.constantFrom<Delivery>(
  STATES_WORKER,
  { kind: 'event', type: 'connected', data: '{"account":"y"}' },
  { kind: 'event', type: 'connected', data: '{}' },
  { kind: 'event', type: 'notify:comment', data: '{}' },
  { kind: 'effect', effect: { kind: 'refetch' } },
  { kind: 'effect', effect: { kind: 'unauthorized' } },
)

function isConnected(delivery: Delivery): boolean {
  return delivery.kind === 'event' && delivery.type === 'connected'
}

function statesWorker(delivery: Delivery): boolean {
  return isConnected(delivery) && delivery.kind === 'event' && delivery.data === STATES_WORKER_DATA
}

function endsRun(delivery: Delivery): boolean {
  if (delivery.kind === 'effect') return delivery.effect.kind === 'unauthorized'
  return isConnected(delivery) && !statesWorker(delivery)
}

type Target = 'current' | 'stale'

type Step =
  | { readonly kind: 'attach'; readonly port: number }
  | { readonly kind: 'detach'; readonly port: number }
  | { readonly kind: 'delivery'; readonly target: Target; readonly delivery: Delivery }

const TARGET: fc.Arbitrary<Target> = fc.oneof(
  { arbitrary: fc.constant<Target>('current'), weight: 3 },
  { arbitrary: fc.constant<Target>('stale'), weight: 1 },
)

const STEP: fc.Arbitrary<Step> = fc.oneof(
  PORT.map((port): Step => ({ kind: 'attach', port })),
  PORT.map((port): Step => ({ kind: 'detach', port })),
  fc
    .tuple(TARGET, DELIVERY)
    .map(([target, delivery]): Step => ({ kind: 'delivery', target, delivery })),
)

const STEPS = fc.array(STEP, { maxLength: 40, size: 'max' })

function runOf(host: Host<number>, target: Target): number {
  switch (target) {
    case 'current':
      return host.feed.kind === 'running' ? host.feed.run : host.runs + 1
    case 'stale':
      return Math.max(0, host.runs - 1)
    default:
      return assertNever(target)
  }
}

function mailOf(host: Host<number>, step: Step): HostMail<number> {
  switch (step.kind) {
    case 'attach':
      return step
    case 'detach':
      return step
    case 'delivery':
      return { kind: 'delivery', run: runOf(host, step.target), delivery: step.delivery }
    default:
      return assertNever(step)
  }
}

interface Expected {
  readonly attached: ReadonlySet<number>
  readonly runs: number
  readonly running: number
  readonly verified: boolean
}

const NOTHING_EXPECTED: Expected = {
  attached: new Set(),
  runs: 0,
  running: NOT_RUNNING,
  verified: false,
}

function statedAfter(expected: Expected, delivery: Delivery): Expected {
  if (endsRun(delivery)) return { ...expected, running: NOT_RUNNING, verified: false }
  if (statesWorker(delivery)) return { ...expected, verified: true }
  if (delivery.kind === 'effect' && delivery.effect.kind === 'refetch')
    return { ...expected, verified: false }
  return expected
}

function expectedAfter(expected: Expected, mail: HostMail<number>): Expected {
  switch (mail.kind) {
    case 'attach': {
      const attached = new Set([...expected.attached, mail.port])
      return expected.running === NOT_RUNNING
        ? { attached, runs: expected.runs + 1, running: expected.runs + 1, verified: false }
        : { ...expected, attached }
    }
    case 'detach': {
      if (!expected.attached.has(mail.port)) return expected
      const attached = new Set([...expected.attached].filter((port) => port !== mail.port))
      return {
        ...expected,
        attached,
        running: attached.size === 0 ? NOT_RUNNING : expected.running,
      }
    }
    case 'delivery':
      return mail.run === expected.running ? statedAfter(expected, mail.delivery) : expected
    default:
      return assertNever(mail)
  }
}

function runningOf(host: Host<number>): number {
  return host.feed.kind === 'running' ? host.feed.run : NOT_RUNNING
}

function counting() {
  const counts = { starts: 0, stops: 0, posts: 0 }
  const ports: HostPorts<number> = {
    account: WORKER_ACCOUNT,
    start: () => {
      counts.starts += 1
      return () => {
        counts.stops += 1
      }
    },
    post: () => {
      counts.posts += 1
    },
    reportFailure: () => {},
  }
  return { counts, ports }
}

describe('advanceHost — properties', () => {
  it('inv 581 @sse @client — The feed runs exactly while a port is attached and its run has not ended', () => {
    fc.assert(
      fc.property(STEPS, (steps) => {
        const { ports } = counting()
        steps.reduce(
          ({ host, expected }: { host: Host<number>; expected: Expected }, step) => {
            const mail = mailOf(host, step)
            const next = advanceHost(host, mail, ports)
            const nextExpected = expectedAfter(expected, mail)
            expect(next.feed.kind === 'running').toBe(
              nextExpected.attached.size > 0 && nextExpected.running !== NOT_RUNNING,
            )
            expect(runningOf(next)).toBe(nextExpected.running)
            expect(new Set(next.ports)).toEqual(nextExpected.attached)
            return { host: next, expected: nextExpected }
          },
          { host: emptyHost<number>(), expected: NOTHING_EXPECTED },
        )
      }),
    )
  })

  it('inv 581 @sse @client — Starts and stops pair up', () => {
    fc.assert(
      fc.property(STEPS, (steps) => {
        const { counts, ports } = counting()
        steps.reduce((host: Host<number>, step) => {
          const mail = mailOf(host, step)
          const next = advanceHost(host, mail, ports)
          expect(counts.starts - counts.stops).toBe(next.feed.kind === 'running' ? 1 : 0)
          return next
        }, emptyHost<number>())
      }),
    )
  })

  it('posts nothing for a delivery whose run is not the running one', () => {
    fc.assert(
      fc.property(STEPS, (steps) => {
        const { counts, ports } = counting()
        steps.reduce((host: Host<number>, step) => {
          const mail = mailOf(host, step)
          const before = counts.posts
          const next = advanceHost(host, mail, ports)
          const stale = mail.kind === 'delivery' && mail.run !== runningOf(host)
          expect(stale && (counts.posts !== before || next !== host)).toBe(false)
          return next
        }, emptyHost<number>())
      }),
    )
  })

  it('inv 581 @sse @client — An event is posted only from a run whose connected stated the worker account', () => {
    fc.assert(
      fc.property(STEPS, (steps) => {
        const { counts, ports } = counting()
        steps.reduce(
          ({ host, expected }: { host: Host<number>; expected: Expected }, step) => {
            const mail = mailOf(host, step)
            const before = counts.posts
            const next = advanceHost(host, mail, ports)
            const nextExpected = expectedAfter(expected, mail)
            const eventOfCurrentRun =
              mail.kind === 'delivery' &&
              mail.delivery.kind === 'event' &&
              mail.run === expected.running
            const trusted = eventOfCurrentRun && (expected.verified || statesWorker(mail.delivery))
            const postedEvent =
              eventOfCurrentRun && counts.posts > before && !endsRun(mail.delivery)
            expect(postedEvent && !trusted).toBe(false)
            return { host: next, expected: nextExpected }
          },
          { host: emptyHost<number>(), expected: NOTHING_EXPECTED },
        )
      }),
    )
  })

  it('posts only refetch effects at the end of a run whose connected stated another account', () => {
    fc.assert(
      fc.property(STEPS, (steps) => {
        const posted: unknown[] = []
        const { ports } = counting()
        const recording: HostPorts<number> = {
          ...ports,
          post: (_port, message) => {
            posted.push(message)
          },
        }
        steps.reduce((host: Host<number>, step) => {
          const mail = mailOf(host, step)
          const before = posted.length
          const next = advanceHost(host, mail, recording)
          const mismatch =
            mail.kind === 'delivery' &&
            mail.run === runningOf(host) &&
            isConnected(mail.delivery) &&
            endsRun(mail.delivery)
          const onlyRefetches = posted
            .slice(before)
            .every((message) => JSON.stringify(message) === JSON.stringify(REFETCH_EFFECT))
          expect(mismatch && (!onlyRefetches || next.feed.kind !== 'ended')).toBe(false)
          return next
        }, emptyHost<number>())
      }),
    )
  })
})

import { Duration, type Instant } from '@/lib/time'
import { assertNever } from '@/lib/assertNever'

export type Phase =
  | { readonly kind: 'waiting'; readonly until: Instant }
  | { readonly kind: 'connecting'; readonly connection: number; readonly since: Instant }
  | {
      readonly kind: 'open'
      readonly connection: number
      readonly since: Instant
      readonly lastByteAt: Instant
    }

export type Running = {
  readonly kind: 'running'
  readonly attempt: number
  readonly retryFloor: Duration
  readonly connections: number
  readonly everOpened: boolean
  readonly phase: Phase
}

export type StreamState = Running | { readonly kind: 'halted' }

export type StreamEvent =
  | { readonly kind: 'wake' }
  | { readonly kind: 'opened' }
  | { readonly kind: 'bytes' }
  | { readonly kind: 'retryDeclared'; readonly wait: Duration }
  | { readonly kind: 'rateLimited'; readonly floor: Duration }
  | { readonly kind: 'closed' }
  | { readonly kind: 'notFound' }
  | { readonly kind: 'unauthorized' }

export type StreamEffect =
  | { readonly kind: 'refetch' }
  | { readonly kind: 'unauthorized' }
  | { readonly kind: 'streamGone'; readonly report: () => void }

export type NotFoundPolicy =
  | { readonly kind: 'retry' }
  | { readonly kind: 'stop'; readonly report: () => void }

export interface StreamPolicy {
  readonly initialDelay: Duration
  readonly baseDelay: Duration
  readonly maxDelay: Duration
  readonly stableAfter: Duration
  readonly silenceLimit: Duration
  readonly notFound: NotFoundPolicy
}

export interface StepInput {
  readonly now: Instant
  readonly random: number
}

export interface Transition {
  readonly state: StreamState
  readonly effects: readonly StreamEffect[]
}

export type Link = { readonly kind: 'none' } | { readonly kind: 'connection'; readonly id: number }

export type Wake = { readonly kind: 'never' } | { readonly kind: 'at'; readonly at: Instant }

const HALTED: StreamState = { kind: 'halted' }
const NO_LINK: Link = { kind: 'none' }
const NEVER: Wake = { kind: 'never' }
const BACKOFF_BASE = 2
const JITTER_FLOOR = 0.5
const JITTER_SPAN = 0.5
const RATE_LIMIT_JITTER_FLOOR = 1

export function initialState(policy: StreamPolicy, now: Instant): StreamState {
  return {
    kind: 'running',
    attempt: 0,
    retryFloor: Duration.ZERO,
    connections: 0,
    everOpened: false,
    phase: { kind: 'waiting', until: now.plus(policy.initialDelay) },
  }
}

function unchanged(state: StreamState): Transition {
  return { state, effects: [] }
}

function halt(effect: StreamEffect): Transition {
  return { state: HALTED, effects: [effect] }
}

function backOff(running: Running, input: StepInput, policy: StreamPolicy): Transition {
  const { phase } = running
  const stable = phase.kind === 'open' && input.now.since(phase.since).isAtLeast(policy.stableAfter)
  const attempt = stable ? 0 : running.attempt
  const ceiling = policy.baseDelay.times(BACKOFF_BASE ** attempt).min(policy.maxDelay)
  const wait = running.retryFloor.max(ceiling.times(JITTER_FLOOR + input.random * JITTER_SPAN))
  return {
    state: {
      ...running,
      attempt: attempt + 1,
      phase: { kind: 'waiting', until: input.now.plus(wait) },
    },
    effects: [],
  }
}

function onWake(running: Running, input: StepInput, policy: StreamPolicy): Transition {
  const { phase } = running
  switch (phase.kind) {
    case 'waiting':
      return input.now.isAtOrAfter(phase.until)
        ? {
            state: {
              ...running,
              connections: running.connections + 1,
              phase: {
                kind: 'connecting',
                connection: running.connections + 1,
                since: input.now,
              },
            },
            effects: [],
          }
        : unchanged(running)
    case 'connecting':
      return input.now.isAtOrAfter(phase.since.plus(policy.silenceLimit))
        ? backOff(running, input, policy)
        : unchanged(running)
    case 'open':
      return input.now.isAtOrAfter(phase.lastByteAt.plus(policy.silenceLimit))
        ? backOff(running, input, policy)
        : unchanged(running)
    default:
      return assertNever(phase)
  }
}

function onOpened(running: Running, input: StepInput): Transition {
  const { phase } = running
  switch (phase.kind) {
    case 'waiting':
      return unchanged(running)
    case 'connecting':
      return {
        state: {
          ...running,
          everOpened: true,
          phase: {
            kind: 'open',
            connection: phase.connection,
            since: input.now,
            lastByteAt: input.now,
          },
        },
        effects: running.everOpened ? [{ kind: 'refetch' }] : [],
      }
    case 'open':
      return unchanged(running)
    default:
      return assertNever(phase)
  }
}

function onBytes(running: Running, input: StepInput): Transition {
  const { phase } = running
  switch (phase.kind) {
    case 'waiting':
      return unchanged(running)
    case 'connecting':
      return unchanged(running)
    case 'open':
      return { state: { ...running, phase: { ...phase, lastByteAt: input.now } }, effects: [] }
    default:
      return assertNever(phase)
  }
}

function onRateLimited(
  running: Running,
  floor: Duration,
  input: StepInput,
  policy: StreamPolicy,
): Transition {
  const { phase } = running
  switch (phase.kind) {
    case 'waiting':
      return unchanged(running)
    case 'connecting': {
      const wait = floor.max(policy.maxDelay).times(RATE_LIMIT_JITTER_FLOOR + input.random)
      return {
        state: { ...running, phase: { kind: 'waiting', until: input.now.plus(wait) } },
        effects: [],
      }
    }
    case 'open':
      return unchanged(running)
    default:
      return assertNever(phase)
  }
}

function onClosed(running: Running, input: StepInput, policy: StreamPolicy): Transition {
  const { phase } = running
  switch (phase.kind) {
    case 'waiting':
      return unchanged(running)
    case 'connecting':
      return backOff(running, input, policy)
    case 'open':
      return backOff(running, input, policy)
    default:
      return assertNever(phase)
  }
}

function onNotFound(running: Running, input: StepInput, policy: StreamPolicy): Transition {
  const { phase } = running
  switch (phase.kind) {
    case 'waiting':
      return unchanged(running)
    case 'connecting':
      return notFoundWhileConnecting(running, input, policy)
    case 'open':
      return unchanged(running)
    default:
      return assertNever(phase)
  }
}

function notFoundWhileConnecting(
  running: Running,
  input: StepInput,
  policy: StreamPolicy,
): Transition {
  const { notFound } = policy
  switch (notFound.kind) {
    case 'retry':
      return backOff(running, input, policy)
    case 'stop':
      return halt({ kind: 'streamGone', report: notFound.report })
    default:
      return assertNever(notFound)
  }
}

function onUnauthorized(running: Running): Transition {
  const { phase } = running
  switch (phase.kind) {
    case 'waiting':
      return unchanged(running)
    case 'connecting':
      return halt({ kind: 'unauthorized' })
    case 'open':
      return unchanged(running)
    default:
      return assertNever(phase)
  }
}

function stepRunning(
  running: Running,
  event: StreamEvent,
  input: StepInput,
  policy: StreamPolicy,
): Transition {
  switch (event.kind) {
    case 'wake':
      return onWake(running, input, policy)
    case 'opened':
      return onOpened(running, input)
    case 'bytes':
      return onBytes(running, input)
    case 'retryDeclared':
      return { state: { ...running, retryFloor: event.wait }, effects: [] }
    case 'rateLimited':
      return onRateLimited(running, event.floor, input, policy)
    case 'closed':
      return onClosed(running, input, policy)
    case 'notFound':
      return onNotFound(running, input, policy)
    case 'unauthorized':
      return onUnauthorized(running)
    default:
      return assertNever(event)
  }
}

export function step(
  state: StreamState,
  event: StreamEvent,
  input: StepInput,
  policy: StreamPolicy,
): Transition {
  switch (state.kind) {
    case 'running':
      return stepRunning(state, event, input, policy)
    case 'halted':
      return unchanged(state)
    default:
      return assertNever(state)
  }
}

export function linkOf(state: StreamState): Link {
  switch (state.kind) {
    case 'running':
      return linkOfPhase(state.phase)
    case 'halted':
      return NO_LINK
    default:
      return assertNever(state)
  }
}

function linkOfPhase(phase: Phase): Link {
  switch (phase.kind) {
    case 'waiting':
      return NO_LINK
    case 'connecting':
      return { kind: 'connection', id: phase.connection }
    case 'open':
      return { kind: 'connection', id: phase.connection }
    default:
      return assertNever(phase)
  }
}

export function wakeOf(state: StreamState, policy: StreamPolicy): Wake {
  switch (state.kind) {
    case 'running':
      return wakeOfPhase(state.phase, policy)
    case 'halted':
      return NEVER
    default:
      return assertNever(state)
  }
}

function wakeOfPhase(phase: Phase, policy: StreamPolicy): Wake {
  switch (phase.kind) {
    case 'waiting':
      return { kind: 'at', at: phase.until }
    case 'connecting':
      return { kind: 'at', at: phase.since.plus(policy.silenceLimit) }
    case 'open':
      return { kind: 'at', at: phase.lastByteAt.plus(policy.silenceLimit) }
    default:
      return assertNever(phase)
  }
}

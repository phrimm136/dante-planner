import { Duration, Instant } from '@/lib/time'
import type { StreamPolicy } from './streamMachine'

type StreamTimings = Omit<StreamPolicy, 'notFound'>

export const APP_STREAM_TIMINGS: StreamTimings = {
  initialDelay: Duration.ofMs(500),
  baseDelay: Duration.ofMs(1000),
  maxDelay: Duration.ofMs(30 * 1000),
  stableAfter: Duration.ofMs(30 * 1000),
  silenceLimit: Duration.ofMs(25 * 1000),
}

export const COMMENT_STREAM_TIMINGS: StreamTimings = {
  initialDelay: Duration.ZERO,
  baseDelay: Duration.ofMs(1000),
  maxDelay: Duration.ofMs(30 * 1000),
  stableAfter: Duration.ofMs(30 * 1000),
  silenceLimit: Duration.ofMs(40 * 1000),
}

export const APP_STREAM_PATH = '/api/sse/subscribe'

export const APP_STREAM_WORKER_NAME_PREFIX = 'app-sse-'

export type WorkerAccount =
  | { readonly kind: 'named'; readonly account: string }
  | { readonly kind: 'unnamed'; readonly name: string }

export function accountOfWorkerName(name: string): WorkerAccount {
  return name.startsWith(APP_STREAM_WORKER_NAME_PREFIX)
    ? { kind: 'named', account: name.slice(APP_STREAM_WORKER_NAME_PREFIX.length) }
    : { kind: 'unnamed', name }
}

export const APP_STREAM_POLICY: StreamPolicy = {
  ...APP_STREAM_TIMINGS,
  notFound: { kind: 'retry' },
}

export function commentStreamPolicy(report: () => void): StreamPolicy {
  return { ...COMMENT_STREAM_TIMINGS, notFound: { kind: 'stop', report } }
}

export const MONOTONIC_CLOCK = {
  now: (): Instant => Instant.ofMonotonicMs(performance.now()),
  schedule: (wait: Duration, fire: () => void): (() => void) => {
    const timer = setTimeout(fire, wait.toMs())
    return () => clearTimeout(timer)
  },
}

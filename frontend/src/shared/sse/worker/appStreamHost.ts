import { assertNever } from '@/lib/assertNever'
import type { StreamEffect } from '../lib/streamMachine'
import { verdictOf, type Stated, type WorkerMessage } from '../lib/streamMessages'
import type { Delivery } from '../lib/streamRunner'

type Running = {
  readonly kind: 'running'
  readonly run: number
  readonly stop: () => void
  readonly stated: Stated
}

export type Feed = { readonly kind: 'stopped' } | Running | { readonly kind: 'ended' }

export type Host<P> = { readonly ports: readonly P[]; readonly feed: Feed; readonly runs: number }

export type HostMail<P> =
  | { readonly kind: 'attach'; readonly port: P }
  | { readonly kind: 'detach'; readonly port: P }
  | { readonly kind: 'delivery'; readonly run: number; readonly delivery: Delivery }

export interface HostPorts<P> {
  readonly account: string
  readonly start: (run: number) => () => void
  readonly post: (port: P, message: WorkerMessage) => void
  readonly reportFailure: (error: unknown) => void
}

const STOPPED: Feed = { kind: 'stopped' }
const ENDED: Feed = { kind: 'ended' }
const REFETCH: WorkerMessage = { kind: 'effect', effect: { kind: 'refetch' } }
const UNAUTHORIZED: WorkerMessage = { kind: 'effect', effect: { kind: 'unauthorized' } }

export function emptyHost<P>(): Host<P> {
  return { ports: [], feed: STOPPED, runs: 0 }
}

function nextRun<P>(host: Host<P>, ports: HostPorts<P>): Host<P> {
  const run = host.runs + 1
  return {
    ...host,
    feed: { kind: 'running', run, stop: ports.start(run), stated: 'pending' },
    runs: run,
  }
}

function started<P>(host: Host<P>, ports: HostPorts<P>): Host<P> {
  switch (host.feed.kind) {
    case 'stopped':
      return nextRun(host, ports)
    case 'running':
      return host
    case 'ended':
      return nextRun(host, ports)
    default:
      return assertNever(host.feed)
  }
}

function stopped(feed: Feed): Feed {
  switch (feed.kind) {
    case 'stopped':
      return feed
    case 'running':
      feed.stop()
      return STOPPED
    case 'ended':
      return STOPPED
    default:
      return assertNever(feed)
  }
}

function attach<P>(host: Host<P>, port: P, ports: HostPorts<P>): Host<P> {
  return started(
    { ...host, ports: host.ports.includes(port) ? host.ports : [...host.ports, port] },
    ports,
  )
}

function detach<P>(host: Host<P>, port: P): Host<P> {
  if (!host.ports.includes(port)) return host
  const remaining = host.ports.filter((attached) => attached !== port)
  return {
    ...host,
    ports: remaining,
    feed: remaining.length === 0 ? stopped(host.feed) : host.feed,
  }
}

function broadcast<P>(host: Host<P>, message: WorkerMessage, ports: HostPorts<P>): void {
  host.ports.forEach((port) => ports.post(port, message))
}

function end<P>(
  host: Host<P>,
  running: Running,
  message: WorkerMessage,
  ports: HostPorts<P>,
): Host<P> {
  broadcast(host, message, ports)
  running.stop()
  return { ...host, feed: ENDED }
}

function onEffect<P>(
  host: Host<P>,
  running: Running,
  effect: StreamEffect,
  ports: HostPorts<P>,
): Host<P> {
  switch (effect.kind) {
    case 'refetch':
      broadcast(host, REFETCH, ports)
      return host
    case 'unauthorized':
      return end(host, running, UNAUTHORIZED, ports)
    case 'streamGone':
      ports.reportFailure(new Error('SSE worker: the app stream reported gone'))
      return host
    default:
      return assertNever(effect)
  }
}

function onPassed<P>(
  host: Host<P>,
  running: Running,
  delivery: Delivery,
  ports: HostPorts<P>,
): Host<P> {
  switch (delivery.kind) {
    case 'event':
      broadcast(host, delivery, ports)
      return host
    case 'effect':
      return onEffect(host, running, delivery.effect, ports)
    default:
      return assertNever(delivery)
  }
}

function onDelivery<P>(
  host: Host<P>,
  running: Running,
  delivery: Delivery,
  ports: HostPorts<P>,
): Host<P> {
  const verdict = verdictOf(running.stated, delivery, ports.account)
  switch (verdict.kind) {
    case 'pass': {
      const checked: Running =
        verdict.stated === running.stated ? running : { ...running, stated: verdict.stated }
      return onPassed(
        checked === running ? host : { ...host, feed: checked },
        checked,
        delivery,
        ports,
      )
    }
    case 'early':
      ports.reportFailure(new Error(`SSE worker: ${verdict.type} arrived before connected`))
      return host
    case 'differs':
      return end(host, running, REFETCH, ports)
    case 'unreadable':
      ports.reportFailure(verdict.error)
      return end(host, running, REFETCH, ports)
    default:
      return assertNever(verdict)
  }
}

export function advanceHost<P>(host: Host<P>, mail: HostMail<P>, ports: HostPorts<P>): Host<P> {
  switch (mail.kind) {
    case 'attach':
      return attach(host, mail.port, ports)
    case 'detach':
      return detach(host, mail.port)
    case 'delivery':
      return host.feed.kind === 'running' && host.feed.run === mail.run
        ? onDelivery(host, host.feed, mail.delivery, ports)
        : host
    default:
      return assertNever(mail)
  }
}

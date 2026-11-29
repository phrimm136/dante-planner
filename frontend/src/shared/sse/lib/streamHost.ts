import { assertNever } from '@/lib/assertNever'
import { mailbox, scan } from '@/lib/async'
import { SSE_EVENTS } from '@/lib/constants/api'
import {
  WorkerMessageSchema,
  verdictOf,
  type Stated,
  type TabMessage,
  type Verdict,
} from './streamMessages'
import { APP_STREAM_WORKER_NAME_PREFIX } from './streamPolicies'
import type { Delivery } from './streamRunner'

type WorkerRoute = {
  readonly kind: 'worker'
  readonly open: () => SharedWorker
  readonly account: string
}

export type Expected =
  | { readonly kind: 'any' }
  | { readonly kind: 'account'; readonly account: string }

type TabRoute = { readonly kind: 'tab'; readonly expects: Expected }

export type StreamHost = WorkerRoute | TabRoute

export interface TabSideConfig {
  readonly host: StreamHost
  readonly openStream: (deliver: (delivery: Delivery) => void) => () => void
  readonly perform: (delivery: Delivery) => void
  readonly reportFailure: (error: unknown) => void
}

export interface Attachment {
  readonly show: () => void
  readonly hide: () => void
  readonly close: () => void
}

type Held =
  | { readonly kind: 'fresh' }
  | { readonly kind: 'released' }
  | { readonly kind: 'worker'; readonly worker: SharedWorker }
  | {
      readonly kind: 'stream'
      readonly id: symbol
      readonly stop: () => void
      readonly check: Check
    }

type Check =
  | { readonly kind: 'none' }
  | { readonly kind: 'account'; readonly account: string; readonly stated: Stated }
  | { readonly kind: 'rejected'; readonly account: string }

type TabStream = Extract<Held, { readonly kind: 'stream' }>

type Side = { readonly route: StreamHost; readonly held: Held }

type TabMail =
  | { readonly kind: 'show' }
  | { readonly kind: 'hide' }
  | { readonly kind: 'failed'; readonly worker: SharedWorker; readonly error: unknown }
  | { readonly kind: 'message'; readonly worker: SharedWorker; readonly data: unknown }
  | { readonly kind: 'delivered'; readonly id: symbol; readonly delivery: Delivery }

type Opened =
  | { readonly kind: 'opened'; readonly worker: SharedWorker }
  | { readonly kind: 'refused'; readonly error: unknown }

interface SidePorts extends TabSideConfig {
  readonly send: (mail: TabMail) => void
}

const ANY: Expected = { kind: 'any' }
const UNCHECKED: Check = { kind: 'none' }
export const TAB_HOST: StreamHost = { kind: 'tab', expects: ANY }
const FRESH: Held = { kind: 'fresh' }
const RELEASED: Held = { kind: 'released' }
const SHOW: TabMail = { kind: 'show' }
const HIDE: TabMail = { kind: 'hide' }
const ATTACH: TabMessage = { kind: 'attach' }
const DETACH: TabMessage = { kind: 'detach' }
const REFETCH: Delivery = { kind: 'effect', effect: { kind: 'refetch' } }

function openAppStreamWorker(account: string): SharedWorker {
  return new SharedWorker(new URL('../worker/appStreamWorker.ts', import.meta.url), {
    type: 'module',
    name: APP_STREAM_WORKER_NAME_PREFIX + account,
  })
}

export function streamHostOf(scope: typeof globalThis, account: string): StreamHost {
  return 'SharedWorker' in scope
    ? { kind: 'worker', open: () => openAppStreamWorker(account), account }
    : { kind: 'tab', expects: { kind: 'account', account } }
}

function fallbackOf(route: WorkerRoute): TabRoute {
  return { kind: 'tab', expects: { kind: 'account', account: route.account } }
}

function openWorker(route: WorkerRoute, ports: SidePorts): Opened {
  try {
    const worker = route.open()
    worker.addEventListener('error', (error) => ports.send({ kind: 'failed', worker, error }))
    worker.port.addEventListener('message', (message) =>
      ports.send({ kind: 'message', worker, data: message.data }),
    )
    worker.port.start()
    worker.port.postMessage(ATTACH)
    return { kind: 'opened', worker }
  } catch (error) {
    return { kind: 'refused', error }
  }
}

function linkWorker(route: WorkerRoute, ports: SidePorts): Side {
  const opened = openWorker(route, ports)
  switch (opened.kind) {
    case 'opened':
      return { route, held: { kind: 'worker', worker: opened.worker } }
    case 'refused':
      ports.reportFailure(opened.error)
      return link(fallbackOf(route), ports)
    default:
      return assertNever(opened)
  }
}

function checkOf(expects: Expected): Check {
  switch (expects.kind) {
    case 'any':
      return UNCHECKED
    case 'account':
      return { kind: 'account', account: expects.account, stated: 'pending' }
    default:
      return assertNever(expects)
  }
}

function openTabStream(route: TabRoute, ports: SidePorts): Held {
  const id = Symbol('tab stream')
  const stop = ports.openStream((delivery) => ports.send({ kind: 'delivered', id, delivery }))
  return { kind: 'stream', id, stop, check: checkOf(route.expects) }
}

function link(route: StreamHost, ports: SidePorts): Side {
  switch (route.kind) {
    case 'worker':
      return linkWorker(route, ports)
    case 'tab':
      return { route, held: openTabStream(route, ports) }
    default:
      return assertNever(route)
  }
}

function release(held: Held): void {
  switch (held.kind) {
    case 'fresh':
      return
    case 'released':
      return
    case 'worker':
      held.worker.port.postMessage(DETACH)
      held.worker.port.close()
      return
    case 'stream':
      held.stop()
      return
    default:
      assertNever(held)
  }
}

function holds(held: Held, worker: SharedWorker): boolean {
  switch (held.kind) {
    case 'fresh':
      return false
    case 'released':
      return false
    case 'worker':
      return held.worker === worker
    case 'stream':
      return false
    default:
      return assertNever(held)
  }
}

function perform(delivery: Delivery, ports: SidePorts): void {
  try {
    ports.perform(delivery)
  } catch (error) {
    ports.reportFailure(error)
  }
}

function withCheck(side: Side, stream: TabStream, check: Check): Side {
  return { ...side, held: { ...stream, check } }
}

function onVerdict(
  side: Side,
  stream: TabStream,
  account: string,
  verdict: Verdict,
  delivery: Delivery,
  ports: SidePorts,
): Side {
  switch (verdict.kind) {
    case 'pass':
      perform(delivery, ports)
      return withCheck(side, stream, { kind: 'account', account, stated: verdict.stated })
    case 'early':
      ports.reportFailure(new Error(`SSE: ${verdict.type} arrived before connected`))
      return side
    case 'differs':
      perform(REFETCH, ports)
      return withCheck(side, stream, { kind: 'rejected', account })
    case 'unreadable':
      ports.reportFailure(verdict.error)
      perform(REFETCH, ports)
      return withCheck(side, stream, { kind: 'rejected', account })
    default:
      return assertNever(verdict)
  }
}

function onRejected(
  side: Side,
  stream: TabStream,
  account: string,
  delivery: Delivery,
  ports: SidePorts,
): Side {
  return delivery.kind === 'event' && delivery.type !== SSE_EVENTS.CONNECTED
    ? side
    : onVerdict(side, stream, account, verdictOf('pending', delivery, account), delivery, ports)
}

function onStreamDelivery(
  side: Side,
  stream: TabStream,
  delivery: Delivery,
  ports: SidePorts,
): Side {
  const { check } = stream
  switch (check.kind) {
    case 'none':
      perform(delivery, ports)
      return side
    case 'account': {
      const verdict = verdictOf(check.stated, delivery, check.account)
      return onVerdict(side, stream, check.account, verdict, delivery, ports)
    }
    case 'rejected':
      return onRejected(side, stream, check.account, delivery, ports)
    default:
      return assertNever(check)
  }
}

function delivered(side: Side, id: symbol, delivery: Delivery, ports: SidePorts): Side {
  const { held } = side
  return held.kind === 'stream' && held.id === id
    ? onStreamDelivery(side, held, delivery, ports)
    : side
}

function receive(data: unknown, ports: SidePorts): void {
  const parsed = WorkerMessageSchema.safeParse(data)
  if (parsed.success) perform(parsed.data, ports)
  else ports.reportFailure(parsed.error)
}

function resume(route: StreamHost, ports: SidePorts): Side {
  const linked = link(route, ports)
  perform(REFETCH, ports)
  return linked
}

function show(side: Side, ports: SidePorts): Side {
  switch (side.held.kind) {
    case 'fresh':
      return link(side.route, ports)
    case 'released':
      return resume(side.route, ports)
    case 'worker':
      return side
    case 'stream':
      return side
    default:
      return assertNever(side.held)
  }
}

function step(side: Side, mail: TabMail, ports: SidePorts): Side {
  switch (mail.kind) {
    case 'show':
      return show(side, ports)
    case 'hide':
      release(side.held)
      return { ...side, held: RELEASED }
    case 'failed':
      if (!holds(side.held, mail.worker)) return side
      ports.reportFailure(mail.error)
      release(side.held)
      return side.route.kind === 'worker' ? resume(fallbackOf(side.route), ports) : side
    case 'message':
      if (holds(side.held, mail.worker)) receive(mail.data, ports)
      return side
    case 'delivered':
      return delivered(side, mail.id, mail.delivery, ports)
    default:
      return assertNever(mail)
  }
}

async function hold(sides: AsyncIterable<Side>): Promise<void> {
  for await (const side of sides) void side
}

export function attach(config: TabSideConfig): Attachment {
  const box = mailbox<TabMail>()
  const ports: SidePorts = { ...config, send: box.send }
  void hold(
    scan(box.events, (side: Side, mail: TabMail) => step(side, mail, ports), {
      route: config.host,
      held: FRESH,
    }),
  )
  box.send(SHOW)
  return {
    show: () => box.send(SHOW),
    hide: () => box.send(HIDE),
    close: () => {
      box.send(HIDE)
      box.close()
    },
  }
}

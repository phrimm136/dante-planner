import { mailbox, scan } from '@/lib/async'
import type { Duration, Instant } from '@/lib/time'
import { assertNever } from '@/lib/assertNever'
import type { SseEventType } from '../schemas/SseEnvelopeSchemas'
import type { FrameSignal, TransportEvent } from './sseStream'
import {
  initialState,
  linkOf,
  step,
  wakeOf,
  type StreamEffect,
  type StreamEvent,
  type StreamPolicy,
  type StreamState,
} from './streamMachine'

export type Held =
  | { readonly kind: 'none' }
  | { readonly kind: 'connection'; readonly id: number; readonly abort: () => void }

export type Alarm =
  | { readonly kind: 'off' }
  | { readonly kind: 'armed'; readonly cancel: () => void }

export type Shell = { readonly state: StreamState; readonly held: Held; readonly alarm: Alarm }

export type Mail =
  | { readonly kind: 'transport'; readonly connection: number; readonly event: TransportEvent }
  | { readonly kind: 'wake' }
  | { readonly kind: 'stop' }

export type Delivery =
  | { readonly kind: 'event'; readonly type: SseEventType; readonly data: string }
  | { readonly kind: 'effect'; readonly effect: StreamEffect }

export interface Advanced {
  readonly shell: Shell
  readonly deliveries: readonly Delivery[]
}

export interface Clock {
  readonly now: () => Instant
  readonly schedule: (wait: Duration, fire: () => void) => () => void
}

export interface Ports {
  readonly policy: StreamPolicy
  readonly now: () => Instant
  readonly random: () => number
  readonly connect: (connection: number) => () => void
  readonly arm: (at: Instant) => () => void
}

export interface StreamConfig {
  readonly url: string
  readonly policy: StreamPolicy
  readonly transport: (url: string, signal: AbortSignal) => AsyncIterable<TransportEvent>
  readonly random: () => number
  readonly deliver: (delivery: Delivery) => void
  readonly reportFailure: (error: unknown) => void
}

type Translated =
  | { readonly kind: 'step'; readonly event: StreamEvent }
  | { readonly kind: 'deliver'; readonly delivery: Delivery }

const RELEASED: Held = { kind: 'none' }
const OFF: Alarm = { kind: 'off' }
const HALTED: StreamState = { kind: 'halted' }
const WAKE: Mail = { kind: 'wake' }
const STOP: Mail = { kind: 'stop' }

function stepOn(event: StreamEvent): Translated {
  return { kind: 'step', event }
}

function translateSignal(signal: FrameSignal): Translated {
  switch (signal.kind) {
    case 'event':
      return { kind: 'deliver', delivery: { kind: 'event', type: signal.type, data: signal.data } }
    case 'retry':
      return stepOn({ kind: 'retryDeclared', wait: signal.wait })
    default:
      return assertNever(signal)
  }
}

function translate(event: TransportEvent): Translated {
  switch (event.kind) {
    case 'signal':
      return translateSignal(event.signal)
    case 'opened':
    case 'bytes':
    case 'rateLimited':
    case 'closed':
    case 'notFound':
    case 'unauthorized':
      return stepOn(event)
    default:
      return assertNever(event)
  }
}

function holds(held: Held, connection: number): boolean {
  switch (held.kind) {
    case 'none':
      return false
    case 'connection':
      return held.id === connection
    default:
      return assertNever(held)
  }
}

function release(held: Held): void {
  switch (held.kind) {
    case 'none':
      return
    case 'connection':
      held.abort()
      return
    default:
      assertNever(held)
  }
}

function cancel(alarm: Alarm): void {
  switch (alarm.kind) {
    case 'off':
      return
    case 'armed':
      alarm.cancel()
      return
    default:
      assertNever(alarm)
  }
}

function heldFor(state: StreamState, held: Held, ports: Ports): Held {
  const link = linkOf(state)
  switch (link.kind) {
    case 'none':
      release(held)
      return RELEASED
    case 'connection':
      if (holds(held, link.id)) return held
      release(held)
      return { kind: 'connection', id: link.id, abort: ports.connect(link.id) }
    default:
      return assertNever(link)
  }
}

function alarmFor(state: StreamState, ports: Ports): Alarm {
  const wake = wakeOf(state, ports.policy)
  switch (wake.kind) {
    case 'never':
      return OFF
    case 'at':
      return { kind: 'armed', cancel: ports.arm(wake.at) }
    default:
      return assertNever(wake)
  }
}

function reconcile(shell: Shell, state: StreamState, ports: Ports): Shell {
  const held = heldFor(state, shell.held, ports)
  if (state === shell.state && shell.alarm.kind === 'armed')
    return { state, held, alarm: shell.alarm }
  cancel(shell.alarm)
  return { state, held, alarm: alarmFor(state, ports) }
}

function transition(shell: Shell, event: StreamEvent, ports: Ports): Advanced {
  const { state, effects } = step(
    shell.state,
    event,
    { now: ports.now(), random: ports.random() },
    ports.policy,
  )
  return {
    shell: reconcile(shell, state, ports),
    deliveries: effects.map((effect): Delivery => ({ kind: 'effect', effect })),
  }
}

export function settle(state: StreamState, ports: Ports): Shell {
  return reconcile({ state, held: RELEASED, alarm: OFF }, state, ports)
}

export function advance(shell: Shell, mail: Mail, ports: Ports): Advanced {
  switch (mail.kind) {
    case 'transport':
      return holds(shell.held, mail.connection)
        ? advanceOn(shell, translate(mail.event), ports)
        : { shell, deliveries: [] }
    case 'wake':
      cancel(shell.alarm)
      return transition({ ...shell, alarm: OFF }, { kind: 'wake' }, ports)
    case 'stop':
      release(shell.held)
      cancel(shell.alarm)
      return { shell: { state: HALTED, held: RELEASED, alarm: OFF }, deliveries: [] }
    default:
      return assertNever(mail)
  }
}

function advanceOn(shell: Shell, translated: Translated, ports: Ports): Advanced {
  switch (translated.kind) {
    case 'step':
      return transition(shell, translated.event, ports)
    case 'deliver':
      return { shell, deliveries: [translated.delivery] }
    default:
      return assertNever(translated)
  }
}

function perform(config: StreamConfig, delivery: Delivery): void {
  try {
    config.deliver(delivery)
  } catch (error) {
    config.reportFailure(error)
  }
}

async function pump(
  config: StreamConfig,
  connection: number,
  signal: AbortSignal,
  send: (mail: Mail) => void,
): Promise<void> {
  for await (const event of config.transport(config.url, signal)) {
    send({ kind: 'transport', connection, event })
  }
}

async function drain(
  events: AsyncIterable<Mail>,
  first: Shell,
  ports: Ports,
  config: StreamConfig,
): Promise<void> {
  const folds = scan(
    events,
    (previous: Advanced, mail: Mail) => advance(previous.shell, mail, ports),
    { shell: first, deliveries: [] },
  )
  for await (const { deliveries } of folds) {
    deliveries.forEach((delivery) => perform(config, delivery))
  }
}

export function startStream(config: StreamConfig, clock: Clock): () => void {
  const box = mailbox<Mail>()
  const ports: Ports = {
    policy: config.policy,
    now: clock.now,
    random: config.random,
    connect: (connection) => {
      const controller = new AbortController()
      void pump(config, connection, controller.signal, box.send)
      return () => controller.abort()
    },
    arm: (at) => clock.schedule(at.since(clock.now()), () => box.send(WAKE)),
  }
  void drain(box.events, settle(initialState(config.policy, clock.now()), ports), ports, config)
  return () => {
    box.send(STOP)
    box.close()
  }
}

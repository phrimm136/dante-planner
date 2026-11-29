/// <reference lib="webworker" />
import { assertNever } from '@/lib/assertNever'
import { mailbox, scan } from '@/lib/async'
import { sseTransport } from '../lib/sseStream'
import { TabMessageSchema } from '../lib/streamMessages'
import {
  APP_STREAM_PATH,
  APP_STREAM_POLICY,
  MONOTONIC_CLOCK,
  accountOfWorkerName,
} from '../lib/streamPolicies'
import { startStream } from '../lib/streamRunner'
import { advanceHost, emptyHost, type Host, type HostMail, type HostPorts } from './appStreamHost'

declare const self: SharedWorkerGlobalScope

function reportFailure(error: unknown): void {
  console.error('SSE worker: a message or delivery failed', error)
}

async function hold(hosts: AsyncIterable<Host<MessagePort>>): Promise<void> {
  for await (const host of hosts) void host
}

function serve(account: string): void {
  const box = mailbox<HostMail<MessagePort>>()
  const ports: HostPorts<MessagePort> = {
    account,
    start: (run) =>
      startStream(
        {
          url: APP_STREAM_PATH,
          policy: APP_STREAM_POLICY,
          transport: sseTransport,
          random: Math.random,
          deliver: (delivery) => box.send({ kind: 'delivery', run, delivery }),
          reportFailure,
        },
        MONOTONIC_CLOCK,
      ),
    post: (port, message) => port.postMessage(message),
    reportFailure,
  }

  const receive = (port: MessagePort, data: unknown): void => {
    const parsed = TabMessageSchema.safeParse(data)
    if (!parsed.success) {
      reportFailure(parsed.error)
      return
    }
    const message = parsed.data
    switch (message.kind) {
      case 'attach':
        box.send({ kind: 'attach', port })
        return
      case 'detach':
        box.send({ kind: 'detach', port })
        return
      default:
        assertNever(message)
    }
  }

  self.addEventListener('connect', (event) => {
    event.ports.forEach((port) => {
      port.addEventListener('message', (message) => receive(port, message.data))
      port.start()
    })
  })

  void hold(scan(box.events, (host, mail) => advanceHost(host, mail, ports), emptyHost()))
}

const named = accountOfWorkerName(self.name)
switch (named.kind) {
  case 'named':
    serve(named.account)
    break
  case 'unnamed':
    reportFailure(new Error(`SSE worker: the name ${named.name} names no account`))
    break
  default:
    assertNever(named)
}

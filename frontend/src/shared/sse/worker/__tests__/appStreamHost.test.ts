import { describe, expect, it, vi } from 'vitest'

import type { WorkerMessage } from '../../lib/streamMessages'
import type { Delivery } from '../../lib/streamRunner'
import { advanceHost, emptyHost, type Host, type HostMail, type HostPorts } from '../appStreamHost'

type Port = 'p1' | 'p2' | 'p3'

interface Recorder {
  readonly ports: HostPorts<Port>
  readonly start: ReturnType<typeof vi.fn>
  readonly stop: ReturnType<typeof vi.fn>
  readonly reportFailure: ReturnType<typeof vi.fn>
  readonly received: (port: Port) => WorkerMessage[]
}

function recorder(): Recorder {
  const stop = vi.fn()
  const start = vi.fn((_run: number) => stop)
  const reportFailure = vi.fn()
  const inbox: { port: Port; message: WorkerMessage }[] = []
  return {
    ports: {
      account: 'x',
      start,
      post: (port, message) => inbox.push({ port, message }),
      reportFailure,
    },
    start,
    stop,
    reportFailure,
    received: (port) => inbox.filter((entry) => entry.port === port).map((entry) => entry.message),
  }
}

function run(mails: readonly HostMail<Port>[], ports: HostPorts<Port>, from = emptyHost<Port>()) {
  return mails.reduce((host: Host<Port>, mail) => advanceHost(host, mail, ports), from)
}

const attach = (port: Port): HostMail<Port> => ({ kind: 'attach', port })
const REFETCHED: WorkerMessage = { kind: 'effect', effect: { kind: 'refetch' } }
const REFUSED: WorkerMessage = { kind: 'effect', effect: { kind: 'unauthorized' } }
const detach = (port: Port): HostMail<Port> => ({ kind: 'detach', port })
const delivery = (value: Delivery, run = 1): HostMail<Port> => ({
  kind: 'delivery',
  run,
  delivery: value,
})
const connected = (data: string): Delivery => ({ kind: 'event', type: 'connected', data })
const CONNECTED_X = connected('{"account":"x"}')
const EVENT: Delivery = { kind: 'event', type: 'notify:comment', data: '{}' }

describe('advanceHost — attach and detach', () => {
  it('starts the stream on the first attach', () => {
    const r = recorder()

    const host = run([attach('p1')], r.ports)

    expect(host.ports).toEqual(['p1'])
    expect(host.feed.kind).toBe('running')
    expect(r.start).toHaveBeenCalledTimes(1)
  })

  it('starts nothing on a second attach', () => {
    const r = recorder()

    const host = run([attach('p1'), attach('p2')], r.ports)

    expect(host.ports).toEqual(['p1', 'p2'])
    expect(r.start).toHaveBeenCalledTimes(1)
  })

  it('stops the stream on the last detach', () => {
    const r = recorder()

    const host = run([attach('p1'), attach('p2'), detach('p1'), detach('p2')], r.ports)

    expect(host.ports).toEqual([])
    expect(host.feed.kind).toBe('stopped')
    expect(r.stop).toHaveBeenCalledTimes(1)
  })

  it('keeps the stream running on a detach that leaves a port', () => {
    const r = recorder()

    const host = run([attach('p1'), attach('p2'), detach('p1')], r.ports)

    expect(host.ports).toEqual(['p2'])
    expect(host.feed.kind).toBe('running')
    expect(r.stop).not.toHaveBeenCalled()
  })

  it('holds the same port attaching twice as one port', () => {
    const r = recorder()

    const host = run([attach('p1'), attach('p1')], r.ports)

    expect(host.ports).toEqual(['p1'])
    expect(r.start).toHaveBeenCalledTimes(1)
  })

  it('changes nothing on a detach of a port that never attached', () => {
    const r = recorder()
    const before = run([attach('p1')], r.ports)

    const after = advanceHost(before, detach('p2'), r.ports)

    expect(after).toBe(before)
    expect(r.stop).not.toHaveBeenCalled()
  })
})

describe('advanceHost — deliveries', () => {
  it('posts an event of a verified run to every attached port', () => {
    const r = recorder()

    run([attach('p1'), attach('p2'), delivery(CONNECTED_X), delivery(EVENT)], r.ports)

    expect(r.received('p1')).toEqual([CONNECTED_X, EVENT])
    expect(r.received('p2')).toEqual([CONNECTED_X, EVENT])
  })

  it('tells every port to refetch on a reopen', () => {
    const r = recorder()

    run(
      [attach('p1'), attach('p2'), delivery({ kind: 'effect', effect: { kind: 'refetch' } })],
      r.ports,
    )

    expect(r.received('p1')).toEqual([REFETCHED])
    expect(r.received('p2')).toEqual([REFETCHED])
  })

  it('tells every port of a 401, ends the feed, and starts again on the next attach', () => {
    const r = recorder()

    const endedHost = run(
      [attach('p1'), attach('p2'), delivery({ kind: 'effect', effect: { kind: 'unauthorized' } })],
      r.ports,
    )

    expect(r.received('p1')).toEqual([REFUSED])
    expect(r.received('p2')).toEqual([REFUSED])
    expect(r.stop).toHaveBeenCalledTimes(1)
    expect(endedHost.feed.kind).toBe('ended')

    const reattached = advanceHost(endedHost, attach('p3'), r.ports)

    expect(reattached.feed.kind).toBe('running')
    expect(r.start).toHaveBeenCalledTimes(2)
  })

  it('reports a stream-gone effect and changes nothing', () => {
    const r = recorder()
    const before = run([attach('p1')], r.ports)

    const after = advanceHost(
      before,
      delivery({ kind: 'effect', effect: { kind: 'streamGone', report: () => {} } }),
      r.ports,
    )

    expect(after).toBe(before)
    expect(r.reportFailure).toHaveBeenCalledTimes(1)
    expect(r.received('p1')).toEqual([])
  })
})

describe('advanceHost — runs', () => {
  const UNAUTHORIZED: Delivery = { kind: 'effect', effect: { kind: 'unauthorized' } }

  it('numbers each run it starts', () => {
    const r = recorder()

    run([attach('p1'), detach('p1'), attach('p1')], r.ports)

    expect(r.start.mock.calls).toEqual([[1], [2]])
  })

  it.each([
    ['an event', EVENT],
    ['an unauthorized effect', UNAUTHORIZED],
  ])('drops %s of run 1 that arrives while run 2 is running', (_case, stale) => {
    const r = recorder()
    const second = run([attach('p1'), detach('p1'), attach('p1')], r.ports)

    const after = advanceHost(second, delivery(stale, 1), r.ports)

    expect(after).toBe(second)
    expect(r.received('p1')).toEqual([])
    expect(r.stop).toHaveBeenCalledTimes(1)
  })

  it('posts nothing for a delivery that arrives while the feed is stopped', () => {
    const r = recorder()
    const stoppedHost = run([attach('p1'), detach('p1')], r.ports)

    const after = advanceHost(stoppedHost, delivery(CONNECTED_X, 1), r.ports)

    expect(after).toBe(stoppedHost)
    expect(r.received('p1')).toEqual([])
  })

  it('posts nothing for a delivery that arrives while the feed has ended', () => {
    const r = recorder()
    const endedHost = run([attach('p1'), delivery(UNAUTHORIZED, 1)], r.ports)

    const after = advanceHost(endedHost, delivery(EVENT, 1), r.ports)

    expect(after).toBe(endedHost)
    expect(r.received('p1')).toEqual([REFUSED])
  })
})

describe('advanceHost — the account the stream states', () => {
  const verified = (r: Recorder) =>
    run([attach('p1'), attach('p2'), delivery(CONNECTED_X)], r.ports)

  it('verifies a run whose connected states the worker account and then posts its events', () => {
    const r = recorder()

    const host = run([delivery(EVENT)], r.ports, verified(r))

    expect(host.feed).toMatchObject({ kind: 'running', run: 1, stated: 'verified' })
    expect(r.received('p1')).toEqual([CONNECTED_X, EVENT])
    expect(r.received('p2')).toEqual([CONNECTED_X, EVENT])
  })

  it('ends a run whose connected states another account and tells every port to refetch', () => {
    const r = recorder()
    const pending = run([attach('p1'), attach('p2')], r.ports)

    const ended = run([delivery(connected('{"account":"y"}')), delivery(EVENT)], r.ports, pending)

    expect(r.stop).toHaveBeenCalledTimes(1)
    expect(r.received('p1')).toEqual([REFETCHED])
    expect(r.received('p2')).toEqual([REFETCHED])
    expect(ended.feed.kind).toBe('ended')

    const restarted = advanceHost(ended, attach('p3'), r.ports)

    expect(r.start).toHaveBeenCalledTimes(2)
    expect(restarted.feed).toMatchObject({ kind: 'running', run: 2, stated: 'pending' })
  })

  it('treats a connected it cannot read as another account and reports it', () => {
    const r = recorder()
    const pending = run([attach('p1'), attach('p2')], r.ports)

    const ended = advanceHost(pending, delivery(connected('{}')), r.ports)

    expect(r.reportFailure).toHaveBeenCalledTimes(1)
    expect(r.stop).toHaveBeenCalledTimes(1)
    expect(r.received('p1')).toEqual([REFETCHED])
    expect(ended.feed.kind).toBe('ended')
  })

  it('posts no event before connected and reports it', () => {
    const r = recorder()
    const pending = run([attach('p1'), attach('p2')], r.ports)

    const after = advanceHost(pending, delivery(EVENT), r.ports)

    expect(r.received('p1')).toEqual([])
    expect(r.received('p2')).toEqual([])
    expect(r.reportFailure).toHaveBeenCalledTimes(1)
    expect(after.feed).toMatchObject({ kind: 'running', stated: 'pending' })
  })

  it('waits for connected again after a reopen', () => {
    const r = recorder()

    const host = run(
      [delivery({ kind: 'effect', effect: { kind: 'refetch' } }), delivery(EVENT)],
      r.ports,
      verified(r),
    )

    expect(host.feed).toMatchObject({ kind: 'running', stated: 'pending' })
    expect(r.received('p1')).toEqual([CONNECTED_X, REFETCHED])
  })
})

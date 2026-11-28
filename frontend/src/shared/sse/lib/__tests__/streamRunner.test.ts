import { describe, expect, it, vi } from 'vitest'

import { mailbox, type Mailbox } from '@/lib/async'
import { Instant } from '@/lib/time'
import { APP_STREAM_POLICY } from '../streamPolicies'
import { initialState } from '../streamMachine'
import type { TransportEvent } from '../sseStream'
import {
  advance,
  settle,
  startStream,
  type Advanced,
  type Clock,
  type Delivery,
  type Mail,
  type Ports,
  type Shell,
} from '../streamRunner'

const WAKE: Mail = { kind: 'wake' }
const OPENED: TransportEvent = { kind: 'opened' }

function fakeClock() {
  const time = { ms: 0 }
  const sequence = { last: 0 }
  const peak = { timers: 0 }
  const timers = new Map<number, { readonly at: number; readonly fire: () => void }>()
  const clock: Clock = {
    now: () => Instant.ofMonotonicMs(time.ms),
    schedule: (wait, fire) => {
      sequence.last += 1
      const id = sequence.last
      timers.set(id, { at: time.ms + wait.toMs(), fire })
      peak.timers = Math.max(peak.timers, timers.size)
      return () => timers.delete(id)
    },
  }
  const passTo = (ms: number) => {
    time.ms = ms
    const due = [...timers.entries()].filter(([, timer]) => timer.at <= ms)
    due.forEach(([id]) => timers.delete(id))
    due.forEach(([, timer]) => timer.fire())
  }
  const fireEarly = () => {
    const pending = [...timers.entries()]
    pending.forEach(([id]) => timers.delete(id))
    pending.forEach(([, timer]) => timer.fire())
  }
  return { clock, timers, peak, passTo, fireEarly }
}

function harness() {
  const { clock, timers, peak, passTo, fireEarly } = fakeClock()
  const opens: number[] = []
  const aborts: number[] = []
  const inbox: Mail[] = []
  const ports: Ports = {
    policy: APP_STREAM_POLICY,
    now: clock.now,
    random: () => 0,
    connect: (connection) => {
      opens.push(connection)
      return () => aborts.push(connection)
    },
    arm: (at) => clock.schedule(at.since(clock.now()), () => inbox.push(WAKE)),
  }
  const shell = { current: settle(initialState(APP_STREAM_POLICY, clock.now()), ports) }
  const post = (mail: Mail): Advanced => {
    const result = advance(shell.current, mail, ports)
    shell.current = result.shell
    return result
  }
  const at = (ms: number) => {
    passTo(ms)
    inbox.splice(0).forEach(post)
  }
  const transport = (connection: number, event: TransportEvent) =>
    post({ kind: 'transport', connection, event })
  const fireEarlyAt = (ms: number) => {
    fireEarly()
    at(ms)
  }
  return { shell, opens, aborts, timers, peak, post, at, fireEarlyAt, transport, ports }
}

describe('stream runner shell', () => {
  it('advance makes held and alarm match the projections', () => {
    const run = harness()

    run.at(500)
    run.transport(1, OPENED)
    run.at(500 + APP_STREAM_POLICY.silenceLimit.toMs())

    expect(run.opens).toEqual([1])
    expect(run.aborts).toEqual([1])
    expect(run.shell.current.held).toEqual({ kind: 'none' })

    run.at(500 + APP_STREAM_POLICY.silenceLimit.toMs() + APP_STREAM_POLICY.baseDelay.toMs() / 2)

    expect(run.opens).toEqual([1, 2])
    expect(run.peak.timers).toBe(1)
  })

  it('a wake that arrives before the wait ends re-arms the alarm for the wait end', () => {
    const run = harness()
    run.at(499)

    run.post(WAKE)

    expect(run.shell.current.state).toMatchObject({ kind: 'running', phase: { kind: 'waiting' } })
    expect(run.shell.current.alarm.kind).toBe('armed')
    expect([...run.timers.values()].map((timer) => timer.at)).toEqual([500])

    run.at(500)

    expect(run.opens).toEqual([1])
  })

  it('a wake that arrives before the silence deadline re-arms the alarm for the deadline', () => {
    const run = harness()
    run.at(500)
    run.transport(1, OPENED)
    const deadline = 500 + APP_STREAM_POLICY.silenceLimit.toMs()
    run.at(deadline - 1)

    run.post(WAKE)

    expect(run.shell.current.held).toMatchObject({ kind: 'connection', id: 1 })
    expect([...run.timers.values()].map((timer) => timer.at)).toEqual([deadline])
  })

  it('a timer that fires before the wait ends arms a new one for the wait end', () => {
    const run = harness()

    run.fireEarlyAt(499)

    expect(run.shell.current.state).toMatchObject({ kind: 'running', phase: { kind: 'waiting' } })
    expect([...run.timers.values()].map((timer) => timer.at)).toEqual([500])

    run.at(500)

    expect(run.opens).toEqual([1])
  })

  it('a timer that fires before the silence deadline arms a new one for the deadline', () => {
    const run = harness()
    run.at(500)
    run.transport(1, OPENED)
    const deadline = 500 + APP_STREAM_POLICY.silenceLimit.toMs()

    run.fireEarlyAt(deadline - 1)

    expect(run.shell.current.state).toMatchObject({ kind: 'running', phase: { kind: 'open' } })
    expect([...run.timers.values()].map((timer) => timer.at)).toEqual([deadline])
  })

  it('aborts a fetch that never answers', () => {
    const run = harness()
    run.at(500)
    run.at(500 + APP_STREAM_POLICY.silenceLimit.toMs())

    expect(run.opens).toEqual([1])
    expect(run.aborts).toEqual([1])

    run.at(500 + APP_STREAM_POLICY.silenceLimit.toMs() + APP_STREAM_POLICY.baseDelay.toMs() / 2)

    expect(run.opens).toEqual([1, 2])
  })

  it('opens nothing before the initial wait ends', () => {
    const run = harness()

    run.at(499)

    expect(run.opens).toEqual([])
    expect(run.timers.size).toBe(1)
  })

  it('drops mail of a connection that is no longer held', () => {
    const run = harness()
    run.at(500)
    run.transport(1, { kind: 'closed' })
    run.at(1000)
    const before: Shell = run.shell.current

    const result = run.transport(1, OPENED)

    expect(run.shell.current.held).toMatchObject({ kind: 'connection', id: 2 })
    expect(result.shell).toBe(before)
    expect(result.deliveries).toEqual([])
  })

  it('hands a frame event out as a delivery without a state change', () => {
    const run = harness()
    run.at(500)
    run.transport(1, OPENED)
    const before = run.shell.current

    const result = run.transport(1, {
      kind: 'signal',
      signal: { kind: 'event', type: 'notify:comment', data: '{}' },
    })

    expect(result.shell).toBe(before)
    expect(result.deliveries).toEqual([{ kind: 'event', type: 'notify:comment', data: '{}' }])
  })

  it.each([
    ['waiting', [] as const],
    ['connecting', [500] as const],
    ['open', [500, 'opened'] as const],
  ])('a stop mail while %s releases everything', (_phase, script) => {
    const run = harness()
    script.forEach((move) => (move === 'opened' ? run.transport(1, OPENED) : run.at(move)))

    const result = run.post({ kind: 'stop' })

    expect(result.shell.held).toEqual({ kind: 'none' })
    expect(result.shell.alarm).toEqual({ kind: 'off' })
    expect(run.timers.size).toBe(0)
    expect(run.aborts).toEqual(run.opens)
  })
})

describe('startStream', () => {
  function scriptedTransport() {
    const connections: Mailbox<TransportEvent>[] = []
    const transport = (_url: string, signal: AbortSignal) => {
      const box = mailbox<TransportEvent>()
      signal.addEventListener('abort', box.close)
      connections.push(box)
      return box.events
    }
    return { connections, transport }
  }

  it('a throwing handler does not end the stream', async () => {
    const { clock, timers, passTo } = fakeClock()
    const { connections, transport } = scriptedTransport()
    const delivered: Delivery[] = []
    const deliver = vi.fn((delivery: Delivery) => {
      delivered.push(delivery)
      if (delivered.length === 1) throw new Error('handler failure')
    })
    const reportFailure = vi.fn()
    const stop = startStream(
      {
        url: '/stream',
        policy: APP_STREAM_POLICY,
        transport,
        random: () => 0,
        deliver,
        reportFailure,
      },
      clock,
    )

    passTo(500)
    await vi.waitFor(() => expect(connections).toHaveLength(1))
    const [connection] = connections
    const event = (data: string): TransportEvent => ({
      kind: 'signal',
      signal: { kind: 'event', type: 'notify:comment', data },
    })
    connection?.send(OPENED)
    connection?.send(event('first'))
    connection?.send(event('second'))
    connection?.send({ kind: 'closed' })

    await vi.waitFor(() => expect(delivered).toHaveLength(2))
    await vi.waitFor(() => expect(timers.size).toBe(1))
    expect(delivered).toEqual([
      { kind: 'event', type: 'notify:comment', data: 'first' },
      { kind: 'event', type: 'notify:comment', data: 'second' },
    ])
    expect(reportFailure).toHaveBeenCalledTimes(1)
    stop()
  })

  it('stopped before its initial wait ends, it opens nothing', async () => {
    const { clock, timers, passTo } = fakeClock()
    const { connections, transport } = scriptedTransport()
    const stop = startStream(
      {
        url: '/stream',
        policy: APP_STREAM_POLICY,
        transport,
        random: () => 0,
        deliver: () => {},
        reportFailure: () => {},
      },
      clock,
    )

    stop()
    await vi.waitFor(() => expect(timers.size).toBe(0))
    passTo(10000)
    await Promise.resolve()

    expect(connections).toEqual([])
  })
})

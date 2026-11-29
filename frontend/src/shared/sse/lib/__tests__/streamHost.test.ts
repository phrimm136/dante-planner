import { afterEach, describe, expect, it, vi } from 'vitest'

import { attach, streamHostOf, TAB_HOST, type StreamHost, type TabSideConfig } from '../streamHost'
import type { Delivery } from '../streamRunner'

class FakePort extends EventTarget {
  readonly posted: unknown[] = []
  closed = false
  started = false

  start(): void {
    this.started = true
  }

  postMessage(message: unknown): void {
    if (!this.closed) this.posted.push(structuredClone(message))
  }

  close(): void {
    this.closed = true
  }

  receive(data: unknown): void {
    if (!this.closed) this.dispatchEvent(new MessageEvent('message', { data }))
  }
}

class FakeSharedWorker extends EventTarget {
  static readonly instances: FakeSharedWorker[] = []
  readonly port = new FakePort()
  readonly url: string | URL
  readonly options: WorkerOptions

  constructor(url: string | URL, options: WorkerOptions) {
    super()
    this.url = url
    this.options = options
    FakeSharedWorker.instances.push(this)
  }

  fail(): void {
    this.dispatchEvent(new Event('error'))
  }
}

function workerHost(): StreamHost {
  return {
    kind: 'worker',
    account: 'x',
    open: () => new FakeSharedWorker('worker.js', {}) as unknown as SharedWorker,
  }
}

function only(): FakeSharedWorker {
  expect(FakeSharedWorker.instances).toHaveLength(1)
  return FakeSharedWorker.instances[0]!
}

function side(host: StreamHost) {
  const stop = vi.fn()
  const openStream = vi.fn(() => stop)
  const perform = vi.fn<(delivery: Delivery) => void>()
  const reportFailure = vi.fn()
  const config: TabSideConfig = { host, openStream, perform, reportFailure }
  return { config, stop, openStream, perform, reportFailure }
}

async function flush() {
  await new Promise((resolve) => setTimeout(resolve, 0))
}

afterEach(() => {
  FakeSharedWorker.instances.length = 0
  vi.unstubAllGlobals()
})

describe('streamHostOf', () => {
  it('gives a tab stream that checks the account to a scope without SharedWorker', () => {
    const scope: object = {}

    expect(streamHostOf(scope as typeof globalThis, 'x')).toEqual({
      kind: 'tab',
      expects: { kind: 'account', account: 'x' },
    })
  })

  it('gives a worker host that opens the app stream worker by name', () => {
    vi.stubGlobal('SharedWorker', FakeSharedWorker)

    const host = streamHostOf(globalThis, 'x')
    if (host.kind !== 'worker') throw new Error('expected the worker host')
    host.open()

    expect(only().options).toEqual({ type: 'module', name: 'app-sse-x' })
    expect(String(only().url)).toContain('appStreamWorker')
  })
})

describe('attach — worker host', () => {
  it('posts one attach on a started port and opens no tab stream', async () => {
    const s = side(workerHost())

    attach(s.config)
    await flush()

    expect(only().port.started).toBe(true)
    expect(only().port.posted).toEqual([{ kind: 'attach' }])
    expect(s.openStream).not.toHaveBeenCalled()
  })

  it('posts one detach and closes the port on close', async () => {
    const s = side(workerHost())

    attach(s.config).close()
    await flush()

    expect(only().port.posted).toEqual([{ kind: 'attach' }, { kind: 'detach' }])
    expect(only().port.closed).toBe(true)
  })

  it('switches to a tab stream once on a worker error and ignores the worker after it', async () => {
    const s = side(workerHost())
    attach(s.config)
    await flush()
    const worker = only()
    worker.port.receive({ kind: 'event', type: 'notify:comment', data: '{}' })
    await flush()

    worker.fail()
    await flush()
    worker.fail()
    worker.port.receive({ kind: 'event', type: 'notify:comment', data: '{}' })
    await flush()

    expect(s.openStream).toHaveBeenCalledTimes(1)
    expect(s.perform.mock.calls).toEqual([
      [{ kind: 'event', type: 'notify:comment', data: '{}' }],
      [{ kind: 'effect', effect: { kind: 'refetch' } }],
    ])
    expect(worker.port.closed).toBe(true)
  })

  it('opens a tab stream when the constructor throws', async () => {
    const s = side({
      kind: 'worker',
      account: 'x',
      open: () => {
        throw new Error('SharedWorker refused')
      },
    })

    attach(s.config)
    await flush()

    expect(s.openStream).toHaveBeenCalledTimes(1)
    expect(s.reportFailure).toHaveBeenCalledTimes(1)
  })

  it('detaches on hide and attaches a fresh port on show', async () => {
    const s = side(workerHost())
    const attachment = attach(s.config)
    await flush()

    attachment.hide()
    await flush()
    attachment.show()
    await flush()

    const [first, second] = FakeSharedWorker.instances
    expect(first?.port.posted).toEqual([{ kind: 'attach' }, { kind: 'detach' }])
    expect(first?.port.closed).toBe(true)
    expect(second?.port.posted).toEqual([{ kind: 'attach' }])
  })

  it('keeps the tab stream it fell back to across hide and show', async () => {
    const s = side(workerHost())
    const attachment = attach(s.config)
    await flush()
    only().fail()
    await flush()

    attachment.hide()
    await flush()
    attachment.show()
    await flush()

    expect(FakeSharedWorker.instances).toHaveLength(1)
    expect(s.stop).toHaveBeenCalledTimes(1)
    expect(s.openStream).toHaveBeenCalledTimes(2)
  })

  it('performs each message that parses', async () => {
    const s = side(workerHost())
    attach(s.config)
    await flush()

    only().port.receive({ kind: 'event', type: 'notify:comment', data: '{}' })
    only().port.receive({ kind: 'effect', effect: { kind: 'unauthorized' } })
    await flush()

    expect(s.perform.mock.calls).toEqual([
      [{ kind: 'event', type: 'notify:comment', data: '{}' }],
      [{ kind: 'effect', effect: { kind: 'unauthorized' } }],
    ])
  })

  it('drops and reports a malformed message and still performs the next', async () => {
    const s = side(workerHost())
    attach(s.config)
    await flush()

    only().port.receive({ kind: 'event', type: 'notify:other', data: '{}' })
    only().port.receive({ kind: 'effect', effect: { kind: 'refetch' } })
    await flush()

    expect(s.reportFailure).toHaveBeenCalledTimes(1)
    expect(s.perform.mock.calls).toEqual([[{ kind: 'effect', effect: { kind: 'refetch' } }]])
  })

  it('reports a consumer that throws and still performs the next message', async () => {
    const s = side(workerHost())
    s.perform.mockImplementationOnce(() => {
      throw new Error('consumer threw')
    })
    attach(s.config)
    await flush()

    only().port.receive({ kind: 'effect', effect: { kind: 'refetch' } })
    only().port.receive({ kind: 'effect', effect: { kind: 'unauthorized' } })
    await flush()

    expect(s.reportFailure).toHaveBeenCalledTimes(1)
    expect(s.perform).toHaveBeenCalledTimes(2)
  })
})

describe('attach — refetch on a resume', () => {
  it('refetches nothing on the first attach', async () => {
    const s = side(workerHost())

    attach(s.config)
    await flush()

    expect(s.perform).not.toHaveBeenCalled()
  })

  it('refetches once on a show after a hide', async () => {
    const s = side(workerHost())
    const attachment = attach(s.config)
    await flush()

    attachment.hide()
    attachment.show()
    await flush()

    expect(s.perform.mock.calls).toEqual([[{ kind: 'effect', effect: { kind: 'refetch' } }]])
  })

  it('refetches once when it falls back to a tab stream after having been attached', async () => {
    const s = side(workerHost())
    attach(s.config)
    await flush()

    only().fail()
    await flush()

    expect(s.perform.mock.calls).toEqual([[{ kind: 'effect', effect: { kind: 'refetch' } }]])
    expect(s.openStream).toHaveBeenCalledTimes(1)
  })

  it('refetches nothing when the constructor throws at the first attach', async () => {
    const s = side({
      kind: 'worker',
      account: 'x',
      open: () => {
        throw new Error('SharedWorker refused')
      },
    })

    attach(s.config)
    await flush()

    expect(s.perform).not.toHaveBeenCalled()
  })
})

describe('attach — tab host', () => {
  it('opens a tab stream and stops it on close', async () => {
    const s = side(TAB_HOST)

    attach(s.config).close()
    await flush()

    expect(s.openStream).toHaveBeenCalledTimes(1)
    expect(s.stop).toHaveBeenCalledTimes(1)
    expect(FakeSharedWorker.instances).toHaveLength(0)
  })
})

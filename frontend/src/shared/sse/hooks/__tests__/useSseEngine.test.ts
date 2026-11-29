import { createElement, type ReactNode } from 'react'
import { renderHook, act } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'

import { onUnauthorized } from '@/lib/api'
import { APP_STREAM_PATH, APP_STREAM_POLICY } from '../../lib/streamPolicies'
import { useSseEngine, type SseEngineConfig } from '../useSseEngine'

const STREAM_PATH = '/api/sse/subscribe'
const INITIAL_DELAY_MS = APP_STREAM_POLICY.initialDelay.toMs()
const encoder = new TextEncoder()

interface StreamHandle {
  readonly url: string
  readonly signal: AbortSignal
  readonly push: (chunk: string) => void
  readonly end: () => void
}

const streams: StreamHandle[] = []

function openStream(url: string, signal: AbortSignal): Response {
  const controllers: ReadableStreamDefaultController<Uint8Array>[] = []
  const body = new ReadableStream<Uint8Array>({
    start(controller) {
      controllers.push(controller)
    },
  })
  streams.push({
    url,
    signal,
    push: (chunk) => controllers.forEach((c) => c.enqueue(encoder.encode(chunk))),
    end: () => controllers.forEach((c) => c.close()),
  })
  return new Response(body, { status: 200 })
}

function lastStream(): StreamHandle {
  const stream = streams.at(-1)
  if (stream === undefined) throw new Error('the engine opened no stream')
  return stream
}

async function settle() {
  await act(async () => {
    await vi.advanceTimersByTimeAsync(0)
  })
}

async function advance(ms: number) {
  await act(async () => {
    await vi.advanceTimersByTimeAsync(ms)
  })
  await settle()
}

type TabConfig = Extract<SseEngineConfig, { host: 'tab' }>
type BrowserConfig = Extract<SseEngineConfig, { host: 'browser' }>

function config(overrides: Partial<TabConfig> = {}): SseEngineConfig {
  return {
    host: 'tab',
    shouldConnect: true,
    url: STREAM_PATH,
    policy: APP_STREAM_POLICY,
    onEvent: () => {},
    refetchOnReconnect: [],
    ...overrides,
  }
}

function browserConfig(overrides: Partial<BrowserConfig> = {}): SseEngineConfig {
  return {
    host: 'browser',
    account: 'x',
    onEvent: () => {},
    refetchOnReconnect: [],
    ...overrides,
  }
}

const queryClient = new QueryClient()

function wrapper({ children }: { children: ReactNode }) {
  return createElement(QueryClientProvider, { client: queryClient }, children)
}

function renderEngine(initial: SseEngineConfig) {
  return renderHook((props: SseEngineConfig) => useSseEngine(props), {
    initialProps: initial,
    wrapper,
  })
}

class FakePort extends EventTarget {
  readonly posted: unknown[] = []
  closed = false

  start(): void {}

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

function onlyWorker(): FakeSharedWorker {
  expect(FakeSharedWorker.instances).toHaveLength(1)
  return FakeSharedWorker.instances[0]!
}

async function receive(worker: FakeSharedWorker, data: unknown) {
  worker.port.receive(data)
  await settle()
}

function pageTransition(type: 'pagehide' | 'pageshow', persisted: boolean) {
  act(() => {
    window.dispatchEvent(Object.assign(new Event(type), { persisted }))
  })
}

beforeEach(() => {
  vi.useFakeTimers()
  streams.length = 0
  vi.spyOn(Math, 'random').mockReturnValue(0)
  vi.spyOn(globalThis, 'fetch').mockImplementation((input: unknown, init: RequestInit = {}) =>
    Promise.resolve(openStream(String(input), init.signal ?? new AbortController().signal)),
  )
})

afterEach(() => {
  vi.useRealTimers()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
  FakeSharedWorker.instances.length = 0
})

describe('useSseEngine — gate', () => {
  it('opens one stream after the initial delay', async () => {
    renderEngine(config())

    await advance(INITIAL_DELAY_MS - 1)
    expect(streams).toHaveLength(0)

    await advance(1)
    expect(streams).toHaveLength(1)
    expect(lastStream().url).toContain(STREAM_PATH)
  })

  it('opens nothing while the gate is closed', async () => {
    renderEngine(config({ shouldConnect: false }))

    await advance(INITIAL_DELAY_MS * 10)

    expect(streams).toHaveLength(0)
  })

  it('aborts the stream and opens no other when the gate closes', async () => {
    const { rerender } = renderEngine(config())
    await advance(INITIAL_DELAY_MS)
    const stream = lastStream()

    rerender(config({ shouldConnect: false }))
    await advance(APP_STREAM_POLICY.maxDelay.toMs() * 2)

    expect(stream.signal.aborted).toBe(true)
    expect(streams).toHaveLength(1)
  })

  it('aborts the stream and opens no other on unmount', async () => {
    const { unmount } = renderEngine(config())
    await advance(INITIAL_DELAY_MS)
    const stream = lastStream()

    act(() => unmount())
    await advance(APP_STREAM_POLICY.maxDelay.toMs() * 2)

    expect(stream.signal.aborted).toBe(true)
    expect(streams).toHaveLength(1)
  })

  it('opens a fresh stream on a url change, whose first open refetches nothing', async () => {
    const invalidate = vi.spyOn(queryClient, 'invalidateQueries')
    const { rerender } = renderEngine(config({ refetchOnReconnect: [['k']] }))
    await advance(INITIAL_DELAY_MS)
    const first = lastStream()

    rerender(config({ url: '/api/other', refetchOnReconnect: [['k']] }))
    await advance(INITIAL_DELAY_MS)

    expect(first.signal.aborted).toBe(true)
    expect(streams).toHaveLength(2)
    expect(lastStream().url).toContain('/api/other')
    expect(invalidate).not.toHaveBeenCalled()
  })

  it('opens the new url when only the url changes', async () => {
    const { rerender } = renderEngine(config())
    await advance(INITIAL_DELAY_MS)
    const first = lastStream()

    rerender(config({ url: '/api/moved' }))
    await advance(INITIAL_DELAY_MS)

    expect(first.signal.aborted).toBe(true)
    expect(streams).toHaveLength(2)
    expect(lastStream().url).toContain('/api/moved')
  })

  it('keeps the stream when only the handlers change', async () => {
    const { rerender } = renderEngine(config())
    await advance(INITIAL_DELAY_MS)

    rerender(config({ onEvent: () => {} }))
    await advance(INITIAL_DELAY_MS)

    expect(streams).toHaveLength(1)
    expect(lastStream().signal.aborted).toBe(false)
  })
})

describe('useSseEngine — latest config', () => {
  it('delivers an event to the handler of the latest render', async () => {
    const stale = vi.fn()
    const latest = vi.fn()
    const { rerender } = renderEngine(config({ onEvent: stale }))
    await advance(INITIAL_DELAY_MS)

    rerender(config({ onEvent: latest }))
    lastStream().push('event: notify:comment\ndata: {"a":1}\n\n')
    await settle()

    expect(stale).not.toHaveBeenCalled()
    expect(latest).toHaveBeenCalledWith({ type: 'notify:comment', data: '{"a":1}' })
  })

  it('invalidates the key list of the latest render when the stream reopens', async () => {
    const invalidate = vi.spyOn(queryClient, 'invalidateQueries')
    const { rerender } = renderEngine(config({ refetchOnReconnect: [['old']] }))
    await advance(INITIAL_DELAY_MS)

    rerender(config({ refetchOnReconnect: [['new']] }))
    lastStream().end()
    await settle()
    await advance(APP_STREAM_POLICY.baseDelay.toMs())

    expect(streams).toHaveLength(2)
    expect(invalidate).toHaveBeenCalledTimes(1)
    expect(invalidate).toHaveBeenCalledWith({ queryKey: ['new'] })
  })
})

describe('useSseEngine — browser host without SharedWorker', () => {
  it('opens the app stream from the tab', async () => {
    renderEngine(browserConfig())

    await advance(INITIAL_DELAY_MS)

    expect(streams).toHaveLength(1)
    expect(lastStream().url).toContain(APP_STREAM_PATH)
  })
})

describe('useSseEngine — the tab fallback checks the account the stream states', () => {
  const EVENT_FRAME = 'event: notify:comment\ndata: {"a":1}\n\n'
  const EVENT = { type: 'notify:comment', data: '{"a":1}' }
  const connectedFrame = (data: string) => `event: connected\ndata: ${data}\n\n`

  async function opened(overrides: Partial<BrowserConfig>) {
    const onEvent = vi.fn()
    const invalidate = vi.spyOn(queryClient, 'invalidateQueries')
    renderEngine(browserConfig({ onEvent, refetchOnReconnect: [['a'], ['b']], ...overrides }))
    await advance(INITIAL_DELAY_MS)
    return { onEvent, invalidate }
  }

  it('delivers the events of a stream that states the account', async () => {
    const { onEvent } = await opened({ account: 'x' })

    lastStream().push(connectedFrame('{"account":"x"}'))
    lastStream().push(EVENT_FRAME)
    await settle()

    expect(onEvent).toHaveBeenLastCalledWith(EVENT)
  })

  it('refetches once and delivers nothing of a stream that states another account until it reopens right', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {})
    const { onEvent, invalidate } = await opened({ account: 'x' })

    lastStream().push(connectedFrame('{"account":"y"}'))
    lastStream().push(EVENT_FRAME)
    await settle()

    expect(invalidate.mock.calls).toEqual([[{ queryKey: ['a'] }], [{ queryKey: ['b'] }]])
    expect(onEvent).not.toHaveBeenCalled()

    lastStream().end()
    await settle()
    await advance(APP_STREAM_POLICY.baseDelay.toMs())
    expect(streams).toHaveLength(2)
    lastStream().push(connectedFrame('{"account":"x"}'))
    lastStream().push(EVENT_FRAME)
    await settle()

    expect(onEvent).toHaveBeenLastCalledWith(EVENT)
  })

  it('delivers nothing of a reopened connection until its connected states the account again', async () => {
    const reported = vi.spyOn(console, 'error').mockImplementation(() => {})
    const { onEvent } = await opened({ account: 'x' })
    lastStream().push(connectedFrame('{"account":"x"}'))
    await settle()

    lastStream().end()
    await settle()
    await advance(APP_STREAM_POLICY.baseDelay.toMs())
    expect(streams).toHaveLength(2)
    onEvent.mockClear()
    lastStream().push(EVENT_FRAME)
    await settle()

    expect(onEvent).not.toHaveBeenCalled()
    expect(reported).toHaveBeenCalledTimes(1)

    lastStream().push(connectedFrame('{"account":"x"}'))
    lastStream().push(EVENT_FRAME)
    await settle()

    expect(onEvent).toHaveBeenLastCalledWith(EVENT)
  })

  it('delivers the events of a host: tab stream whose connected names no account', async () => {
    const onEvent = vi.fn()
    renderEngine(config({ onEvent }))
    await advance(INITIAL_DELAY_MS)

    lastStream().push(connectedFrame('{}'))
    lastStream().push(EVENT_FRAME)
    await settle()

    expect(onEvent).toHaveBeenLastCalledWith(EVENT)
  })
})

describe('useSseEngine — browser host with SharedWorker', () => {
  beforeEach(() => {
    vi.stubGlobal('SharedWorker', FakeSharedWorker)
  })

  it('attaches to one worker named after the account and opens no stream from the tab', async () => {
    renderEngine(browserConfig())
    await advance(INITIAL_DELAY_MS * 10)

    expect(onlyWorker().options).toEqual({ type: 'module', name: 'app-sse-x' })
    expect(onlyWorker().port.posted).toEqual([{ kind: 'attach' }])
    expect(streams).toHaveLength(0)
  })

  it('posts one detach and closes the port when the gate closes', async () => {
    const { rerender } = renderEngine(browserConfig())
    await settle()

    rerender({ host: 'closed' })
    await settle()

    expect(onlyWorker().port.posted).toEqual([{ kind: 'attach' }, { kind: 'detach' }])
    expect(onlyWorker().port.closed).toBe(true)
  })

  it('posts one detach and closes the port on unmount', async () => {
    const { unmount } = renderEngine(browserConfig())
    await settle()

    act(() => unmount())
    await settle()

    expect(onlyWorker().port.posted).toEqual([{ kind: 'attach' }, { kind: 'detach' }])
    expect(onlyWorker().port.closed).toBe(true)
  })

  it('opens its own stream on a worker error and ignores the worker after it', async () => {
    const onEvent = vi.fn()
    renderEngine(browserConfig({ onEvent }))
    await settle()
    const worker = onlyWorker()

    act(() => worker.fail())
    await settle()
    act(() => worker.fail())
    await receive(worker, { kind: 'event', type: 'notify:comment', data: '{}' })
    await advance(INITIAL_DELAY_MS)

    expect(streams).toHaveLength(1)
    expect(lastStream().url).toContain(APP_STREAM_PATH)
    expect(onEvent).not.toHaveBeenCalled()
  })

  it('opens its own stream when the constructor throws', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {})
    vi.stubGlobal(
      'SharedWorker',
      class {
        constructor() {
          throw new Error('SharedWorker refused')
        }
      },
    )
    renderEngine(browserConfig())

    await advance(INITIAL_DELAY_MS)

    expect(streams).toHaveLength(1)
    expect(lastStream().url).toContain(APP_STREAM_PATH)
  })

  it('detaches on pagehide and attaches again on a persisted pageshow', async () => {
    renderEngine(browserConfig())
    await settle()

    pageTransition('pagehide', true)
    await settle()
    pageTransition('pageshow', true)
    await settle()

    const [first, second] = FakeSharedWorker.instances
    expect(first?.port.posted).toEqual([{ kind: 'attach' }, { kind: 'detach' }])
    expect(first?.port.closed).toBe(true)
    expect(second?.port.posted).toEqual([{ kind: 'attach' }])
  })

  it('attaches nothing on a pageshow that was not restored from the cache', async () => {
    renderEngine(browserConfig())
    await settle()

    pageTransition('pageshow', false)
    await settle()

    expect(onlyWorker().port.posted).toEqual([{ kind: 'attach' }])
  })

  it('hands a received event to onEvent', async () => {
    const onEvent = vi.fn()
    renderEngine(browserConfig({ onEvent }))
    await settle()

    await receive(onlyWorker(), { kind: 'event', type: 'notify:comment', data: '{"a":1}' })

    expect(onEvent).toHaveBeenCalledExactlyOnceWith({ type: 'notify:comment', data: '{"a":1}' })
  })

  it('invalidates each declared key once on refetch', async () => {
    const invalidate = vi.spyOn(queryClient, 'invalidateQueries')
    renderEngine(browserConfig({ refetchOnReconnect: [['a'], ['b']] }))
    await settle()

    await receive(onlyWorker(), { kind: 'effect', effect: { kind: 'refetch' } })

    expect(invalidate.mock.calls).toEqual([[{ queryKey: ['a'] }], [{ queryKey: ['b'] }]])
  })

  it('calls the unauthorized listeners once on unauthorized', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => {})
    const listener = vi.fn()
    const stopListening = onUnauthorized(listener)
    renderEngine(browserConfig())
    await settle()

    await receive(onlyWorker(), { kind: 'effect', effect: { kind: 'unauthorized' } })
    stopListening()

    expect(listener).toHaveBeenCalledTimes(1)
  })

  it('drops and reports a malformed message and still performs the next', async () => {
    const reported = vi.spyOn(console, 'error').mockImplementation(() => {})
    const onEvent = vi.fn()
    renderEngine(browserConfig({ onEvent }))
    await settle()

    await receive(onlyWorker(), { kind: 'event', type: 'notify:comment' })
    await receive(onlyWorker(), { kind: 'event', type: 'notify:comment', data: '{}' })

    expect(reported).toHaveBeenCalledTimes(1)
    expect(onEvent).toHaveBeenCalledExactlyOnceWith({ type: 'notify:comment', data: '{}' })
  })

  it('attaches, detaches and attaches again across a mount, an unmount and a mount', async () => {
    const first = renderEngine(browserConfig())
    act(() => first.unmount())
    renderEngine(browserConfig())
    await settle()

    const [unmounted, mounted] = FakeSharedWorker.instances
    expect(FakeSharedWorker.instances).toHaveLength(2)
    expect(unmounted?.port.posted).toEqual([{ kind: 'attach' }, { kind: 'detach' }])
    expect(unmounted?.port.closed).toBe(true)
    expect(mounted?.port.posted).toEqual([{ kind: 'attach' }])
    expect(mounted?.port.closed).toBe(false)
  })

  it('invalidates nothing on the first attach', async () => {
    const invalidate = vi.spyOn(queryClient, 'invalidateQueries')
    renderEngine(browserConfig({ refetchOnReconnect: [['a'], ['b']] }))
    await advance(INITIAL_DELAY_MS)

    expect(invalidate).not.toHaveBeenCalled()
  })

  it('invalidates each declared key once on a persisted pageshow after a pagehide', async () => {
    const invalidate = vi.spyOn(queryClient, 'invalidateQueries')
    renderEngine(browserConfig({ refetchOnReconnect: [['a'], ['b']] }))
    await settle()

    pageTransition('pagehide', true)
    pageTransition('pageshow', true)
    await settle()

    expect(invalidate.mock.calls).toEqual([[{ queryKey: ['a'] }], [{ queryKey: ['b'] }]])
  })

  it('invalidates each declared key once and opens one stream on a worker error after attach', async () => {
    const invalidate = vi.spyOn(queryClient, 'invalidateQueries')
    renderEngine(browserConfig({ refetchOnReconnect: [['a'], ['b']] }))
    await settle()

    act(() => onlyWorker().fail())
    await settle()
    await advance(INITIAL_DELAY_MS)

    expect(invalidate.mock.calls).toEqual([[{ queryKey: ['a'] }], [{ queryKey: ['b'] }]])
    expect(streams).toHaveLength(1)
  })

  it('invalidates nothing when the constructor throws at the first attach', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {})
    const invalidate = vi.spyOn(queryClient, 'invalidateQueries')
    vi.stubGlobal(
      'SharedWorker',
      class {
        constructor() {
          throw new Error('SharedWorker refused')
        }
      },
    )
    renderEngine(browserConfig({ refetchOnReconnect: [['a'], ['b']] }))

    await advance(INITIAL_DELAY_MS)

    expect(invalidate).not.toHaveBeenCalled()
    expect(streams).toHaveLength(1)
  })

  it('detaches from the old account worker and attaches to the new account worker', async () => {
    const { rerender } = renderEngine(browserConfig({ account: 'x' }))
    await settle()

    rerender(browserConfig({ account: 'y' }))
    await settle()

    const [before, after] = FakeSharedWorker.instances
    expect(FakeSharedWorker.instances).toHaveLength(2)
    expect(before?.options.name).toBe('app-sse-x')
    expect(before?.port.posted).toEqual([{ kind: 'attach' }, { kind: 'detach' }])
    expect(before?.port.closed).toBe(true)
    expect(after?.options.name).toBe('app-sse-y')
    expect(after?.port.posted).toEqual([{ kind: 'attach' }])
  })

  it('non-goal 581 @sse @client — A host: tab config never constructs a worker', async () => {
    renderEngine(config())

    await advance(INITIAL_DELAY_MS)

    expect(FakeSharedWorker.instances).toHaveLength(0)
    expect(streams).toHaveLength(1)
  })
})

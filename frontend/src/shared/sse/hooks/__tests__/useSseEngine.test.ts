import { createElement, type ReactNode } from 'react'
import { renderHook, act } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest'

import { APP_STREAM_POLICY } from '../../lib/streamPolicies'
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

function config(overrides: Partial<SseEngineConfig> = {}): SseEngineConfig {
  return {
    shouldConnect: true,
    streamKey: 'a',
    url: STREAM_PATH,
    policy: APP_STREAM_POLICY,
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

  it('opens a fresh stream on a key change, whose first open refetches nothing', async () => {
    const invalidate = vi.spyOn(queryClient, 'invalidateQueries')
    const { rerender } = renderEngine(config({ refetchOnReconnect: [['k']] }))
    await advance(INITIAL_DELAY_MS)
    const first = lastStream()

    rerender(config({ streamKey: 'b', url: '/api/other', refetchOnReconnect: [['k']] }))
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

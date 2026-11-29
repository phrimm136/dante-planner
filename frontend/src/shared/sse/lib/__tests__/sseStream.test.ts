import { afterEach, describe, expect, it, vi } from 'vitest'

import { assertNever } from '@/lib/assertNever'
import { sseTransport, type FrameSignal, type TransportEvent } from '../sseStream'

const encoder = new TextEncoder()

type Plain =
  | { readonly kind: 'opened' | 'bytes' }
  | { readonly kind: 'event'; readonly type: string; readonly data: string }
  | { readonly kind: 'retry'; readonly ms: number }
  | { readonly kind: 'rateLimited'; readonly ms: number }
  | { readonly kind: 'ended'; readonly end: string }

function plainSignal(signal: FrameSignal): Plain {
  switch (signal.kind) {
    case 'event':
      return { kind: 'event', type: signal.type, data: signal.data }
    case 'retry':
      return { kind: 'retry', ms: signal.wait.toMs() }
    default:
      return assertNever(signal)
  }
}

function plain(event: TransportEvent): Plain {
  switch (event.kind) {
    case 'opened':
    case 'bytes':
      return { kind: event.kind }
    case 'signal':
      return plainSignal(event.signal)
    case 'rateLimited':
      return { kind: 'rateLimited', ms: event.floor.toMs() }
    case 'closed':
    case 'notFound':
    case 'unauthorized':
      return { kind: 'ended', end: event.kind }
    default:
      return assertNever(event)
  }
}

function bodyOf(chunks: readonly (string | Uint8Array)[]): ReadableStream<Uint8Array> {
  return new ReadableStream<Uint8Array>({
    start(controller) {
      chunks.forEach((chunk) =>
        controller.enqueue(typeof chunk === 'string' ? encoder.encode(chunk) : chunk),
      )
      controller.close()
    },
  })
}

function serve(response: () => Promise<Response>) {
  vi.spyOn(globalThis, 'fetch').mockImplementation(response)
}

async function collect(signal: AbortSignal = new AbortController().signal): Promise<Plain[]> {
  const seen: Plain[] = []
  for await (const event of sseTransport('/api/sse/subscribe', signal)) seen.push(plain(event))
  return seen
}

const OPENED: Plain = { kind: 'opened' }
const BYTES: Plain = { kind: 'bytes' }
const CLOSED: Plain = { kind: 'ended', end: 'closed' }

async function framesOf(chunks: readonly (string | Uint8Array)[]): Promise<Plain[]> {
  serve(() => Promise.resolve(new Response(bodyOf(chunks), { status: 200 })))
  return collect()
}

afterEach(() => {
  vi.restoreAllMocks()
})

describe('sseTransport', () => {
  it('a heartbeat comment yields bytes and no signal', async () => {
    expect(await framesOf([':heartbeat\n\n'])).toEqual([OPENED, BYTES, CLOSED])
  })

  it('a frame becomes signals', async () => {
    expect(await framesOf(['retry: 5000\nevent: notify:comment\ndata: {}\n\n'])).toEqual([
      OPENED,
      BYTES,
      { kind: 'retry', ms: 5000 },
      { kind: 'event', type: 'notify:comment', data: '{}' },
      CLOSED,
    ])
  })

  it('drops a frame with no data and a frame whose type is outside the vocabulary', async () => {
    expect(await framesOf(['event: notify:comment\n\n', 'event: nope\ndata: 1\n\n'])).toEqual([
      OPENED,
      BYTES,
      BYTES,
      CLOSED,
    ])
  })

  it('joins data lines with a newline', async () => {
    expect(await framesOf(['event: comment:added\ndata: a\ndata: b\n\n'])).toEqual([
      OPENED,
      BYTES,
      { kind: 'event', type: 'comment:added', data: 'a\nb' },
      CLOSED,
    ])
  })

  it('a frame split across two chunks is one signal', async () => {
    expect(await framesOf(['event: notify:comment\nda', 'ta: {"a":1}\n\n'])).toEqual([
      OPENED,
      BYTES,
      BYTES,
      { kind: 'event', type: 'notify:comment', data: '{"a":1}' },
      CLOSED,
    ])
  })

  it('a CRLF pair split across chunks ends one line', async () => {
    expect(await framesOf(['event: notify:comment\r', '\ndata: 1\r\n\r', '\n'])).toEqual([
      OPENED,
      BYTES,
      BYTES,
      BYTES,
      { kind: 'event', type: 'notify:comment', data: '1' },
      CLOSED,
    ])
  })

  it('a multi-byte character split across chunks decodes whole', async () => {
    const bytes = encoder.encode('event: notify:comment\ndata: 한\n\n')
    const cut = bytes.indexOf(0xed) + 1

    expect(await framesOf([bytes.slice(0, cut), bytes.slice(cut)])).toEqual([
      OPENED,
      BYTES,
      BYTES,
      { kind: 'event', type: 'notify:comment', data: '한' },
      CLOSED,
    ])
  })

  it('a 429 without Retry-After yields rateLimited ZERO', async () => {
    serve(() => Promise.resolve(new Response(null, { status: 429 })))

    expect(await collect()).toEqual([{ kind: 'rateLimited', ms: 0 }])
  })

  it('a 429 with Retry-After yields its seconds', async () => {
    serve(() =>
      Promise.resolve(new Response(null, { status: 429, headers: { 'Retry-After': '13' } })),
    )

    expect(await collect()).toEqual([{ kind: 'rateLimited', ms: 13000 }])
  })

  it('a 429 with an unparseable Retry-After yields rateLimited ZERO', async () => {
    serve(() =>
      Promise.resolve(
        new Response(null, { status: 429, headers: { 'Retry-After': 'Wed, 21 Oct 2015' } }),
      ),
    )

    expect(await collect()).toEqual([{ kind: 'rateLimited', ms: 0 }])
  })

  it('a 404 yields ended notFound and a 401 ended unauthorized', async () => {
    serve(() => Promise.resolve(new Response(null, { status: 404 })))
    expect(await collect()).toEqual([{ kind: 'ended', end: 'notFound' }])

    serve(() => Promise.resolve(new Response(null, { status: 401 })))
    expect(await collect()).toEqual([{ kind: 'ended', end: 'unauthorized' }])
  })

  it('another refused status yields ended closed', async () => {
    serve(() => Promise.resolve(new Response(null, { status: 503 })))

    expect(await collect()).toEqual([CLOSED])
  })

  it('a rejected fetch yields ended closed', async () => {
    serve(() => Promise.reject(new TypeError('network down')))

    expect(await collect()).toEqual([CLOSED])
  })

  it('opens the stream with credentials and the event-stream Accept header', async () => {
    serve(() => Promise.resolve(new Response(null, { status: 404 })))
    await collect()

    expect(globalThis.fetch).toHaveBeenCalledWith(
      expect.stringContaining('/api/sse/subscribe'),
      expect.objectContaining({ credentials: 'include', headers: { Accept: 'text/event-stream' } }),
    )
  })

  it('an abort while a read is pending ends the stream', async () => {
    const controller = new AbortController()
    serve(() => Promise.resolve(new Response(new ReadableStream<Uint8Array>({}), { status: 200 })))
    const events = sseTransport('/api/sse/subscribe', controller.signal)

    const first = await events.next()
    const second = events.next()
    await new Promise((resolve) => setTimeout(resolve, 0))
    controller.abort()
    const third = await events.next()

    expect(first).toEqual({ done: false, value: { kind: 'opened' } })
    expect(await second).toEqual({ done: false, value: { kind: 'closed' } })
    expect(third).toEqual({ done: true, value: undefined })
  })

  it('an abort while the fetch is pending ends the stream', async () => {
    const controller = new AbortController()
    serve(
      () =>
        new Promise<Response>((_resolve, reject) => {
          controller.signal.addEventListener('abort', () => reject(new DOMException('aborted')))
        }),
    )

    const seen = collect(controller.signal)
    controller.abort()

    expect(await seen).toEqual([CLOSED])
  })
})

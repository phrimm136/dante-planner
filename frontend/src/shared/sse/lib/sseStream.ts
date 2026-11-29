import { SSE_TRANSPORT } from '@/lib/constants/api'
import { scan } from '@/lib/async'
import { env } from '@/lib/env'
import { Duration } from '@/lib/time'
import { SseEventTypeSchema, type SseEventType } from '../schemas/SseEnvelopeSchemas'

export type FrameSignal =
  | { readonly kind: 'event'; readonly type: SseEventType; readonly data: string }
  | { readonly kind: 'retry'; readonly wait: Duration }

export type TransportEvent =
  | { readonly kind: 'opened' }
  | { readonly kind: 'bytes' }
  | { readonly kind: 'rateLimited'; readonly floor: Duration }
  | { readonly kind: 'closed' }
  | { readonly kind: 'notFound' }
  | { readonly kind: 'unauthorized' }
  | { readonly kind: 'signal'; readonly signal: FrameSignal }

export interface FrameParse {
  readonly rest: string
  readonly signals: readonly FrameSignal[]
}

interface FrameFields {
  readonly type: string
  readonly data: readonly string[]
  readonly retry: readonly Duration[]
}

const LINE_SEPARATOR = '\n'
const FRAME_SEPARATOR = '\n\n'
const FIELD_SEPARATOR = ':'
const DEFAULT_EVENT_TYPE = 'message'
const VALUE_PADDING = ' '
const LINE_ENDINGS = /\r\n?/g
const CARRIAGE_RETURN = '\r'
const NO_FIELDS: FrameFields = { type: DEFAULT_EVENT_TYPE, data: [], retry: [] }
const CLOSED: TransportEvent = { kind: 'closed' }
const BYTES: TransportEvent = { kind: 'bytes' }

export const EMPTY_PARSE: FrameParse = { rest: '', signals: [] }

function readField(fields: FrameFields, line: string): FrameFields {
  if (line.length === 0 || line.startsWith(FIELD_SEPARATOR)) return fields
  const boundary = line.indexOf(FIELD_SEPARATOR)
  const name = boundary === -1 ? line : line.slice(0, boundary)
  const raw = boundary === -1 ? '' : line.slice(boundary + 1)
  const value = raw.startsWith(VALUE_PADDING) ? raw.slice(1) : raw
  switch (name) {
    case 'event':
      return { ...fields, type: value }
    case 'data':
      return { ...fields, data: [...fields.data, value] }
    case 'retry': {
      const ms = Number(value)
      return value.length > 0 && Number.isFinite(ms) && ms >= 0
        ? { ...fields, retry: [Duration.ofMs(ms)] }
        : fields
    }
    default:
      return fields
  }
}

function frameSignals(frame: string): readonly FrameSignal[] {
  const fields = frame.split(LINE_SEPARATOR).reduce(readField, NO_FIELDS)
  const retries = fields.retry.map((wait): FrameSignal => ({ kind: 'retry', wait }))
  const type = SseEventTypeSchema.safeParse(fields.type)
  return type.success && fields.data.length > 0
    ? [...retries, { kind: 'event', type: type.data, data: fields.data.join(LINE_SEPARATOR) }]
    : retries
}

export function feedFrames(previous: FrameParse, text: string): FrameParse {
  const joined = previous.rest + text
  const heldCr = joined.endsWith(CARRIAGE_RETURN)
  const body = (heldCr ? joined.slice(0, -1) : joined).replace(LINE_ENDINGS, LINE_SEPARATOR)
  const frames = body.split(FRAME_SEPARATOR)
  const rest = frames.at(-1) ?? ''
  return {
    rest: heldCr ? rest + CARRIAGE_RETURN : rest,
    signals: frames.slice(0, -1).flatMap(frameSignals),
  }
}

function retryAfter(header: string | null): Duration {
  const text = (header ?? '').trim()
  const seconds = Number(text)
  return text.length > 0 && Number.isFinite(seconds) && seconds >= 0
    ? Duration.ofMs(seconds * SSE_TRANSPORT.RETRY_AFTER_UNIT_MS)
    : Duration.ZERO
}

function refusal(response: Response): TransportEvent {
  switch (response.status) {
    case SSE_TRANSPORT.RATE_LIMITED_STATUS:
      return {
        kind: 'rateLimited',
        floor: retryAfter(response.headers.get(SSE_TRANSPORT.RETRY_AFTER_HEADER)),
      }
    case SSE_TRANSPORT.STREAM_GONE_STATUS:
      return { kind: 'notFound' }
    case SSE_TRANSPORT.UNAUTHORIZED_STATUS:
      return { kind: 'unauthorized' }
    default:
      return CLOSED
  }
}

async function* decodedChunks(
  body: ReadableStream<Uint8Array>,
  signal: AbortSignal,
): AsyncGenerator<string, void, void> {
  const reader = body.getReader()
  const decoder = new TextDecoder()
  signal.addEventListener('abort', () => void reader.cancel().catch(() => undefined), {
    once: true,
  })
  for (;;) {
    const chunk = await reader.read()
    if (chunk.done) return
    yield decoder.decode(chunk.value, { stream: true })
  }
}

async function* frameEvents(
  body: ReadableStream<Uint8Array>,
  signal: AbortSignal,
): AsyncGenerator<TransportEvent, void, void> {
  for await (const parse of scan(decodedChunks(body, signal), feedFrames, EMPTY_PARSE)) {
    yield BYTES
    yield* parse.signals.map((frameSignal): TransportEvent => ({
      kind: 'signal',
      signal: frameSignal,
    }))
  }
}

export async function* sseTransport(
  url: string,
  signal: AbortSignal,
): AsyncGenerator<TransportEvent, void, void> {
  try {
    const response = await fetch(`${env.VITE_API_BASE_URL}${url}`, {
      credentials: 'include',
      signal,
      headers: { Accept: SSE_TRANSPORT.ACCEPT },
    })
    if (!response.ok || response.body === null) {
      yield refusal(response)
      return
    }
    yield { kind: 'opened' }
    yield* frameEvents(response.body, signal)
    yield CLOSED
  } catch {
    yield CLOSED
  }
}

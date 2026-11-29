import { z } from 'zod'

import { SSE_EVENTS } from '@/lib/constants/api'
import { assertNever } from '@/lib/assertNever'
import {
  SseConnectedSchema,
  SseEventTypeSchema,
  parseSsePayload,
  type SseEventType,
} from '../schemas/SseEnvelopeSchemas'
import type { Delivery } from './streamRunner'

export const TabMessageSchema = z.discriminatedUnion('kind', [
  z.strictObject({ kind: z.literal('attach') }).readonly(),
  z.strictObject({ kind: z.literal('detach') }).readonly(),
])

const PostedEffectSchema = z.discriminatedUnion('kind', [
  z.strictObject({ kind: z.literal('refetch') }).readonly(),
  z.strictObject({ kind: z.literal('unauthorized') }).readonly(),
])

export const WorkerMessageSchema = z.discriminatedUnion('kind', [
  z
    .strictObject({ kind: z.literal('event'), type: SseEventTypeSchema, data: z.string() })
    .readonly(),
  z.strictObject({ kind: z.literal('effect'), effect: PostedEffectSchema }).readonly(),
])

export type TabMessage = z.infer<typeof TabMessageSchema>
export type WorkerMessage = z.infer<typeof WorkerMessageSchema>

export type Stated = 'pending' | 'verified'

export type Verdict =
  | { readonly kind: 'pass'; readonly stated: Stated }
  | { readonly kind: 'early'; readonly type: SseEventType }
  | { readonly kind: 'differs' }
  | { readonly kind: 'unreadable'; readonly error: unknown }

function connectedVerdict(data: string, account: string): Verdict {
  const stated = parseSsePayload(data, SseConnectedSchema)
  if (!stated.ok) return { kind: 'unreadable', error: stated.error }
  return stated.value.account === account
    ? { kind: 'pass', stated: 'verified' }
    : { kind: 'differs' }
}

function eventVerdict(stated: Stated, type: SseEventType, data: string, account: string): Verdict {
  if (type === SSE_EVENTS.CONNECTED) return connectedVerdict(data, account)
  switch (stated) {
    case 'pending':
      return { kind: 'early', type }
    case 'verified':
      return { kind: 'pass', stated }
    default:
      return assertNever(stated)
  }
}

export function verdictOf(stated: Stated, delivery: Delivery, account: string): Verdict {
  switch (delivery.kind) {
    case 'event':
      return eventVerdict(stated, delivery.type, delivery.data, account)
    case 'effect':
      return { kind: 'pass', stated: delivery.effect.kind === 'refetch' ? 'pending' : stated }
    default:
      return assertNever(delivery)
  }
}

import { z } from 'zod'

import { SSE_EVENTS, type SseEventType } from '@/lib/constants/api'
import { err, ok, type Result } from '@/lib/result'

export const SseEventTypeSchema = z.enum(SSE_EVENTS)

/**
 * The routing shell around a server event, for the types delivered as an
 * envelope rather than as their bare payload.
 */
export const SseEnvelopeSchema = z.object({
  type: SseEventTypeSchema,
  userId: z.number().optional(),
  plannerId: z.string().optional(),
  entityId: z.string().optional(),
  payload: z.unknown().optional(),
})

export const SseConnectedSchema = z.strictObject({ account: z.string() })

/**
 * The bare payload of an `account_suspended` event.
 */
export const SseAccountSuspendedSchema = z.object({
  suspensionType: z.enum(['BAN', 'TIMEOUT']),
  reason: z.string(),
  durationMinutes: z.number().int(),
})

export function parseSsePayload<T>(data: string, schema: z.ZodType<T>): Result<T, unknown> {
  try {
    const raw: unknown = JSON.parse(data)
    const parsed = schema.safeParse(raw)
    return parsed.success ? ok(parsed.data) : err(parsed.error)
  } catch (error) {
    return err(error)
  }
}

export type { SseEventType }
export type SseEnvelope = z.infer<typeof SseEnvelopeSchema>
export type SseAccountSuspended = z.infer<typeof SseAccountSuspendedSchema>

import fs from 'node:fs'
import path from 'node:path'
import { describe, expect, it } from 'vitest'
import { z } from 'zod'

import { SseConnectedSchema } from '../../schemas/SseEnvelopeSchemas'

const FRONTEND_ROOT = path.resolve(
  path.dirname(new URL(import.meta.url).pathname),
  '../../../../..',
)
const CONNECTED_PATH = path.resolve(FRONTEND_ROOT, '../testdata/sse-connected.json')

const ConnectedFileSchema = z.strictObject({ user: z.unknown(), comment: z.unknown() })

const connected = ConnectedFileSchema.parse(JSON.parse(fs.readFileSync(CONNECTED_PATH, 'utf-8')))

describe('the connected payload the server serializes', () => {
  it('inv 581 @sse @client — The user stream states an account the client parses', () => {
    const parsed = SseConnectedSchema.safeParse(connected.user)

    expect(parsed.success && parsed.data.account).toBe('ab12c')
  })

  it('the comment stream states no account', () => {
    expect(SseConnectedSchema.safeParse(connected.comment).success).toBe(false)
  })
})

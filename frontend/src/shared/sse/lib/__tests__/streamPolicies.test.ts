import fs from 'node:fs'
import path from 'node:path'
import { describe, expect, it } from 'vitest'
import { z } from 'zod'

import { APP_STREAM_POLICY, commentStreamPolicy } from '../streamPolicies'

const FRONTEND_ROOT = path.resolve(
  path.dirname(new URL(import.meta.url).pathname),
  '../../../../..',
)
const HEARTBEAT_PATH = path.resolve(FRONTEND_ROOT, '../testdata/sse-heartbeat.json')

const HeartbeatSchema = z.strictObject({ user: z.number(), comment: z.number() })

const heartbeat = HeartbeatSchema.parse(JSON.parse(fs.readFileSync(HEARTBEAT_PATH, 'utf-8')))

const MISSED_HEARTBEATS = 2

describe('stream policies against the server heartbeat', () => {
  it('the app stream tolerates at least two missed user-stream heartbeats', () => {
    expect(APP_STREAM_POLICY.silenceLimit.toMs()).toBeGreaterThanOrEqual(
      MISSED_HEARTBEATS * heartbeat.user,
    )
  })

  it('the comment stream tolerates at least two missed comment-stream heartbeats', () => {
    expect(commentStreamPolicy(() => {}).silenceLimit.toMs()).toBeGreaterThanOrEqual(
      MISSED_HEARTBEATS * heartbeat.comment,
    )
  })
})

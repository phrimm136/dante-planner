import { describe, expect, it } from 'vitest'

import {
  TabMessageSchema,
  WorkerMessageSchema,
  type TabMessage,
  type WorkerMessage,
} from '../streamMessages'

const TAB_MESSAGES: readonly TabMessage[] = [{ kind: 'attach' }, { kind: 'detach' }]

const WORKER_MESSAGES: readonly WorkerMessage[] = [
  { kind: 'event', type: 'notify:comment', data: '{"a":1}' },
  { kind: 'effect', effect: { kind: 'refetch' } },
  { kind: 'effect', effect: { kind: 'unauthorized' } },
]

describe('stream messages across a structured clone', () => {
  it.each(TAB_MESSAGES)('a tab message %o parses back to an equal value', (message) => {
    const parsed = TabMessageSchema.safeParse(structuredClone(message))

    expect(parsed.success && parsed.data).toEqual(message)
  })

  it.each(WORKER_MESSAGES)('a worker message %o parses back to an equal value', (message) => {
    const parsed = WorkerMessageSchema.safeParse(structuredClone(message))

    expect(parsed.success && parsed.data).toEqual(message)
  })
})

describe('stream messages refused at arrival', () => {
  it.each([
    ['an extra field', { kind: 'attach', account: 'ab12c' }],
    ['an unknown kind', { kind: 'leave' }],
    ['no kind', {}],
    ['a string', 'attach'],
  ])('a tab message with %s fails the parse', (_case, raw) => {
    expect(TabMessageSchema.safeParse(raw).success).toBe(false)
  })

  it.each([
    ['an extra field', { kind: 'effect', effect: { kind: 'refetch' }, keys: [] }],
    ['an unknown kind', { kind: 'reconnect' }],
    ['an effect that cannot be posted', { kind: 'effect', effect: { kind: 'streamGone' } }],
    ['an event type outside the vocabulary', { kind: 'event', type: 'notify:other', data: '{}' }],
    ['an event without data', { kind: 'event', type: 'notify:comment' }],
  ])('a worker message with %s fails the parse', (_case, raw) => {
    expect(WorkerMessageSchema.safeParse(raw).success).toBe(false)
  })
})

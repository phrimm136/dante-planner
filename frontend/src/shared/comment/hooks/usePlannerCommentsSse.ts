import { useState } from 'react'
import { useQueryClient } from '@tanstack/react-query'

import { SSE_EVENTS } from '@/lib/constants'
import { showErrorMessage } from '@/lib/errorPresentation'
import { assertNever } from '@/lib/utils'
import {
  SseEnvelopeSchema,
  commentStreamPolicy,
  parseSsePayload,
  useSseEngine,
  type SseEvent,
} from '@/shared/sse'

import { containsComment, insertComment } from '../lib/commentTree'
import { CommentNodeSchema } from '../schemas/CommentSchemas'
import { commentsQueryKeys } from './useCommentsQuery'

import type { CommentNode } from '../types/CommentTypes'

interface PlannerCommentCount {
  readonly plannerId: string
  readonly count: number
}

export function usePlannerCommentsSse(plannerId: string) {
  const queryClient = useQueryClient()
  const [counted, setCounted] = useState<PlannerCommentCount>({ plannerId, count: 0 })

  const resetCount = () => {
    setCounted({ plannerId, count: 0 })
  }

  const handleCommentAdded = (data: string) => {
    const envelope = parseSsePayload(data, SseEnvelopeSchema)
    if (!envelope.ok) {
      console.warn('Planner comment SSE: failed to parse comment:added event', envelope.error)
      return
    }

    const parsed = CommentNodeSchema.safeParse(envelope.value.payload)
    if (!parsed.success) {
      console.warn('Planner comment SSE: comment:added parse failed', parsed.error)
      return
    }
    const added = parsed.data

    const listKey = commentsQueryKeys.list(plannerId)
    const comments = queryClient.getQueryData<CommentNode[]>(listKey) ?? []
    if (containsComment(comments, added.id)) return

    const next = insertComment(comments, added)
    if (next) {
      queryClient.setQueryData(listKey, next)
    }
    setCounted((prev) =>
      prev.plannerId === plannerId ? { plannerId, count: prev.count + 1 } : { plannerId, count: 1 },
    )
  }

  const onEvent = ({ type, data }: SseEvent) => {
    switch (type) {
      case SSE_EVENTS.COMMENT_ADDED:
        handleCommentAdded(data)
        return
      case SSE_EVENTS.CONNECTED:
        return
      case SSE_EVENTS.NOTIFY_COMMENT:
        return
      case SSE_EVENTS.NOTIFY_RECOMMENDED:
        return
      case SSE_EVENTS.NOTIFY_PUBLISHED:
        return
      case SSE_EVENTS.SETTINGS_INVALIDATED:
        return
      case SSE_EVENTS.ACCOUNT_SUSPENDED:
        return
      default:
        assertNever(type)
    }
  }

  useSseEngine({
    shouldConnect: !!plannerId,
    streamKey: plannerId,
    url: `/api/planner/${plannerId}/comments/events`,
    policy: commentStreamPolicy(() => showErrorMessage('planner:sync.removedOnAnotherDevice')),
    onEvent,
    refetchOnReconnect: [commentsQueryKeys.list(plannerId)],
  })

  return {
    newCommentsCount: counted.plannerId === plannerId ? counted.count : 0,
    resetCount,
  }
}

import { useQueryClient } from '@tanstack/react-query'
import type { z } from 'zod'

import i18n from '@/lib/i18n'
import { COMMENT_ANCHOR_PREFIX, SSE_EVENTS } from '@/lib/constants'
import { formatUsername } from '@/lib/formatUsername'
import type { Result } from '@/lib/result'
import { assertNever } from '@/lib/assertNever'
import {
  SseAccountSuspendedSchema,
  parseSsePayload,
  useSseEngine,
  type SseEngineConfig,
  type SseEvent,
} from '@/shared/sse'
import {
  showBrowserNotification,
  isTabHidden,
  showNotificationToast,
  SseNotificationEventSchema,
  SsePublishedEventSchema,
  notificationQueryKeys,
} from '@/shared/notifications'
import { authQueryKeys, useAuthQueryNonBlocking } from '@/shared/auth'
import { useUserSettingsQuery, userSettingsKeys } from '@/shared/userSettings'

import type { SseNotificationEvent, NotificationType } from '@/shared/notifications'

const SSE_CLOSED: SseEngineConfig = { host: 'closed' }

type NotificationTitle =
  | { readonly kind: 'shown'; readonly key: string }
  | { readonly kind: 'silent' }

type NotificationLink = { readonly url: string } | Record<never, never>

function notificationTitle(type: NotificationType): NotificationTitle {
  switch (type) {
    case 'COMMENT_RECEIVED':
      return { kind: 'shown', key: 'notifications.types.commentReceived' }
    case 'REPLY_RECEIVED':
      return { kind: 'shown', key: 'notifications.types.replyReceived' }
    case 'PLANNER_RECOMMENDED':
      return { kind: 'shown', key: 'notifications.types.plannerRecommended' }
    case 'PLANNER_PUBLISHED':
      return { kind: 'silent' }
    case 'REPORT_RECEIVED':
      return { kind: 'silent' }
    default:
      return assertNever(type)
  }
}

function notificationLink(data: SseNotificationEvent): NotificationLink {
  if (!data.plannerId) return {}
  const path = `/planner/md/gesellschaft/${data.plannerId}`
  return {
    url: data.commentPublicId ? `${path}#${COMMENT_ANCHOR_PREFIX}${data.commentPublicId}` : path,
  }
}

function notificationBody(data: SseNotificationEvent): string {
  if (!data.plannerTitle) return ''
  return data.commentSnippet ? `${data.plannerTitle}: ${data.commentSnippet}` : data.plannerTitle
}

function readPayload<T>(data: string, schema: z.ZodType<T>, context: string): Result<T, unknown> {
  const payload = parseSsePayload(data, schema)
  if (!payload.ok) console.error(`[${context}] Unreadable payload:`, payload.error)
  return payload
}

function showNotificationForEvent(data: SseNotificationEvent): void {
  const title = notificationTitle(data.type)
  switch (title.kind) {
    case 'silent':
      return
    case 'shown':
      showNotification(data, i18n.t(title.key, { ns: 'common' }))
      return
    default:
      assertNever(title)
  }
}

function showNotification(data: SseNotificationEvent, title: string): void {
  const body = notificationBody(data)
  const link = notificationLink(data)
  if (isTabHidden()) {
    showBrowserNotification({ title, body, ...link })
  } else {
    showNotificationToast({ type: data.type, title, body, ...link })
  }
}

export function useAppSse(): void {
  const queryClient = useQueryClient()

  const { data: user } = useAuthQueryNonBlocking()
  const { data: settings, isLoading: isSettingsLoading } = useUserSettingsQuery()
  const syncEnabled = !isSettingsLoading && settings?.syncEnabled === true
  const notificationsEnabled =
    !isSettingsLoading &&
    (settings?.notifyComments === true ||
      settings?.notifyRecommendations === true ||
      settings?.notifyNewPublications === true)

  const wantsStream = syncEnabled || notificationsEnabled

  const handleNotification = (data: string) => {
    void queryClient.invalidateQueries({ queryKey: notificationQueryKeys.all })

    const payload = readPayload(data, SseNotificationEventSchema, 'sse notification')
    if (payload.ok) showNotificationForEvent(payload.value)
  }

  const handleAccountSuspended = (data: string) => {
    void queryClient.invalidateQueries({ queryKey: authQueryKeys.me })

    const payload = readPayload(data, SseAccountSuspendedSchema, 'sse account suspended')
    if (!payload.ok) return

    const { suspensionType, reason } = payload.value
    console.warn(`Account suspended (${suspensionType}):`, reason || 'No reason provided')
  }

  /**
   * Handle SSE published event (new planner published broadcast).
   *
   * This type is delivered as its bare payload, not as an envelope.
   */
  const handlePublished = (data: string) => {
    void queryClient.invalidateQueries({ queryKey: notificationQueryKeys.all })

    const payload = readPayload(data, SsePublishedEventSchema, 'sse published')
    if (!payload.ok) return

    const published = payload.value
    const title = i18n.t('notifications.types.plannerPublished', { ns: 'common' })
    const authorDisplay = formatUsername(published.authorEpithet, published.authorSuffix)
    const body = `${authorDisplay}: ${published.plannerTitle}`
    const url = `/planner/md/gesellschaft/${published.plannerId}`

    if (isTabHidden()) {
      showBrowserNotification({ title, body, url })
    } else {
      showNotificationToast({ type: 'PLANNER_PUBLISHED', title, body, url })
    }
  }

  const onEvent = ({ type, data }: SseEvent) => {
    switch (type) {
      case SSE_EVENTS.NOTIFY_COMMENT:
        handleNotification(data)
        return
      case SSE_EVENTS.NOTIFY_RECOMMENDED:
        handleNotification(data)
        return
      case SSE_EVENTS.NOTIFY_PUBLISHED:
        handlePublished(data)
        return
      case SSE_EVENTS.ACCOUNT_SUSPENDED:
        handleAccountSuspended(data)
        return
      case SSE_EVENTS.CONNECTED:
        return
      case SSE_EVENTS.COMMENT_ADDED:
        return
      case SSE_EVENTS.SETTINGS_INVALIDATED:
        return
      default:
        assertNever(type)
    }
  }

  useSseEngine(
    user && wantsStream
      ? {
          host: 'browser',
          account: user.usernameSuffix,
          onEvent,
          refetchOnReconnect: [
            notificationQueryKeys.all,
            authQueryKeys.me,
            userSettingsKeys.settings(),
          ],
        }
      : SSE_CLOSED,
  )
}

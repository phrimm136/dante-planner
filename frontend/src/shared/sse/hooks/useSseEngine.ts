import { useEffect, useRef } from 'react'
import { useQueryClient, type QueryClient, type QueryKey } from '@tanstack/react-query'

import { announceUnauthorized } from '@/lib/api'
import { assertNever } from '@/lib/assertNever'
import { sseTransport } from '../lib/sseStream'
import { attach, streamHostOf, TAB_HOST, type StreamHost } from '../lib/streamHost'
import type { StreamEffect, StreamPolicy } from '../lib/streamMachine'
import { APP_STREAM_PATH, APP_STREAM_POLICY, MONOTONIC_CLOCK } from '../lib/streamPolicies'
import { startStream, type Delivery } from '../lib/streamRunner'
import type { SseEventType } from '../schemas/SseEnvelopeSchemas'

export interface SseEvent {
  readonly type: SseEventType
  readonly data: string
}

interface SseHandlers {
  readonly onEvent: (event: SseEvent) => void
  readonly refetchOnReconnect: readonly QueryKey[]
}

export type SseEngineConfig =
  | (SseHandlers & {
      readonly host: 'tab'
      readonly shouldConnect: boolean
      readonly url: string
      readonly policy: StreamPolicy
    })
  | (SseHandlers & { readonly host: 'browser'; readonly account: string })
  | { readonly host: 'closed' }

type Plan =
  | { readonly kind: 'none' }
  | { readonly kind: 'tab'; readonly url: string; readonly policy: StreamPolicy }
  | { readonly kind: 'browser'; readonly account: string }

const NO_PLAN: Plan = { kind: 'none' }
const NO_STREAM_KEY = 'none'
const IGNORED: SseHandlers = { onEvent: () => {}, refetchOnReconnect: [] }

function planOf(config: SseEngineConfig): Plan {
  switch (config.host) {
    case 'tab':
      return config.shouldConnect
        ? { kind: 'tab', url: config.url, policy: config.policy }
        : NO_PLAN
    case 'browser':
      return { kind: 'browser', account: config.account }
    case 'closed':
      return NO_PLAN
    default:
      return assertNever(config)
  }
}

function keyOf(plan: Plan): string {
  switch (plan.kind) {
    case 'none':
      return NO_STREAM_KEY
    case 'tab':
      return `tab ${plan.url}`
    case 'browser':
      return `browser ${plan.account}`
    default:
      return assertNever(plan)
  }
}

function handlersOf(config: SseEngineConfig): SseHandlers {
  switch (config.host) {
    case 'tab':
      return config
    case 'browser':
      return config
    case 'closed':
      return IGNORED
    default:
      return assertNever(config)
  }
}

function performEffect(effect: StreamEffect, config: SseHandlers, queryClient: QueryClient) {
  switch (effect.kind) {
    case 'refetch':
      config.refetchOnReconnect.forEach((queryKey) => {
        void queryClient.invalidateQueries({ queryKey })
      })
      return
    case 'unauthorized':
      console.warn('SSE: Server refused the stream as unauthorized, not reconnecting')
      announceUnauthorized()
      return
    case 'streamGone':
      effect.report()
      return
    default:
      assertNever(effect)
  }
}

function deliverTo(delivery: Delivery, config: SseHandlers, queryClient: QueryClient) {
  switch (delivery.kind) {
    case 'event':
      config.onEvent({ type: delivery.type, data: delivery.data })
      return
    case 'effect':
      performEffect(delivery.effect, config, queryClient)
      return
    default:
      assertNever(delivery)
  }
}

interface Opening {
  readonly host: StreamHost
  readonly url: string
  readonly policy: StreamPolicy
  readonly followsPage: boolean
}

function openingOf(plan: Exclude<Plan, { readonly kind: 'none' }>): Opening {
  switch (plan.kind) {
    case 'tab':
      return { host: TAB_HOST, url: plan.url, policy: plan.policy, followsPage: false }
    case 'browser':
      return {
        host: streamHostOf(globalThis, plan.account),
        url: APP_STREAM_PATH,
        policy: APP_STREAM_POLICY,
        followsPage: true,
      }
    default:
      return assertNever(plan)
  }
}

export function useSseEngine(config: SseEngineConfig): void {
  const latest = useRef(config)
  useEffect(() => {
    latest.current = config
  })

  const queryClient = useQueryClient()
  const streamKey = keyOf(planOf(config))

  useEffect(() => {
    const plan = planOf(latest.current)
    if (plan.kind === 'none') return
    const { host, url, policy, followsPage } = openingOf(plan)
    const deliver = (delivery: Delivery) =>
      deliverTo(delivery, handlersOf(latest.current), queryClient)
    const reportFailure = (error: unknown) => console.error('SSE: a stream consumer threw', error)
    const attachment = attach({
      host,
      openStream: (deliverToTab) =>
        startStream(
          {
            url,
            policy,
            transport: sseTransport,
            random: Math.random,
            deliver: deliverToTab,
            reportFailure,
          },
          MONOTONIC_CLOCK,
        ),
      perform: deliver,
      reportFailure,
    })
    const onHide = () => attachment.hide()
    const onShow = (event: PageTransitionEvent) => {
      if (event.persisted) attachment.show()
    }
    if (followsPage) {
      window.addEventListener('pagehide', onHide)
      window.addEventListener('pageshow', onShow)
    }
    return () => {
      window.removeEventListener('pagehide', onHide)
      window.removeEventListener('pageshow', onShow)
      attachment.close()
    }
  }, [streamKey, queryClient])
}

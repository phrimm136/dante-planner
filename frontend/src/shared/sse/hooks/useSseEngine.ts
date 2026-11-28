import { useEffect, useRef } from 'react'
import { useQueryClient, type QueryClient, type QueryKey } from '@tanstack/react-query'

import { announceUnauthorized } from '@/lib/api'
import { Instant } from '@/lib/time'
import { assertNever } from '@/lib/utils'
import { sseTransport } from '../lib/sseStream'
import type { StreamEffect, StreamPolicy } from '../lib/streamMachine'
import { startStream, type Clock, type Delivery } from '../lib/streamRunner'
import type { SseEventType } from '../schemas/SseEnvelopeSchemas'

export interface SseEvent {
  readonly type: SseEventType
  readonly data: string
}

export interface SseEngineConfig {
  readonly shouldConnect: boolean
  readonly streamKey: string
  readonly url: string
  readonly policy: StreamPolicy
  readonly onEvent: (event: SseEvent) => void
  readonly refetchOnReconnect: readonly QueryKey[]
}

const MONOTONIC_CLOCK: Clock = {
  now: () => Instant.ofMonotonicMs(performance.now()),
  schedule: (wait, fire) => {
    const timer = setTimeout(fire, wait.toMs())
    return () => clearTimeout(timer)
  },
}

function performEffect(effect: StreamEffect, config: SseEngineConfig, queryClient: QueryClient) {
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

function deliverTo(delivery: Delivery, config: SseEngineConfig, queryClient: QueryClient) {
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

export function useSseEngine(config: SseEngineConfig): void {
  const latest = useRef(config)
  useEffect(() => {
    latest.current = config
  })

  const queryClient = useQueryClient()
  const { shouldConnect, streamKey, url } = config

  useEffect(() => {
    if (!shouldConnect) return
    return startStream(
      {
        url,
        policy: latest.current.policy,
        transport: sseTransport,
        random: Math.random,
        deliver: (delivery) => deliverTo(delivery, latest.current, queryClient),
        reportFailure: (error) => console.error('SSE: a stream consumer threw', error),
      },
      MONOTONIC_CLOCK,
    )
  }, [shouldConnect, streamKey, url, queryClient])
}

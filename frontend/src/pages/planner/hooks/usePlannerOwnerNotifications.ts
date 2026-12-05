import { useMutation, useQueryClient } from '@tanstack/react-query'

import { z } from 'zod'

import { ApiClient } from '@/lib/api'
import { validateData } from '@/lib/validation'
import { publishedPlannerQueryKeys } from './usePublishedPlannerQuery'

interface SetOwnerNotificationsInput {
  plannerId: string
  enabled: boolean
}

const OwnerNotificationsResponseSchema = z
  .object({
    ownerNotificationsEnabled: z.boolean(),
  })
  .strict()

type OwnerNotificationsResponse = z.infer<typeof OwnerNotificationsResponseSchema>

export function useSetOwnerNotifications() {
  const queryClient = useQueryClient()

  return useMutation({
    mutationFn: async ({
      plannerId,
      enabled,
    }: SetOwnerNotificationsInput): Promise<OwnerNotificationsResponse> => {
      const data = await ApiClient.patch(`/api/planner/md/${plannerId}/notifications`, {
        enabled,
      })
      return validateData(data, OwnerNotificationsResponseSchema, 'planner owner notifications')
    },
    onSuccess: (_, { plannerId }) => {
      void queryClient.invalidateQueries({
        queryKey: publishedPlannerQueryKeys.detail(plannerId),
      })
    },
    onError: (error) => {
      console.error('Set owner notifications failed:', error)
    },
  })
}

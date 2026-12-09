import { test, expect, request as playwrightRequest } from '@playwright/test'
import type { APIRequestContext } from '@playwright/test'
import { RECOMMENDED_THRESHOLD } from '@/lib/constants'
import { ProblemSchema } from '@/lib/problem'
import {
  PaginatedPlannersSchema,
  VoteResponseSchema,
} from '@/pages/planner/schemas/PlannerListSchemas'
import { NotificationInboxResponseSchema } from '@/shared/notifications/schemas/NotificationSchemas'
import { createAuthenticatedApi } from '../src/auth'
import { becomesTrue } from '../src/consistency'
import { dropPlanner, seedPublishedPlanner, type PlannerFixture } from '../src/plannerFixture'
import { closeSeedPool, createUser, deleteUser, type SeededUser } from '../src/seed'
import { LIVENESS_DEADLINE_MS, SEOUL_API } from '../src/endpoints'

test.describe.configure({ timeout: 2 * LIVENESS_DEADLINE_MS + 30_000 })

test.afterAll(closeSeedPool)

async function recommendedEntries(reader: APIRequestContext, plannerId: string) {
  const response = await reader.get('/api/planner/md/recommended?page=0&size=100')
  expect(response.status(), await response.text()).toBe(200)
  const page = PaginatedPlannersSchema.parse(await response.json())
  return page.content.filter((planner) => planner.id === plannerId)
}

async function recommendedNotifications(owner: APIRequestContext, plannerId: string) {
  const response = await owner.get('/api/notifications/inbox?page=0&size=100')
  expect(response.status(), await response.text()).toBe(200)
  const inbox = NotificationInboxResponseSchema.parse(await response.json())
  return inbox.notifications.filter(
    (notification) =>
      notification.notificationType === 'PLANNER_RECOMMENDED' &&
      notification.plannerId === plannerId,
  )
}

async function castUpvote(voter: APIRequestContext, plannerId: string) {
  return voter.post(`/api/planner/md/${plannerId}/upvote`, { data: { voteType: 'UP' } })
}

test('the vote that crosses the threshold puts the planner on the recommended list once', async ({
  baseURL,
}) => {
  let owner: PlannerFixture | undefined
  let reader: APIRequestContext | undefined
  const voterUsers: SeededUser[] = []
  const voters: APIRequestContext[] = []

  try {
    owner = await seedPublishedPlanner(baseURL!, 'recommended-owner')
    const plannerId = owner.plannerId
    reader = await playwrightRequest.newContext({ baseURL: SEOUL_API })
    for (let i = 0; i < RECOMMENDED_THRESHOLD; i++) {
      const user = await createUser(`recommended-voter${i}`)
      voterUsers.push(user)
      voters.push(await createAuthenticatedApi(baseURL!, user.id))
    }
    const crossing = voters[RECOMMENDED_THRESHOLD - 1]!

    for (const [index, voter] of voters.slice(0, -1).entries()) {
      const voted = await castUpvote(voter, plannerId)
      expect(voted.status(), await voted.text()).toBe(200)
      expect(VoteResponseSchema.parse(await voted.json()).upvoteCount).toBe(index + 1)
    }

    expect(await recommendedEntries(reader, plannerId)).toEqual([])
    expect(await recommendedNotifications(owner.api, plannerId)).toEqual([])

    const crossed = await castUpvote(crossing, plannerId)
    expect(crossed.status(), await crossed.text()).toBe(200)
    expect(VoteResponseSchema.parse(await crossed.json()).upvoteCount).toBe(RECOMMENDED_THRESHOLD)

    const listedAfterMs = await becomesTrue(
      async () => (await recommendedEntries(reader!, plannerId)).length > 0,
      { what: 'the planner on the recommended list' },
    )
    test
      .info()
      .annotations.push({ type: 'recommended-listed-after-ms', description: `${listedAfterMs}` })

    expect(await recommendedEntries(reader, plannerId)).toEqual([
      expect.objectContaining({ id: plannerId, upvotes: RECOMMENDED_THRESHOLD }),
    ])

    const again = await castUpvote(crossing, plannerId)
    expect(again.status(), await again.text()).toBe(409)
    expect(ProblemSchema.parse(await again.json()).code).toBe('VOTE_ALREADY_EXISTS')

    expect(await recommendedEntries(reader, plannerId)).toEqual([
      expect.objectContaining({ id: plannerId, upvotes: RECOMMENDED_THRESHOLD }),
    ])

    const ownerApi = owner.api
    const notifiedAfterMs = await becomesTrue(
      async () => (await recommendedNotifications(ownerApi, plannerId)).length > 0,
      { what: "the owner's recommended notification" },
    )
    test
      .info()
      .annotations.push({ type: 'owner-notified-after-ms', description: `${notifiedAfterMs}` })
    expect(await recommendedNotifications(ownerApi, plannerId)).toHaveLength(1)
  } finally {
    await reader?.dispose()
    for (const voter of voters) await voter.dispose()
    for (const user of voterUsers) await deleteUser(user)
    if (owner) await dropPlanner(owner)
  }
})

import type { Page } from '@playwright/test'
import { APP_STREAM_PATH } from '@/shared/sse/lib/streamPolicies'
import { test, expect } from '../src/browser'
import { watchAppStream } from '../src/appStream'
import { createAuthenticatedApi, authenticateContext } from '../src/auth'
import { dropPlanner, seedPublishedPlanner } from '../src/plannerFixture'
import { closeSeedPool, createUser, deleteUser } from '../src/seed'

test.describe.configure({ timeout: 90_000 })

const NOTIFICATION_TOAST = 'New comment'
const TOAST_GONE_TIMEOUT_MS = 30_000
const FOREIGN_SILENCE_MS = 3_000
const UNOBSERVED_ATTEMPT_MS = 5_000
const UNOBSERVED_TIMEOUT_MS = 30_000

test.afterAll(closeSeedPool)

async function openHome(page: Page): Promise<void> {
  await page.goto('/', { waitUntil: 'domcontentloaded' })
  await expect(page.locator('#seo-skeleton')).toHaveCount(0, { timeout: 20_000 })
}

function countOwnSubscribes(page: Page): () => number {
  const seen = { count: 0 }
  page.on('request', (request) => {
    if (new URL(request.url()).pathname === APP_STREAM_PATH) seen.count += 1
  })
  return () => seen.count
}

async function expectNotification(page: Page, commentText: string): Promise<void> {
  await expect(page.getByText(commentText)).toBeVisible({ timeout: 20_000 })
  await expect(page.getByText(NOTIFICATION_TOAST).first()).toBeVisible()
}

test('two pages of one context share one app stream, which outlives the first page', async ({
  browser,
  context,
  baseURL,
}) => {
  const owner = await seedPublishedPlanner(baseURL!, 'shared-stream')
  const commenter = await createUser('shared-stream-commenter')
  const commenterApi = await createAuthenticatedApi(baseURL!, commenter.id)
  const comment = async (label: string): Promise<string> => {
    const text = `e2e shared stream ${label} ${owner.plannerId.slice(0, 8)}`
    const commented = await commenterApi.post(`/api/planner/${owner.plannerId}/comments`, {
      data: { content: `<p>${text}</p>` },
    })
    expect(commented.status(), await commented.text()).toBe(201)
    return text
  }

  await authenticateContext(context, owner.user.id, baseURL!)
  const first = await context.newPage()
  const firstOwn = countOwnSubscribes(first)
  const stream = await watchAppStream(browser, first)
  try {
    await openHome(first)
    await stream.opened(0)
    const second = await context.newPage()
    const secondOwn = countOwnSubscribes(second)
    await openHome(second)

    let attempt = 0
    let delivered = ''
    await expect(async () => {
      attempt += 1
      delivered = await comment(`attempt ${String(attempt)}`)
      await expect(second.getByText(delivered)).toBeVisible({ timeout: UNOBSERVED_ATTEMPT_MS })
    }).toPass({ timeout: UNOBSERVED_TIMEOUT_MS })
    await expectNotification(first, delivered)
    await expectNotification(second, delivered)
    expect([stream.subscribes(), firstOwn(), secondOwn()]).toEqual([1, 0, 0])

    await first.close()
    await expect(second.getByText(NOTIFICATION_TOAST)).toHaveCount(0, {
      timeout: TOAST_GONE_TIMEOUT_MS,
    })

    await expectNotification(second, await comment('after close'))
    expect([stream.subscribes(), firstOwn(), secondOwn()]).toEqual([1, 0, 0])
  } finally {
    await stream.dispose()
    await commenterApi.dispose()
    await deleteUser(commenter)
    await dropPlanner(owner)
  }
})

test('a document navigation keeps the app stream delivering', async ({
  page,
  browser,
  context,
  baseURL,
}) => {
  const owner = await seedPublishedPlanner(baseURL!, 'navigated-stream')
  const commenter = await createUser('navigated-stream-commenter')
  const commenterApi = await createAuthenticatedApi(baseURL!, commenter.id)

  await authenticateContext(context, owner.user.id, baseURL!)
  const stream = await watchAppStream(browser, page)
  try {
    await page.goto('/planner/md', { waitUntil: 'domcontentloaded' })
    await expect(page.locator('#seo-skeleton')).toHaveCount(0, { timeout: 20_000 })
    await stream.opened(0)

    const beforeNavigation = stream.subscribes()
    await openHome(page)
    await stream.opened(beforeNavigation)

    const text = `e2e navigated stream ${owner.plannerId.slice(0, 8)}`
    const commented = await commenterApi.post(`/api/planner/${owner.plannerId}/comments`, {
      data: { content: `<p>${text}</p>` },
    })
    expect(commented.status(), await commented.text()).toBe(201)
    await expectNotification(page, text)
  } finally {
    await stream.dispose()
    await commenterApi.dispose()
    await deleteUser(commenter)
    await dropPlanner(owner)
  }
})

test('a tab that signs in as another account moves to the worker of that account', async ({
  browser,
  context,
  baseURL,
}) => {
  const first = await seedPublishedPlanner(baseURL!, 'account-x')
  const second = await seedPublishedPlanner(baseURL!, 'account-y')
  const commenter = await createUser('account-commenter')
  const commenterApi = await createAuthenticatedApi(baseURL!, commenter.id)
  const comment = async (owner: typeof first, label: string): Promise<string> => {
    const text = `e2e account ${label} ${owner.plannerId.slice(0, 8)}`
    const commented = await commenterApi.post(`/api/planner/${owner.plannerId}/comments`, {
      data: { content: `<p>${text}</p>` },
    })
    expect(commented.status(), await commented.text()).toBe(201)
    return text
  }

  await authenticateContext(context, first.user.id, baseURL!)
  const background = await context.newPage()
  const stream = await watchAppStream(browser, background)
  try {
    await openHome(background)
    await stream.opened(0)
    const switching = await context.newPage()
    const switchingOwn = countOwnSubscribes(switching)
    await openHome(switching)

    let attempt = 0
    await expect(async () => {
      attempt += 1
      const text = await comment(first, `attached ${String(attempt)}`)
      await expect(switching.getByText(text)).toBeVisible({ timeout: UNOBSERVED_ATTEMPT_MS })
    }).toPass({ timeout: UNOBSERVED_TIMEOUT_MS })
    const sharedWorkers = stream.subscribingWorkers()
    expect(sharedWorkers).toHaveLength(1)

    await authenticateContext(context, second.user.id, baseURL!)
    await switching.reload({ waitUntil: 'domcontentloaded' })
    await stream.opened(sharedWorkers.length)
    const workers = stream.subscribingWorkers()
    expect(workers).toHaveLength(sharedWorkers.length + 1)
    expect(sharedWorkers).not.toContain(workers.at(-1))

    const foreign = await comment(first, 'foreign')
    const own = await comment(second, 'own')
    await expect(switching.getByText(own)).toBeVisible({ timeout: 20_000 })
    await switching.waitForTimeout(FOREIGN_SILENCE_MS)
    await expect(switching.getByText(foreign)).toHaveCount(0)
    expect(switchingOwn()).toBe(0)
  } finally {
    await stream.dispose()
    await commenterApi.dispose()
    await deleteUser(commenter)
    await dropPlanner(second)
    await dropPlanner(first)
  }
})

import { expect, type Browser, type CDPSession, type Page } from '@playwright/test'
import { APP_STREAM_PATH } from '@/shared/sse/lib/streamPolicies'

const OPENED_STATUS = 200
const NETWORK_ENABLE = 'Network.enable'

type WorkerNetworkEvent =
  | { readonly kind: 'request'; readonly requestId: string; readonly url: string }
  | { readonly kind: 'response'; readonly requestId: string; readonly status: number }
  | { readonly kind: 'ended'; readonly requestId: string }
  | { readonly kind: 'other' }

const OTHER: WorkerNetworkEvent = { kind: 'other' }

interface Subscribe {
  readonly index: number
  readonly sessionId: string
  readonly worker: string
}

export interface AppStreamWatch {
  readonly subscribes: () => number
  readonly subscribingWorkers: () => readonly string[]
  readonly opened: (since: number, timeout?: number) => Promise<void>
  readonly dispose: () => Promise<void>
}

function field(value: unknown, key: string): unknown {
  return typeof value === 'object' && value !== null ? Reflect.get(value, key) : undefined
}

function networkEvent(message: string): WorkerNetworkEvent {
  const parsed: unknown = JSON.parse(message)
  const method = field(parsed, 'method')
  const params = field(parsed, 'params')
  const requestId = field(params, 'requestId')
  if (typeof requestId !== 'string') return OTHER
  if (method === 'Network.requestWillBeSent') {
    const url = field(field(params, 'request'), 'url')
    return typeof url === 'string' ? { kind: 'request', requestId, url } : OTHER
  }
  if (method === 'Network.responseReceived') {
    const status = field(field(params, 'response'), 'status')
    return typeof status === 'number' ? { kind: 'response', requestId, status } : OTHER
  }
  if (method === 'Network.loadingFailed' || method === 'Network.loadingFinished') {
    return { kind: 'ended', requestId }
  }
  return OTHER
}

function isAppStream(url: string): boolean {
  return new URL(url).pathname === APP_STREAM_PATH
}

async function contextIdOf(page: Page): Promise<string> {
  const session = await page.context().newCDPSession(page)
  const { targetInfo } = await session.send('Target.getTargetInfo')
  await session.detach()
  if (targetInfo.browserContextId === undefined)
    throw new Error('the page has no browser context id')
  return targetInfo.browserContextId
}

async function enableNetwork(
  cdp: CDPSession,
  targetId: string,
  attached: (sessionId: string) => void,
): Promise<void> {
  const { sessionId } = await cdp.send('Target.attachToTarget', { targetId, flatten: false })
  attached(sessionId)
  await cdp.send('Target.sendMessageToTarget', {
    sessionId,
    message: JSON.stringify({ id: 1, method: NETWORK_ENABLE, params: {} }),
  })
}

export async function watchAppStream(browser: Browser, page: Page): Promise<AppStreamWatch> {
  const contextId = await contextIdOf(page)
  const cdp = await browser.newBrowserCDPSession()
  const sessions = new Set<string>()
  const workerOf = new Map<string, string>()
  const requests = new Map<string, Subscribe>()
  const open = new Map<string, Subscribe>()

  const release = () => {
    const attached = [...sessions]
    sessions.clear()
    open.forEach((subscribe, requestId) => {
      if (attached.includes(subscribe.sessionId)) open.delete(requestId)
    })
    attached.forEach((sessionId) => {
      void cdp.send('Target.detachFromTarget', { sessionId }).catch(() => undefined)
    })
  }

  cdp.on('Target.targetCreated', ({ targetInfo }) => {
    if (targetInfo.type !== 'shared_worker' || targetInfo.browserContextId !== contextId) return
    void enableNetwork(cdp, targetInfo.targetId, (sessionId) => {
      sessions.add(sessionId)
      workerOf.set(sessionId, targetInfo.targetId)
    })
  })
  cdp.on('Target.receivedMessageFromTarget', ({ sessionId, message }) => {
    const event = networkEvent(message)
    switch (event.kind) {
      case 'request':
        if (isAppStream(event.url))
          requests.set(event.requestId, {
            index: requests.size,
            sessionId,
            worker: workerOf.get(sessionId) ?? sessionId,
          })
        return
      case 'response': {
        const subscribe = requests.get(event.requestId)
        if (subscribe !== undefined && event.status === OPENED_STATUS)
          open.set(event.requestId, subscribe)
        return
      }
      case 'ended':
        open.delete(event.requestId)
        return
      case 'other':
        return
    }
  })
  page.on('domcontentloaded', release)
  await cdp.send('Target.setDiscoverTargets', { discover: true })

  return {
    subscribes: () => requests.size,
    subscribingWorkers: () => [...requests.values()].map((subscribe) => subscribe.worker),
    opened: async (since, timeout = 20_000) => {
      await expect
        .poll(() => [...open.values()].some((subscribe) => subscribe.index >= since), {
          message: `no app stream request from #${String(since)} is open`,
          timeout,
        })
        .toBe(true)
    },
    dispose: async () => {
      page.off('domcontentloaded', release)
      await cdp.detach()
    },
  }
}

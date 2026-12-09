import { createSign } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { APP_URL } from './endpoints'
import { request as playwrightRequest } from '@playwright/test'
import type { BrowserContext, APIRequestContext } from '@playwright/test'

let cachedPrivateKey: string | undefined

function privateKey(): string {
  if (cachedPrivateKey) return cachedPrivateKey
  const keyFile = process.env.E2E_KEY_FILE
  if (!keyFile) {
    throw new Error('E2E_KEY_FILE must name the private key the backend under test trusts')
  }
  cachedPrivateKey = readFileSync(keyFile, 'utf8')
  return cachedPrivateKey
}

export const ACCESS_TOKEN_COOKIE = 'accessToken'

type Role = 'NORMAL' | 'MODERATOR' | 'ADMIN'

function base64url(input: Buffer | string): string {
  return Buffer.from(input).toString('base64url')
}

export function mintAccessToken(userId: number | bigint, role: Role = 'NORMAL'): string {
  const issuedAt = Math.floor(Date.now() / 1000)
  const header = { alg: 'RS256', typ: 'JWT' }
  const payload = {
    sub: String(userId),
    type: 'access',
    role,
    iat: issuedAt,
    exp: issuedAt + 60 * 60,
  }

  const signingInput = `${base64url(JSON.stringify(header))}.${base64url(JSON.stringify(payload))}`
  const signature = createSign('RSA-SHA256').update(signingInput).sign(privateKey())

  return `${signingInput}.${base64url(signature)}`
}

export async function authenticateContext(
  context: BrowserContext,
  userId: number | bigint,
  baseURL: string,
  role: Role = 'NORMAL',
): Promise<void> {
  // The cookie must live on the API hostname, not the page's: the browser sends it on the
  // SPA's cross-origin fetches, which under https requires Secure + SameSite=None.
  // Only the SPA base is substituted: a caller naming a region-pinned API host means it.
  const apiBase =
    baseURL === process.env.E2E_BASE_URL ? (process.env.E2E_API_URL ?? baseURL) : baseURL
  const { hostname, protocol } = new URL(apiBase)
  const https = protocol === 'https:'
  await context.addCookies([
    {
      name: ACCESS_TOKEN_COOKIE,
      value: mintAccessToken(userId, role),
      domain: hostname,
      path: '/',
      httpOnly: true,
      secure: https,
      ...(https ? { sameSite: 'None' as const } : {}),
    },
  ])
}

export function authHeaders(
  userId: number | bigint,
  role: Role = 'NORMAL',
): Record<string, string> {
  return { Cookie: `${ACCESS_TOKEN_COOKIE}=${mintAccessToken(userId, role)}` }
}

export async function createAuthenticatedApi(
  baseURL: string,
  userId: number | bigint,
  role: Role = 'NORMAL',
  extraCookies = '',
): Promise<APIRequestContext> {
  // Callers pass the page's base, but /api lives on its own hostname wherever the SPA and
  // API are split.
  // Only the SPA base is substituted: a caller naming a region-pinned API host means it.
  const apiBase =
    baseURL === process.env.E2E_BASE_URL ? (process.env.E2E_API_URL ?? baseURL) : baseURL

  // An explicit Cookie header replaces the context's jar on every request, so cookies the
  // server sets in responses (deviceId among them) are never sent back; a caller that needs a
  // stable one passes it here.
  const cookieSuffix = extraCookies ? `; ${extraCookies}` : ''
  return playwrightRequest.newContext({
    baseURL: apiBase,
    extraHTTPHeaders: {
      ...authHeaders(userId, role),
      Cookie: `${ACCESS_TOKEN_COOKIE}=${mintAccessToken(userId, role)}${cookieSuffix}`,
      Origin: APP_URL,
    },
  })
}

export type { Role, APIRequestContext }

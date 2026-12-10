import { describe, it, expect, beforeEach, vi } from 'vitest'
import { render, screen, fireEvent, waitFor } from '@testing-library/react'
import { Suspense } from 'react'
import { QueryClientProvider } from '@tanstack/react-query'
import type { z } from 'zod'

import { useIsBreakpoint } from '@/components/hooks/use-is-breakpoint'
import { IDENTITY_LEVEL_CAP } from '@/shared/gameData'
import { prefetchDescriptionData } from '@/test-utils/prefetchDescriptionData'
import { createTestQueryClient } from '@/test-utils/queryClient'
import IdentityDetailPage from '../IdentityDetailPage'

vi.mock('react-i18next', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react-i18next')>()
  const { identityTranslations } = await import('./identityDetailFixtures')
  return {
    ...actual,
    useTranslation: () => ({
      t: (key: string, fallback?: string) => identityTranslations[key] ?? fallback ?? key,
      i18n: { language: 'EN' },
    }),
  }
})

vi.mock('@tanstack/react-router', () => ({
  useParams: () => ({ id: '10114' }),
}))

vi.mock('@/pages/identity/hooks/useIdentityDetailData', async () => {
  const { identitySpec, identityI18n } = await import('./identityDetailFixtures')
  return {
    useIdentityDetailSpec: () => identitySpec,
    useIdentityDetailI18n: () => identityI18n,
  }
})

vi.mock('@/shared/assets/assetPaths', async (importOriginal) => {
  const actual = await importOriginal<Record<string, unknown>>()
  return Object.fromEntries(
    Object.entries(actual).map(([name, value]) => [
      name,
      typeof value === 'function' && /^get\w+Path$/.test(name)
        ? (...args: unknown[]) => ['/synthetic', name, ...args.map(String)].join('/')
        : value,
    ]),
  )
})

vi.mock('@/lib/queryOptions', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/lib/queryOptions')>()
  const { syntheticImporter } = await import('./identityDetailFixtures')
  return {
    ...actual,
    createStaticDataQueryOptions: <T, TKey extends readonly unknown[]>(
      queryKey: TKey,
      _importer: () => Promise<{ default: unknown }>,
      schema: z.ZodType<T>,
      context: string,
    ) =>
      actual.createStaticDataQueryOptions(queryKey, syntheticImporter(queryKey), schema, context),
  }
})

vi.mock('@/components/hooks/use-is-breakpoint', () => ({
  useIsBreakpoint: vi.fn(() => false),
}))

vi.mock('@/shared/sanity/hooks/usePanicInfo', () => ({
  usePanicInfo: () => ({
    data: { '9999': { name: 'Standard Panic', panicDesc: 'Standard panic effect' } },
  }),
  getPanicEntry: (_panicInfo: Record<string, unknown>, panicType: string) =>
    panicType === '9999' ? { name: 'Standard Panic', panicDesc: 'Standard panic effect' } : null,
}))

vi.mock('@/shared/filter/hooks/useUnitKeywords', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/shared/filter/hooks/useUnitKeywords')>()
  const { identityTraitLabels } = await import('./identityDetailFixtures')
  return { ...actual, useUnitKeywords: () => identityTraitLabels }
})

vi.mock('@/shared/sanity/hooks/useSanityConditionFormatter', () => ({
  useSanityConditionFormatter: () => ({
    formatAll: (conditions: string[]) => conditions.map(() => 'Formatted condition'),
  }),
}))

// Suspends on shared filter i18n; stubbed so the snapshots never race its resolution
vi.mock('@/components/layout/EntityMetaInfoI18n', () => ({
  EntityMetaInfoWithI18n: ({ season, updateDate }: { season: number; updateDate: number }) => (
    <div data-testid="entity-meta">
      {season}/{updateDate}
    </div>
  ),
}))

const LOAD_WAIT_MS = 10000

/** Waits out the progressive reveal: both layouts stack every section, Sanity last. */
async function waitForFullReveal() {
  await waitFor(
    () => {
      const revealed = screen.getAllByText(/Panic Type/i).length > 0
      if (!revealed) throw new Error('last section not revealed yet')
    },
    { timeout: LOAD_WAIT_MS },
  )
}

/** Every granular i18n boundary has resolved, so no skeleton is captured mid-flight. */
async function waitForI18nSettled(container: HTMLElement) {
  await waitFor(() => {
    if (container.querySelector('[data-slot="skeleton"]')) {
      throw new Error('granular i18n still suspended')
    }
  })
}

/**
 * Radix stamps a transient presence-animation style and useId-derived trigger
 * ids; neither has any bearing on structure, and the id counter shifts with
 * suspense resolution order across runs.
 */
function normalize(html: string): string {
  return html.replaceAll(' style="animation-duration: 0s;"', '').replace(/_r_[0-9a-z]+_/g, '_r_')
}

/** The lightbox button loads through lazy() with a null fallback, so no skeleton marks it pending. */
async function waitForExpandButton() {
  await screen.findByAltText('a11y.expandImage')
}

/** One matrix cell: mount, settle the reveal, drive uptie, return the DOM. */
async function renderCell(uptie: number): Promise<string> {
  const queryClient = createTestQueryClient()
  await prefetchDescriptionData(queryClient, 'EN')
  const { container, unmount } = render(
    <QueryClientProvider client={queryClient}>
      <Suspense fallback={<div data-testid="page-skeleton">Loading...</div>}>
        <IdentityDetailPage />
      </Suspense>
    </QueryClientProvider>,
  )

  await waitForFullReveal()

  await waitForI18nSettled(container)
  fireEvent.click(screen.getByRole('button', { name: new RegExp(`tier ${uptie}`, 'i') }))
  await waitForI18nSettled(container)
  await waitForExpandButton()

  const html = normalize(container.innerHTML)
  unmount()
  return html
}

beforeEach(() => {
  vi.mocked(useIsBreakpoint).mockReturnValue(false)
  vi.spyOn(global, 'fetch').mockImplementation(
    () => Promise.resolve({ ok: true, json: () => Promise.resolve({}) }) as Promise<Response>,
  )
})

describe('IdentityDetailPage DOM parity', () => {
  describe('desktop', () => {
    for (const uptie of [1, 2, 3, 4]) {
      it(`renders uptie ${uptie} with every skill`, async () => {
        expect(await renderCell(uptie)).toMatchSnapshot()
      })
    }
  })

  describe('mobile', () => {
    beforeEach(() => {
      vi.mocked(useIsBreakpoint).mockReturnValue(true)
    })

    for (const uptie of [1, 4]) {
      it(`renders uptie ${uptie} with every skill`, async () => {
        expect(await renderCell(uptie)).toMatchSnapshot()
      })
    }
  })

  it('renders the stats panel at a lowered level', async () => {
    const queryClient = createTestQueryClient()
    await prefetchDescriptionData(queryClient, 'EN')
    const { container } = render(
      <QueryClientProvider client={queryClient}>
        <Suspense fallback={<div data-testid="page-skeleton">Loading...</div>}>
          <IdentityDetailPage />
        </Suspense>
      </QueryClientProvider>,
    )

    await waitForFullReveal()

    const slider = screen.getByRole('slider')
    fireEvent.keyDown(slider, { key: 'ArrowLeft' })
    await waitFor(() => {
      expect(screen.getByText(`Lv. ${IDENTITY_LEVEL_CAP - 1}`)).toBeDefined()
    })
    await waitForI18nSettled(container)
    await waitForExpandButton()

    expect(normalize(container.innerHTML)).toMatchSnapshot()
  })
})

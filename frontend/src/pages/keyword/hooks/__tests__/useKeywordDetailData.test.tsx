import React from 'react'
import { describe, it, expect, vi } from 'vitest'
import { renderHook, waitFor } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import enKeywords from '@static/i18n/EN/battleKeywords.json'
import { useKeywordDetailSpec, useKeywordDetailI18n } from '../useKeywordDetailData'

vi.mock('@static/data/battleKeywordSpecList.json', async () => ({
  default: (await import('../../__tests__/__fixtures__/battleKeywordSpecList.json')).default,
}))

vi.mock('react-i18next', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react-i18next')>()
  return {
    ...actual,
    useTranslation: () => ({
      t: (key: string) => key,
      i18n: { language: 'EN' },
    }),
  }
})

function createWrapper() {
  const queryClient = new QueryClient({
    defaultOptions: {
      queries: { retry: false },
    },
  })
  return ({ children }: { children: React.ReactNode }) => (
    <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
  )
}

describe('useKeywordDetailSpec', () => {
  it('returns the spec entry for a known keyword', async () => {
    const { result } = renderHook(() => useKeywordDetailSpec('Burst'), {
      wrapper: createWrapper(),
    })

    await waitFor(() => {
      expect(result.current).toBeDefined()
      expect(result.current).toHaveProperty('buffType')
      expect(result.current).toHaveProperty('iconId')
      expect(Array.isArray(result.current?.identities)).toBe(true)
      expect(Array.isArray(result.current?.egos)).toBe(true)
      expect(Array.isArray(result.current?.egoGifts)).toBe(true)
      expect(result.current?.enemies).toHaveLength(167)
      expect(result.current?.assistants).toHaveLength(4)
      expect(result.current?.sinnerEvents).toHaveLength(8)
    })
  })

  it('returns undefined for an unknown keyword', async () => {
    const { result } = renderHook(() => useKeywordDetailSpec('NonExistentKeyword_XYZ'), {
      wrapper: createWrapper(),
    })

    await waitFor(() => {
      // The hook suspends until the query resolves, then returns undefined for missing key
      expect(result.current).toBeUndefined()
    })
  })
})

describe('useKeywordDetailI18n', () => {
  it('returns the i18n entry for a known keyword', async () => {
    const [keywordId, shippedEntry] = Object.entries(enKeywords)[0] ?? []
    if (keywordId === undefined) throw new Error('the EN keyword file carries no keyword')
    const { result } = renderHook(() => useKeywordDetailI18n(keywordId), {
      wrapper: createWrapper(),
    })

    await waitFor(() => {
      expect(result.current).toEqual(shippedEntry)
    })
  })

  it('returns undefined for an unknown keyword', async () => {
    const { result } = renderHook(() => useKeywordDetailI18n('NonExistentKeyword_XYZ'), {
      wrapper: createWrapper(),
    })

    await waitFor(() => {
      expect(result.current).toBeUndefined()
    })
  })
})

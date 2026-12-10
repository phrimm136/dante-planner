import { describe, it, expect, beforeEach, vi } from 'vitest'
import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'

import i18n from '@/lib/i18n'
import { useEntityListI18n, useEntityListSpec } from '@/shared/entityCatalog'
import { mountRoute } from '@/test-utils/mountRoute'
import BattlePage from '../BattlePage'
import { battleFilterStore } from '../stores/battleFilterStore'
import { battleModeStore } from '../stores/battleModeStore'

const LOAD_WAIT_MS = 10000
const TEST_BUDGET_MS = 30000

type Names = Record<string, Record<string, unknown>>

const spec = (sortKey: Record<string, number[]>, rest: Record<string, unknown> = {}) => ({
  cases: Object.keys(sortKey),
  chapters: [],
  themePacks: [],
  events: [],
  hidden: false,
  railwayLines: [],
  luxcavations: [],
  spriteId: '0',
  sprite: { file: '0.webp' },
  sortKey,
  ...rest,
})

const ENEMY_SPECS = {
  '99900': spec(
    { story: [2], mirrorDungeon: [2], refractionRailway: [1] },
    { chapters: ['intervallo:7.5', 'canto:8'], railwayLines: [1, 1001] },
  ),
  '99901': spec({ story: [1], mirrorDungeon: [1], luxcavation: [1] }, { luxcavations: ['exp'] }),
  '99902': spec({ story: [4], mirrorDungeon: [4] }),
  '99903': spec({ story: [5], mirrorDungeon: [5] }, { personalityId: 10106 }),
}

const ASSISTANT_SPECS = { '499901': spec({ story: [3] }) }

const SINNER_EVENT_SPECS = { '999901': spec({ story: [6] }, { chapters: ['canto:5'] }) }

const ENEMY_NAMES: Names = {
  EN: {
    '99900': { name: 'Zilu', aliases: [] },
    '99901': { name: 'Gachiwoo', aliases: [] },
    '99902': { name: 'Barber', aliases: ['???'], byCase: { mirrorDungeon: 'Refracted Barber' } },
    '99903': {
      name: 'Peccatulum Invidiae?',
      aliases: [],
      byCase: { mirrorDungeon: 'Refracted Peccatulum Invidiae?' },
    },
  },
  KR: {
    '99900': { name: '자로', aliases: [] },
    '99901': { name: '가치우', aliases: [] },
    '99902': { name: '이발사', aliases: ['???'], byCase: { mirrorDungeon: '굴절된 이발사' } },
    '99903': { name: '질투 죄종?', aliases: [], byCase: { mirrorDungeon: '굴절된 질투 죄종?' } },
  },
}

const ASSISTANT_NAMES: Names = {
  EN: { '499901': { name: 'Pwie', aliases: [] } },
  KR: { '499901': { name: '뿌이', aliases: [] } },
}

const SINNER_EVENT_NAMES: Names = {
  EN: { '999901': { name: 'Yi Sang', aliases: [] } },
  KR: { '999901': { name: '이상', aliases: [] } },
}

const IDENTITY_TITLES: Names = {
  EN: { '10106': 'W Corp. L3 Cleanup Agent' },
  KR: { '10106': 'W사 3등급 정리 요원' },
}

const FACET_NAMES = {
  chapters: {},
  railwayLines: { '1': 'Line 1', '1001': 'Line 1' },
  luxcavations: {},
  events: {},
}

const loaded = (data: unknown) => Promise.resolve({ default: data })
const inLanguage = (names: Names, language: string) => names[language] ?? names.EN

vi.mock(import('../hooks/useEnemyListData'), async (importOriginal) => {
  const actual = await importOriginal()
  const config = {
    ...actual.ENEMY_LIST,
    specImport: () => loaded(ENEMY_SPECS),
    i18nImport: (language: string) => loaded(inLanguage(ENEMY_NAMES, language)),
  }
  return {
    ...actual,
    ENEMY_LIST: config,
    useEnemyListSpec: () => useEntityListSpec(config),
    useEnemyListI18n: () => useEntityListI18n(config),
  }
})

vi.mock(import('../hooks/useAssistantListData'), async (importOriginal) => {
  const actual = await importOriginal()
  const config = {
    ...actual.ASSISTANT_LIST,
    specImport: () => loaded(ASSISTANT_SPECS),
    i18nImport: (language: string) => loaded(inLanguage(ASSISTANT_NAMES, language)),
  }
  return {
    ...actual,
    ASSISTANT_LIST: config,
    useAssistantListSpec: () => useEntityListSpec(config),
    useAssistantListI18n: () => useEntityListI18n(config),
  }
})

vi.mock(import('../hooks/useSinnerEventListData'), async (importOriginal) => {
  const actual = await importOriginal()
  const config = {
    ...actual.SINNER_EVENT_LIST,
    specImport: () => loaded(SINNER_EVENT_SPECS),
    i18nImport: (language: string) => loaded(inLanguage(SINNER_EVENT_NAMES, language)),
  }
  return {
    ...actual,
    SINNER_EVENT_LIST: config,
    useSinnerEventListSpec: () => useEntityListSpec(config),
    useSinnerEventListI18n: () => useEntityListI18n(config),
  }
})

vi.mock(import('../hooks/useBattleFacetNames'), async (importOriginal) => {
  const actual = await importOriginal()
  const config = { ...actual.BATTLE_FACET_NAMES, i18nImport: () => loaded(FACET_NAMES) }
  return {
    ...actual,
    BATTLE_FACET_NAMES: config,
    useBattleFacetNames: () => useEntityListI18n(config),
  }
})

vi.mock(import('@/pages/identity'), async (importOriginal) => {
  const actual = await importOriginal()
  const config = {
    ...actual.IDENTITY_LIST,
    i18nImport: (language: string) => loaded(inLanguage(IDENTITY_TITLES, language)),
  }
  return {
    ...actual,
    IDENTITY_LIST: config,
    useIdentityListI18n: () => useEntityListI18n(config),
  }
})

vi.mock(import('@/shared/themePack'), async (importOriginal) => ({
  ...(await importOriginal()),
  useThemePackListI18n: () => ({}),
}))

beforeEach(async () => {
  await i18n.changeLanguage('EN')
  battleFilterStore.resetAll()
  battleModeStore.setState(battleModeStore.getInitialState())
})

function renderPage() {
  mountRoute('/battle', '/battle', BattlePage)
}

function databaseText(key: string): string {
  return i18n.t(key, { ns: 'database' })
}

function modeRow() {
  return within(screen.getByRole('group', { name: databaseText('battle.facet.case') }))
}

function desktop() {
  const aside = document.querySelector('aside')
  if (aside === null) throw new Error('no desktop filter sidebar')
  return within(aside)
}

function mobileContainer(): HTMLElement {
  const aside = document.querySelector('aside')
  const mobile = aside?.nextElementSibling
  if (!(mobile instanceof HTMLElement)) throw new Error('no mobile filter panel')
  return mobile
}

function sectionTitles(container: HTMLElement): string[] {
  return Array.from(container.querySelectorAll('span.uppercase')).map(
    (span) => span.firstChild?.textContent ?? '',
  )
}

function slotHidden(id: string): boolean | undefined {
  const card = screen.queryByTestId(`battle-card-${id}`)
  if (card === null) return undefined
  return card.parentElement?.classList.contains('hidden')
}

function renderedCardIds(): string[] {
  return [...document.querySelectorAll('[data-testid^="battle-card-"]')]
    .map((card) => card.getAttribute('data-testid') ?? '')
    .filter((testId) => /^battle-card-\d+$/.test(testId))
    .map((testId) => testId.replace('battle-card-', ''))
}

async function waitForList() {
  await waitFor(
    () =>
      expect(desktop().getByPlaceholderText(databaseText('pages.battle.searchBar'))).toBeVisible(),
    { timeout: LOAD_WAIT_MS },
  )
}

function search(query: string) {
  fireEvent.change(desktop().getByPlaceholderText(databaseText('pages.battle.searchBar')), {
    target: { value: query },
  })
}

function typeButton(name: string) {
  return desktop().getByRole('button', { name })
}

describe('BattlePage', () => {
  it('shows the mode buttons first and the type filter in the panel, all types by default', async () => {
    renderPage()
    await waitForList()

    const story = modeRow().getByRole('button', { name: 'Story' })
    expect(
      modeRow()
        .getAllByRole('button')
        .map((button) => button.textContent),
    ).toEqual(['Story', 'Lux', 'MD', 'RR', 'Reflectrial'])
    expect(story).toHaveAttribute('aria-pressed', 'true')
    for (const name of ['Enemies', 'Assist Units', 'Sinners?']) {
      expect(typeButton(name)).toHaveAttribute('aria-pressed', 'false')
      expect(
        story.compareDocumentPosition(typeButton(name)) & Node.DOCUMENT_POSITION_FOLLOWING,
      ).toBeTruthy()
    }
    expect(sectionTitles(mobileContainer())[0]).toBe('Type')
  })

  it('selects one mode at a time', async () => {
    renderPage()
    await waitForList()

    fireEvent.click(modeRow().getByRole('button', { name: 'MD' }))

    expect(modeRow().getByRole('button', { name: 'MD' })).toHaveAttribute('aria-pressed', 'true')
    expect(modeRow().getByRole('button', { name: 'Story' })).toHaveAttribute(
      'aria-pressed',
      'false',
    )
  })

  it('selects several types at once and narrows the grid to them', async () => {
    renderPage()
    await waitForList()

    fireEvent.click(typeButton('Assist Units'))
    fireEvent.click(typeButton('Sinners?'))

    expect(typeButton('Assist Units')).toHaveAttribute('aria-pressed', 'true')
    expect(typeButton('Sinners?')).toHaveAttribute('aria-pressed', 'true')
    await waitFor(() => expect(slotHidden('499901')).toBe(false), { timeout: LOAD_WAIT_MS })
    expect(slotHidden('999901')).toBe(false)
    await waitFor(() => expect(slotHidden('99900')).toBe(true), { timeout: LOAD_WAIT_MS })
  })

  it('shows the empty-result state for a type the mode does not engage', async () => {
    renderPage()
    await waitForList()

    fireEvent.click(modeRow().getByRole('button', { name: 'Lux' }))
    fireEvent.click(typeButton('Assist Units'))

    expect(
      await screen.findByText(
        'No battle entities match your current filters and search criteria',
        {},
        { timeout: LOAD_WAIT_MS },
      ),
    ).toBeInTheDocument()
  })

  it('lists the mode entities in the mode order, first cards first', async () => {
    renderPage()
    await waitForList()

    fireEvent.click(modeRow().getByRole('button', { name: 'MD' }))

    await waitFor(() => expect(renderedCardIds().length).toBeGreaterThan(1), {
      timeout: LOAD_WAIT_MS,
    })
    expect(renderedCardIds()).toEqual(['99901', '99900', '99902', '99903'])
  })

  it('finds a card by the name its mode shows', async () => {
    renderPage()
    await waitForList()
    fireEvent.click(modeRow().getByRole('button', { name: 'MD' }))
    await waitForList()

    search('Refracted Barber')

    await waitFor(() => expect(slotHidden('99902')).toBe(false), { timeout: LOAD_WAIT_MS })
    await waitFor(() => expect(slotHidden('99900')).toBe(true), { timeout: LOAD_WAIT_MS })
  })

  it.each([['???'], ['이발사'], ['굴절된 이발사']])(
    'finds a card by its alias, its name or the name of another mode: %s',
    async (query) => {
      await i18n.changeLanguage('KR')
      renderPage()
      await waitForList()

      search(query)

      await waitFor(() => expect(slotHidden('99902')).toBe(false), { timeout: LOAD_WAIT_MS })
      await waitFor(() => expect(slotHidden('99901')).toBe(true), { timeout: LOAD_WAIT_MS })
    },
  )

  it(
    'names an assist card by its list name and links it to the assistant detail route',
    async () => {
      await i18n.changeLanguage('KR')
      renderPage()
      await waitForList()

      const card = await screen.findByTestId('battle-card-499901', {}, { timeout: LOAD_WAIT_MS })
      await waitFor(
        () => expect(within(card).getByTestId('battle-card-name')).toHaveTextContent('뿌이'),
        { timeout: LOAD_WAIT_MS },
      )
      expect(card.getAttribute('href')).toMatch(/\/battle\/assistant\/499901$/)
    },
    TEST_BUDGET_MS,
  )

  it(
    'names an envy card by unit and copied identity, per mode',
    async () => {
      await i18n.changeLanguage('KR')
      renderPage()
      await waitForList()

      expect(
        await within(
          await screen.findByTestId('battle-card-99903', {}, { timeout: LOAD_WAIT_MS }),
        ).findByText('질투 죄종? - W사 3등급 정리 요원', {}, { timeout: LOAD_WAIT_MS }),
      ).toBeInTheDocument()

      fireEvent.click(
        modeRow().getByRole('button', { name: databaseText('battle.case.mirrorDungeon') }),
      )

      expect(
        await within(
          await screen.findByTestId('battle-card-99903', {}, { timeout: LOAD_WAIT_MS }),
        ).findByText('굴절된 질투 죄종? - W사 3등급 정리 요원', {}, { timeout: LOAD_WAIT_MS }),
      ).toBeInTheDocument()
    },
    TEST_BUDGET_MS,
  )

  it.each([['intervallo:7.5'], ['canto:8']])(
    'lists a card of two chapters under the %s filter',
    async (chapter) => {
      renderPage()
      await waitForList()

      act(() => {
        battleFilterStore.store.setState((previous) => ({
          values: { ...previous.values, selectedChapters: new Set([chapter]) },
        }))
      })

      await waitFor(() => expect(slotHidden('99900')).toBe(false), { timeout: LOAD_WAIT_MS })
      expect(slotHidden('99901')).toBe(true)
    },
  )

  it('resets the type filter with the other filters and the search, keeping the mode', async () => {
    renderPage()
    await waitForList()

    fireEvent.click(modeRow().getByRole('button', { name: 'RR' }))
    fireEvent.click(typeButton('Enemies'))
    fireEvent.click(
      await desktop().findByRole('button', { name: 'Line 1' }, { timeout: LOAD_WAIT_MS }),
    )
    search('Zilu')
    await waitFor(() => expect(battleFilterStore.store.getState().searchQuery).toBe('Zilu'))

    fireEvent.click(desktop().getByRole('button', { name: /Reset All/ }))

    const state = battleFilterStore.store.getState()
    expect(state.searchQuery).toBe('')
    expect(Object.values(state.values).every((selection) => selection.size === 0)).toBe(true)
    expect(battleModeStore.getState().mode).toBe('refractionRailway')
    expect(modeRow().getByRole('button', { name: 'RR' })).toHaveAttribute('aria-pressed', 'true')
  })

  it('keeps the search across type-filter changes and a mode switch', async () => {
    renderPage()
    await waitForList()

    search('Zilu')
    fireEvent.click(typeButton('Assist Units'))
    fireEvent.click(typeButton('Assist Units'))
    fireEvent.click(modeRow().getByRole('button', { name: 'MD' }))
    await waitForList()

    expect(desktop().getByPlaceholderText('Search by name...')).toHaveValue('Zilu')
    await waitFor(() => expect(slotHidden('99900')).toBe(false), { timeout: LOAD_WAIT_MS })
    await waitFor(() => expect(slotHidden('99901')).toBe(true), { timeout: LOAD_WAIT_MS })
  })

  it.each([
    ['Story', ['Type', 'Chapter']],
    ['Lux', ['Type', 'Luxcavation']],
    ['MD', ['Type', 'Theme Pack', 'Hidden Node', 'Event']],
    ['RR', ['Type', 'Line']],
    ['Reflectrial', ['Type']],
  ])('shows the drill-down of %s alone', async (modeLabel, titles) => {
    renderPage()
    await waitForList()

    fireEvent.click(modeRow().getByRole('button', { name: modeLabel }))

    await waitFor(() => expect(sectionTitles(mobileContainer())).toEqual(titles))
  })

  it('labels the rerun of a line by the rerun template around its line name', async () => {
    renderPage()
    await waitForList()

    fireEvent.click(modeRow().getByRole('button', { name: 'RR' }))

    expect(
      await desktop().findByRole('button', { name: 'Line 1 BokGak' }, { timeout: LOAD_WAIT_MS }),
    ).toBeInTheDocument()
    expect(desktop().getByRole('button', { name: 'Line 1' })).toBeInTheDocument()
  })

  it('shows the filters on mobile without an expand button', async () => {
    renderPage()
    await waitForList()

    expect(
      within(mobileContainer()).queryByRole('button', { name: 'Expand filters' }),
    ).not.toBeInTheDocument()
  })
})

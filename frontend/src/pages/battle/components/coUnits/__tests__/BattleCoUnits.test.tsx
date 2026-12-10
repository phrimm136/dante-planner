import { describe, it, expect, beforeEach, vi } from 'vitest'
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { QueryClientProvider } from '@tanstack/react-query'
import {
  RouterProvider,
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
  useParams,
  useSearch,
} from '@tanstack/react-router'

import i18n from '@/lib/i18n'
import { createTestQueryClient } from '@/test-utils/queryClient'
import { EngagementRowSchema, type EngagementRow } from '../../../schemas/BattleDetailSchemas'
import { BattleNameListSchema } from '../../../schemas/BattleSpecSchemas'
import { EnemySpecListSchema } from '../../../schemas/EnemySchemas'
import { BattleCoUnits } from '../BattleCoUnits'

const LOAD_WAIT_MS = 10000

const ENEMY_NAMES = {
  '2000': '장미 표지판',
  '2001': '분노를 머금은 장미',
  '2002': '색욕을 머금은 장미',
  '3000': '가치우',
  '3001': '자로',
  '3002': '흑수 - 묘 : 쾌격',
  '3003': '흑수 - 묘 : 암격',
}

const ENEMY_SPECS = EnemySpecListSchema.parse(
  Object.fromEntries(
    Object.keys(ENEMY_NAMES).map((id) => [
      id,
      {
        cases: ['story'],
        chapters: [],
        themePacks: [],
        events: [],
        hidden: false,
        railwayLines: [],
        luxcavations: [],
        spriteId: id,
        sprite: { file: `${id}.webp` },
        sortKey: { story: [1] },
      },
    ]),
  ),
)

const ENEMY_NAME_LIST = BattleNameListSchema.parse(
  Object.fromEntries(Object.entries(ENEMY_NAMES).map(([id, name]) => [id, { name, aliases: [] }])),
)

vi.mock(import('../../../hooks/useEnemyListData'), async (importOriginal) => ({
  ...(await importOriginal()),
  useEnemyListSpec: () => ENEMY_SPECS,
  useEnemyListI18n: () => ENEMY_NAME_LIST,
}))

vi.mock(import('../../../hooks/useAssistantListData'), async (importOriginal) => ({
  ...(await importOriginal()),
  useAssistantListSpec: () => ({}),
  useAssistantListI18n: () => ({}),
}))

vi.mock(import('../../../hooks/useSinnerEventListData'), async (importOriginal) => ({
  ...(await importOriginal()),
  useSinnerEventListSpec: () => ({}),
  useSinnerEventListI18n: () => ({}),
}))

vi.mock(import('../../../hooks/useBattleCardNames'), async (importOriginal) => ({
  ...(await importOriginal()),
  useBattleEventTitle: () => () => undefined,
}))

vi.mock(import('@/pages/identity'), async (importOriginal) => ({
  ...(await importOriginal()),
  useIdentityListI18n: () => ({}),
}))

const enemyCoUnit = (id: number, relation?: string) => ({
  unit: id,
  card: { family: 'enemy', id },
  ...(relation === undefined ? {} : { relation }),
})

function rowWith(coUnits: unknown[]): EngagementRow {
  return EngagementRowSchema.parse({
    stage: 'abbattle-test.json#10827',
    case: 'story',
    label: [],
    level: 30,
    unit: 3000,
    wave: 1,
    spawn: '',
    hidden: false,
    stageScripts: [],
    mapName: 'Map',
    rowParts: [],
    facts: { generatedParts: [], phaseUnits: [], summons: [], buffGrants: [] },
    coUnits,
  })
}

const summonsRow = rowWith([enemyCoUnit(2001, 'summons'), enemyCoUnit(2002, 'summons')])
const summonedRow = rowWith([enemyCoUnit(2000, 'summonedBy'), enemyCoUnit(2002)])
const plainRow = rowWith([enemyCoUnit(3001), enemyCoUnit(3002), enemyCoUnit(3003)])
const selfRow = rowWith([{ unit: 3010, card: { family: 'enemy', id: 3000 } }, enemyCoUnit(3001)])

function mountChips(row: EngagementRow, id: string) {
  const rootRoute = createRootRoute()
  const detailRoute = createRoute({
    getParentRoute: () => rootRoute,
    path: '/battle/enemy/$id',
    component: function Detail() {
      const params = useParams({ strict: false })
      const search: { stage?: string } = useSearch({ strict: false })
      return (
        <>
          <output data-testid="location">{`${String(params.id)} ${String(search.stage)}`}</output>
          {params.id === id && <BattleCoUnits row={row} family="enemy" id={id} />}
        </>
      )
    },
  })
  const router = createRouter({
    routeTree: rootRoute.addChildren([detailRoute]),
    history: createMemoryHistory({ initialEntries: [`/battle/enemy/${id}`] }),
    defaultPendingMs: 0,
  })
  render(
    <QueryClientProvider client={createTestQueryClient()}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
}

async function chipLabels(): Promise<string[]> {
  const line = await screen.findByTestId('battle-co-units', undefined, { timeout: LOAD_WAIT_MS })
  return within(line)
    .getAllByRole('link')
    .map((link) => link.textContent ?? '')
}

beforeEach(async () => {
  await i18n.changeLanguage('KR')
})

describe('BattleCoUnits', () => {
  it('marks the units a card summons', async () => {
    mountChips(summonsRow, '2000')
    expect(await chipLabels()).toEqual(['분노를 머금은 장미 (소환)', '색욕을 머금은 장미 (소환)'])
    expect(screen.getByText('함께 등장하는 유닛')).toBeDefined()
  })

  it('marks the summoner on the card of a summoned unit', async () => {
    mountChips(summonedRow, '2001')
    expect(await chipLabels()).toContain('장미 표지판 (소환자)')
  })

  it('lists the co-units with no relation mark', async () => {
    mountChips(plainRow, '3000')
    expect(await chipLabels()).toEqual(['자로', '흑수 - 묘 : 쾌격', '흑수 - 묘 : 암격'])
  })

  it('uses the language of the page for the line and the marks', async () => {
    await i18n.changeLanguage('EN')
    mountChips(summonedRow, '2001')
    expect(await chipLabels()).toContain('장미 표지판 (summoner)')
    expect(screen.getByText('Also appearing')).toBeDefined()
  })

  it('leaves out the chip of the current card', async () => {
    mountChips(selfRow, '3000')
    const line = await screen.findByTestId('battle-co-units', undefined, { timeout: LOAD_WAIT_MS })
    const hrefs = within(line)
      .getAllByRole('link')
      .map((link) => link.getAttribute('href') ?? '')
    expect(hrefs.some((href) => href.startsWith('/battle/enemy/3001?'))).toBe(true)
    expect(hrefs.some((href) => href.startsWith('/battle/enemy/3000?'))).toBe(false)
  })

  it('opens the other card on the same stage', async () => {
    mountChips(plainRow, '3000')
    const line = await screen.findByTestId('battle-co-units', undefined, { timeout: LOAD_WAIT_MS })
    fireEvent.click(within(line).getByRole('link', { name: '자로' }))
    await waitFor(() => {
      expect(screen.getByTestId('location').textContent).toBe(`3001 ${plainRow.stage}`)
    })
  })

  it('renders nothing on a row without co-units', async () => {
    mountChips({ ...plainRow, coUnits: [] }, '3000')
    await screen.findByTestId('location', undefined, { timeout: LOAD_WAIT_MS })
    expect(screen.queryByTestId('battle-co-units')).toBeNull()
    expect(screen.queryByText('함께 등장하는 유닛')).toBeNull()
  })

  it('renders nothing when every co-unit is the current card', async () => {
    mountChips(
      { ...selfRow, coUnits: selfRow.coUnits.filter(({ card }) => card.id === 3000) },
      '3000',
    )
    await screen.findByTestId('location', undefined, { timeout: LOAD_WAIT_MS })
    expect(document.querySelectorAll('[data-slot="skeleton"]').length).toBe(0)
    expect(screen.queryByTestId('battle-co-units')).toBeNull()
  })
})

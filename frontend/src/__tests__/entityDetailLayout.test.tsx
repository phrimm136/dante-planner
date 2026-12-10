import { describe, it, expect, beforeEach, vi } from 'vitest'
import { screen, waitFor, within } from '@testing-library/react'

import enDatabase from '@static/i18n/EN/database.json'
import identity10310 from '@static/data/identity/10310.json'
import identityI18n10310 from '@static/i18n/EN/identity/10310.json'
import ego20102 from '@static/data/ego/20102.json'
import egoI18n20102 from '@static/i18n/EN/ego/20102.json'
import { useIsBreakpoint } from '@/components/hooks/use-is-breakpoint'
import i18n from '@/lib/i18n'
import { router } from '@/lib/router'
import { EGODataSchema } from '@/pages/ego'
import { IdentityDataSchema } from '@/pages/identity'
import { mountRoute } from '@/test-utils/mountRoute'
import enemy8063 from '@static/data/enemy/8063.json'
import enemyI18n8063 from '@static/i18n/EN/enemy/8063.json'
import assistant400001 from '@static/data/assistant/400001.json'
import assistantI18n400001 from '@static/i18n/EN/assistant/400001.json'
import sinnerEvent10101 from '@static/data/sinnerEvent/10101.json'
import sinnerEventI18n10101 from '@static/i18n/EN/sinnerEvent/10101.json'
import { AssistantDataSchema, EnemyDataSchema, SinnerEventDataSchema } from '@/pages/battle'
import { EGO_SKILL_TYPES, SKILL_DEF_TYPE_ATTACK } from '@/shared/gameData'

vi.mock('@/components/hooks/use-is-breakpoint', () => ({
  useIsBreakpoint: vi.fn(() => false),
}))

type SectionKey = keyof typeof enDatabase.section

type SelectorKind = 'tier' | 'engagement'

interface EntityLayoutRow {
  entity: string
  path: string
  url: string
  name: string
  hasEgo: boolean
  hasSanity: boolean
  selector: SelectorKind
  skillOrder: readonly string[]
}

interface BattlePhaseFacts {
  skills: Record<string, unknown>
  egoList?: readonly unknown[] | undefined
  sanity: { hasSanity: boolean }
}

function inDisplayOrder<Entry>(
  skills: Record<string, Entry>,
  rank: (entry: Entry) => readonly number[],
): string[] {
  const ranked = Object.entries(skills).map(([id, entry]) => ({
    id,
    key: [...rank(entry), Number(id)],
  }))
  ranked.sort((a, b) => {
    for (const [index, value] of a.key.entries()) {
      const difference = value - (b.key[index] ?? 0)
      if (difference !== 0) return difference
    }
    return 0
  })
  return ranked.map(({ id }) => id)
}

function firstPhase(
  units: Record<string, { phases: readonly BattlePhaseFacts[] } | undefined>,
  unitId: string,
): BattlePhaseFacts {
  const phase = units[unitId]?.phases[0]
  if (phase === undefined) throw new Error(`unit ${unitId} has no phase`)
  return phase
}

function battleRow(
  fields: Pick<EntityLayoutRow, 'entity' | 'path' | 'url' | 'name'>,
  phase: BattlePhaseFacts,
): EntityLayoutRow {
  return {
    ...fields,
    hasEgo: (phase.egoList ?? []).length > 0,
    hasSanity: phase.sanity.hasSanity,
    selector: 'engagement',
    skillOrder: inDisplayOrder(phase.skills, () => []),
  }
}

const EGO_SKILL_TYPE_ORDER: readonly string[] = [EGO_SKILL_TYPES.AWAKEN, EGO_SKILL_TYPES.EROSION]

const ENTITY_ROWS: readonly EntityLayoutRow[] = [
  {
    entity: 'identity 10310',
    path: '/identity/$id',
    url: '/identity/10310',
    name: identityI18n10310.name,
    hasEgo: false,
    hasSanity: true,
    selector: 'tier',
    skillOrder: inDisplayOrder(IdentityDataSchema.parse(identity10310).skills, (entry) => [
      entry.levels[0].defType === SKILL_DEF_TYPE_ATTACK ? 0 : 1,
      entry.skillTier,
    ]),
  },
  {
    entity: 'E.G.O 20102',
    path: '/ego/$id',
    url: '/ego/20102',
    name: egoI18n20102.name,
    hasEgo: false,
    hasSanity: false,
    selector: 'tier',
    skillOrder: inDisplayOrder(EGODataSchema.parse(ego20102).skills, (entry) => [
      EGO_SKILL_TYPE_ORDER.includes(entry.skillType)
        ? EGO_SKILL_TYPE_ORDER.indexOf(entry.skillType)
        : EGO_SKILL_TYPE_ORDER.length,
    ]),
  },
  battleRow(
    {
      entity: 'enemy group 8063',
      path: '/battle/enemy/$id',
      url: '/battle/enemy/8063',
      name: enemyI18n8063.units['8063'].name,
    },
    firstPhase(EnemyDataSchema.parse(enemy8063).units, '8063'),
  ),
  battleRow(
    {
      entity: 'assistant 400001',
      path: '/battle/assistant/$id',
      url: '/battle/assistant/400001',
      name: assistantI18n400001.units['400001'].name,
    },
    firstPhase(AssistantDataSchema.parse(assistant400001).units, '400001'),
  ),
  battleRow(
    {
      entity: 'event sinner 10101',
      path: '/battle/sinnerEvent/$id',
      url: '/battle/sinnerEvent/10101',
      name: sinnerEventI18n10101.units['10101'].name,
    },
    firstPhase(SinnerEventDataSchema.parse(sinnerEvent10101).units, '10101'),
  ),
]

const TAB_LABELS = [
  enDatabase.skill.skill1,
  enDatabase.skill.skill2,
  enDatabase.skill.skill3,
  enDatabase.skill.defense,
  enDatabase.skill.awakening,
  enDatabase.skill.corrosion,
  enDatabase.tabs.skills,
]

const LOAD_WAIT_MS = 5000
const TEST_BUDGET_MS = 20000

function expectedSectionTitles(row: EntityLayoutRow): string[] {
  const keys: SectionKey[] = [
    'skills',
    'passives',
    ...(row.hasEgo ? (['ego'] as const) : []),
    ...(row.hasSanity ? (['sanity'] as const) : []),
  ]
  return keys.map((key) => enDatabase.section[key])
}

async function routeComponent(path: string) {
  const Page = router.routesByPath[path as keyof typeof router.routesByPath].options.component
  if (!Page) throw new Error(`route ${path} has no component`)
  await Page.preload?.()
  return () => <Page />
}

function slot(name: string): HTMLElement | null {
  return document.querySelector<HTMLElement>(`[data-slot="${name}"]`)
}

function requireSlot(name: string): HTMLElement {
  const element = slot(name)
  if (element === null) throw new Error(`no ${name} slot rendered`)
  return element
}

function sectionTitles(): string[] {
  return within(requireSlot('detail-sections'))
    .queryAllByRole('region')
    .map((section) => within(section).getByRole('heading', { level: 2 }).textContent ?? '')
}

function renderedSkillIds(): string[] {
  return [...document.querySelectorAll('[data-skill-id]')].map(
    (card) => card.getAttribute('data-skill-id') ?? '',
  )
}

function precedes(first: HTMLElement, second: HTMLElement): boolean {
  return (first.compareDocumentPosition(second) & Node.DOCUMENT_POSITION_FOLLOWING) !== 0
}

async function mountSettled(row: EntityLayoutRow) {
  mountRoute(row.path, row.url, await routeComponent(row.path))
  const titles = expectedSectionTitles(row)
  await waitFor(() => expect(sectionTitles()).toEqual(titles), { timeout: LOAD_WAIT_MS })
  await waitFor(() => expect(document.querySelectorAll('[data-slot="skeleton"]').length).toBe(0), {
    timeout: LOAD_WAIT_MS,
  })
}

function expectHeaderBlock(row: EntityLayoutRow) {
  const header = requireSlot('detail-header')
  expect(within(header).getByRole('heading', { level: 1 }).textContent).toBe(row.name)
  expect(within(header).getByRole('img', { name: row.name })).toBeDefined()
}

function selectedOptions(selectorRow: HTMLElement, kind: SelectorKind): HTMLElement[] {
  if (kind === 'tier') return within(selectorRow).queryAllByRole('button', { name: /tier 1/i })
  const caseLabels: readonly string[] = Object.values(enDatabase.battle.case)
  return within(selectorRow)
    .queryAllByRole('group')
    .filter((group) => caseLabels.includes(group.getAttribute('aria-label') ?? ''))
    .flatMap((group) => within(group).queryAllByRole('button', { pressed: true }))
}

function tabControls() {
  const buttonNames = screen.queryAllByRole('button').map((button) => button.textContent?.trim())
  return {
    tablists: screen.queryAllByRole('tablist').length,
    tabs: screen.queryAllByRole('tab').length,
    tabButtons: TAB_LABELS.filter((label) => buttonNames.includes(label)),
  }
}

beforeEach(async () => {
  vi.mocked(useIsBreakpoint).mockReturnValue(false)
  await i18n.changeLanguage('EN')
})

describe.each(ENTITY_ROWS)('$entity detail layout', (row) => {
  describe('desktop (lg and up)', () => {
    it(
      'holds the name block and artwork beside the metadata panels in the header row',
      async () => {
        await mountSettled(row)

        const headerRow = requireSlot('detail-header-row')
        expect([...headerRow.children]).toEqual([
          requireSlot('detail-header'),
          requireSlot('detail-metadata'),
        ])
        expectHeaderBlock(row)
        expect(
          within(requireSlot('detail-metadata')).queryAllByRole('heading', { level: 1 }),
        ).toHaveLength(0)
      },
      TEST_BUDGET_MS,
    )

    it(
      'places the full-width selector row below the header row and above the sections',
      async () => {
        await mountSettled(row)

        const selectorRow = requireSlot('detail-selector')
        expect(requireSlot('detail-header-row').nextElementSibling).toBe(selectorRow)
        expect(selectorRow.nextElementSibling).toBe(requireSlot('detail-sections'))
        expect(selectedOptions(selectorRow, row.selector)).toHaveLength(1)
      },
      TEST_BUDGET_MS,
    )

    it(
      'stacks the sections under localized titles in the order Skills, Passives, E.G.O, Sanity',
      async () => {
        await mountSettled(row)

        expect(sectionTitles()).toEqual(expectedSectionTitles(row))
        expect(sectionTitles().includes(enDatabase.section.ego)).toBe(row.hasEgo)
        expect(sectionTitles().includes(enDatabase.section.sanity)).toBe(row.hasSanity)
      },
      TEST_BUDGET_MS,
    )

    it(
      'renders no skill-slot, awaken/erosion or section tab control',
      async () => {
        await mountSettled(row)

        expect(tabControls()).toEqual({ tablists: 0, tabs: 0, tabButtons: [] })
      },
      TEST_BUDGET_MS,
    )

    it(
      'renders every skill of the record at once, in display order',
      async () => {
        await mountSettled(row)

        expect(renderedSkillIds()).toEqual(row.skillOrder)
      },
      TEST_BUDGET_MS,
    )
  })

  describe('mobile (below lg)', () => {
    beforeEach(() => {
      vi.mocked(useIsBreakpoint).mockReturnValue(true)
    })

    it(
      'stacks header, metadata, selector and sections in that order',
      async () => {
        await mountSettled(row)

        expect(slot('detail-header-row')).toBeNull()
        const stack = [
          'detail-header',
          'detail-metadata',
          'detail-selector',
          'detail-sections',
        ].map(requireSlot)
        for (const [index, element] of stack.slice(1).entries()) {
          const previous = stack[index]
          if (previous === undefined) throw new Error('stack out of range')
          expect(precedes(previous, element)).toBe(true)
        }
        expectHeaderBlock(row)
      },
      TEST_BUDGET_MS,
    )

    it(
      'shows the same sections under the same titles',
      async () => {
        await mountSettled(row)

        expect(sectionTitles()).toEqual(expectedSectionTitles(row))
      },
      TEST_BUDGET_MS,
    )

    it(
      'renders no skills/passives/sanity tab control',
      async () => {
        await mountSettled(row)

        expect(tabControls()).toEqual({ tablists: 0, tabs: 0, tabButtons: [] })
      },
      TEST_BUDGET_MS,
    )

    it(
      'renders every skill of the record at once, in display order',
      async () => {
        await mountSettled(row)

        expect(renderedSkillIds()).toEqual(row.skillOrder)
      },
      TEST_BUDGET_MS,
    )
  })
})

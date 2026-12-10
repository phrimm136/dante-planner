import { describe, it, expect, beforeEach, vi } from 'vitest'
import { fireEvent, waitFor, within } from '@testing-library/react'
import type { ReactNode } from 'react'

import i18n from '@/lib/i18n'
import { getEGORankIconPath, getSinnerIconPath } from '@/shared/assets'
import { useEntityListI18n } from '@/shared/entityCatalog'
import { SinnerScopedIdSchema, getSinnerFromId } from '@/shared/gameData'
import { mountRoute } from '@/test-utils/mountRoute'
import AssistantDetailPage from '../AssistantDetailPage'
import EnemyDetailPage from '../EnemyDetailPage'
import SinnerEventDetailPage from '../SinnerEventDetailPage'
import { BATTLE_DETAIL_ROUTES, type BattleFamily } from '../lib/battleVocabulary'
import { BattleEgoDataSchema, BattleEgoI18nSchema } from '../schemas/BattleDetailSchemas'
import { battleModeStore } from '../stores/battleModeStore'

const LOAD_WAIT_MS = 10000
const TEST_BUDGET_MS = 30000

type Raw = Record<string, unknown>

function skillLevel(fields: Raw = {}) {
  return {
    level: 1,
    defType: 'ATTACK',
    attributeType: 'CRIMSON',
    atkType: 'SLASH',
    defaultValue: 4,
    targetNum: 1,
    skillLevelCorrection: 0,
    coins: [],
    coinString: '',
    ...fields,
  }
}

function skill(fields: Raw = {}) {
  return {
    skillTier: 1,
    skillType: 'NORMAL',
    importanceLevel: 0,
    mpUsage: 0,
    isArea: false,
    levels: [skillLevel()],
    ...fields,
  }
}

function phase(id: number, fields: Raw = {}) {
  return {
    id,
    spriteId: String(id),
    hp: { defaultStat: 100, incrementByLevel: 1 },
    battleKeywordList: [],
    skills: { [`${String(id)}01`]: skill() },
    passives: {},
    sanity: { hasSanity: false },
    ...fields,
  }
}

function row(unit: number) {
  return {
    stage: `storybattle-test.json#${String(unit)}`,
    case: 'story',
    label: [],
    level: 30,
    unit,
    wave: 1,
    spawn: '',
    hidden: false,
    stageScripts: [],
    mapName: 'TestMap',
    rowParts: [],
    facts: { generatedParts: [], phaseUnits: [], summons: [], buffGrants: [] },
    coUnits: [],
  }
}

function group(unit: number, kit: Raw) {
  return { units: { [String(unit)]: kit }, engagements: [row(unit)] }
}

function texts(unit: number, phaseTexts: Raw) {
  return { units: { [String(unit)]: { name: `Unit ${String(unit)}`, phases: phaseTexts } } }
}

const ABNORMALITY_PART = {
  id: 9990601,
  partType: 'LEG',
  passives: {},
  skillIds: [9990601],
  passiveIds: [],
  ownerType: 'ABNORMALITY',
}

const GROUPS: Record<string, Record<string, Raw>> = {
  enemy: {
    '99900': group(99900, {
      phases: [
        phase(99900, { skills: { '9990001': skill(), '9990002': skill(), '9990003': skill() } }),
      ],
    }),
    '99901': group(99901, { phases: [phase(99901, { identitySource: 10611 })] }),
    '99902': group(99902, { phases: [phase(99902, { egoList: [{ egoID: 20601, egoLevel: 1 }] })] }),
    '99903': group(99903, {
      phases: [phase(99903, { sanity: { hasSanity: true, panicType: 7008 } })],
    }),
    '99904': group(99904, {
      phases: [
        phase(99904, {
          ownerType: 'ABNORMALITY',
          skills: { '9990401': skill({ importanceLevel: 1 }) },
        }),
      ],
    }),
    '99905': group(99905, {
      phases: [
        phase(99905, { ownerType: 'ENEMY', skills: { '9990501': skill({ importanceLevel: 1 }) } }),
      ],
    }),
    '99906': group(99906, {
      phases: [
        phase(99906, {
          ownerType: 'ABNORMALITY',
          skills: { '9990601': skill({ importanceLevel: 1, linkedPartTypes: ['LEG'] }) },
          parts: [ABNORMALITY_PART],
        }),
      ],
    }),
  },
  assistant: {
    '499901': group(499901, {
      level: 30,
      phases: [
        phase(499901, {
          passives: {
            '49990101': { importanceLevel: 0 },
            '49990102': { importanceLevel: 0 },
            '49990103': { importanceLevel: 0 },
            '9999994': { importanceLevel: 0 },
          },
          associationList: ['ASSOC_TEST'],
        }),
      ],
    }),
    '499902': group(499902, {
      level: 30,
      phases: [phase(499902, { skills: { '49990201': skill({ importanceLevel: 1 }) } })],
    }),
  },
  sinnerEvent: {
    '999901': group(999901, {
      eventCode: 'TEST',
      level: 30,
      uptie: 3,
      phases: [
        phase(999901, {
          identitySource: 10101,
          passives: {
            battlePassiveList: [['99990101'], ['99990101'], ['99990101']],
            supportPassiveList: [['99990102'], ['99990102'], ['99990102']],
            conditions: {},
          },
        }),
      ],
    }),
  },
}

const PASSIVE_TEXT = { name: 'Passive', desc: 'Does a thing.' }

const TEXTS: Record<string, Record<string, Raw>> = {
  enemy: {
    '99903': texts(99903, {
      '99903': {
        sanity: {
          panicName: 'Atrophied',
          lowMoraleText: 'Turn Start: Gain 2 [Reduction]',
          panicText: 'Turn Start: Gain 4 [Reduction]',
        },
      },
    }),
    '99906': texts(99906, { '99906': { parts: { '9990601': { name: 'Roots' } } } }),
  },
  assistant: {
    '499901': texts(499901, {
      '499901': {
        passives: {
          '49990101': PASSIVE_TEXT,
          '49990102': PASSIVE_TEXT,
          '49990103': PASSIVE_TEXT,
          '9999994': { ...PASSIVE_TEXT, hidden: true },
        },
      },
    }),
  },
  sinnerEvent: {
    '999901': texts(999901, {
      '999901': { passives: { '99990101': PASSIVE_TEXT, '99990102': PASSIVE_TEXT } },
    }),
  },
}

const EGO_SPEC = BattleEgoDataSchema.parse({
  egoType: 'ZAYIN',
  skills: { '2060111': skill() },
  passives: { passiveList: [['2060111']] },
})

const EGO_TEXTS = BattleEgoI18nSchema.parse({
  name: 'Test E.G.O',
  skills: { '2060111': { name: 'Test E.G.O Skill', descs: [] } },
  passives: { '2060111': { name: 'Test E.G.O Passive', desc: '' } },
})

const KEYWORD_TEXTS = { Reduction: { name: 'Attack Power Down', desc: 'Deals less damage.' } }

const keywordSpec = {
  iconId: null,
  buffType: 'Negative',
  identities: [],
  egos: [],
  egoGifts: [],
  enemies: [],
  assistants: [],
  sinnerEvents: [],
}

const loaded = (data: unknown) => Promise.resolve({ default: data })

vi.mock(import('@/shared/entityCatalog'), async (importOriginal) => {
  const actual = await importOriginal()
  const withKeywords = <T extends { kind: string }>(config: T): T =>
    config.kind === 'keyword'
      ? {
          ...config,
          specImport: () => loaded({ Reduction: keywordSpec }),
          i18nImport: () => loaded(KEYWORD_TEXTS),
        }
      : config
  return {
    ...actual,
    useEntityListSpec: (config) => actual.useEntityListSpec(withKeywords(config)),
    useEntityListI18n: (config) => actual.useEntityListI18n(withKeywords(config)),
  }
})

vi.mock(import('../hooks/useBattleDetailData'), async (importOriginal) => {
  const actual = await importOriginal()
  const synthetic = <T extends { kind: string }>(config: T): T => ({
    ...config,
    specImport: (id: string) => loaded(GROUPS[config.kind]?.[id]),
    i18nImport: (id: string) => loaded(TEXTS[config.kind]?.[id] ?? { units: {} }),
  })
  return {
    ...actual,
    ENEMY_DETAIL: synthetic(actual.ENEMY_DETAIL),
    ASSISTANT_DETAIL: synthetic(actual.ASSISTANT_DETAIL),
    SINNER_EVENT_DETAIL: synthetic(actual.SINNER_EVENT_DETAIL),
  }
})

vi.mock(import('../hooks/useBattleStageData'), async (importOriginal) => ({
  ...(await importOriginal()),
  useBattleStageListSpec: () => ({}),
  useBattleStageListI18n: () => ({}),
}))

vi.mock(import('../hooks/useBattleFacetNames'), async (importOriginal) => ({
  ...(await importOriginal()),
  useBattleFacetNames: () => ({ chapters: {}, railwayLines: {}, luxcavations: {}, events: {} }),
}))

vi.mock(import('../hooks/useBattleEgoDetailData'), () => ({
  useBattleEgoDetailSpec: () => EGO_SPEC,
  useBattleEgoDetailI18n: () => EGO_TEXTS,
}))

vi.mock(import('../hooks/useEnemyListData'), async (importOriginal) => ({
  ...(await importOriginal()),
  useEnemyListSpec: () => ({}),
  useEnemyListI18n: () => ({}),
}))

vi.mock(import('../hooks/useAssistantListData'), async (importOriginal) => ({
  ...(await importOriginal()),
  useAssistantListSpec: () => ({}),
  useAssistantListI18n: () => ({}),
}))

vi.mock(import('../hooks/useSinnerEventListData'), async (importOriginal) => ({
  ...(await importOriginal()),
  useSinnerEventListSpec: () => ({}),
  useSinnerEventListI18n: () => ({}),
}))

vi.mock(import('@/pages/identity'), async (importOriginal) => {
  const actual = await importOriginal()
  const config = { ...actual.IDENTITY_LIST, i18nImport: () => loaded({}) }
  return { ...actual, useIdentityListI18n: () => useEntityListI18n(config) }
})

vi.mock(import('@/shared/themePack'), async (importOriginal) => ({
  ...(await importOriginal()),
  useThemePackListI18n: () => ({}),
}))

vi.mock(import('@/shared/sanity'), async (importOriginal) => ({
  ...(await importOriginal()),
  usePanicInfo: () => ({
    data: {
      '7008': {
        name: 'Shared Panic',
        lowMoraleDesc: '<sprite name="shared">',
        panicDesc: '<link="shared">Shared panic text</link>',
        iconId: 7008,
      },
    },
  }),
}))

vi.mock(import('@/shared/filter'), async (importOriginal) => ({
  ...(await importOriginal()),
  useUnitKeywordsAll: () => ({ ASSOC_TEST: 'Test Association' }),
}))

const PAGES: Record<BattleFamily, () => ReactNode> = {
  enemy: EnemyDetailPage,
  assistant: AssistantDetailPage,
  sinnerEvent: SinnerEventDetailPage,
}

beforeEach(async () => {
  await i18n.changeLanguage('EN')
  battleModeStore.setState(battleModeStore.getInitialState())
})

function requireSlot(name: string): HTMLElement {
  const element = document.querySelector<HTMLElement>(`[data-slot="${name}"]`)
  if (element === null) throw new Error(`no ${name} slot rendered`)
  return element
}

async function mountBattle(family: BattleFamily, id: string) {
  const path = BATTLE_DETAIL_ROUTES[family]
  mountRoute(path, path.replace('$id', id), PAGES[family])
  await waitFor(() => expect(requireSlot('detail-sections')).toBeDefined(), {
    timeout: LOAD_WAIT_MS,
  })
  await waitFor(() => expect(document.querySelectorAll('[data-slot="skeleton"]').length).toBe(0), {
    timeout: LOAD_WAIT_MS,
  })
}

function section(name: string): HTMLElement {
  const found = within(requireSlot('detail-sections'))
    .getAllByRole('region')
    .find((region) => within(region).queryByRole('heading', { level: 2, name }))
  if (found === undefined) throw new Error(`no ${name} section`)
  return found
}

function paneOf(region: HTMLElement): HTMLElement {
  const pane = region.querySelector<HTMLElement>(':scope > h2 + div')
  if (pane === null) throw new Error('no pane under the section title')
  return pane
}

function expectOnlyBetweenBoxes(pane: HTMLElement, slot: string) {
  expect(pane.firstElementChild?.getAttribute('data-slot')).not.toBe(slot)
  expect(pane.lastElementChild?.getAttribute('data-slot')).not.toBe(slot)
  for (const separator of pane.querySelectorAll(`[data-slot="${slot}"]`)) {
    expect(separator.nextElementSibling?.getAttribute('data-slot')).not.toBe(slot)
  }
}

function sinnerIconOf(identityId: string): string {
  return getSinnerIconPath(getSinnerFromId(SinnerScopedIdSchema.parse(identityId)))
}

function headerImageSources(): (string | null)[] {
  return [...requireSlot('detail-header').querySelectorAll('img')].map((img) =>
    img.getAttribute('src'),
  )
}

describe('battle detail visuals', () => {
  it(
    'separates every pair of skill boxes with a 5-unit line and 15 units on each side, and puts no rule under any section title',
    async () => {
      await mountBattle('enemy', '99900')

      const pane = paneOf(section('Skills'))
      const cards = pane.querySelectorAll('[data-skill-id]')
      const separators = [...pane.querySelectorAll<HTMLElement>('[data-slot="skill-separator"]')]
      expect(cards).toHaveLength(3)
      expect(separators).toHaveLength(cards.length - 1)
      for (const separator of separators) {
        expect(separator.style.height).toBe('0.1094rem')
        expect(separator.style.marginBlock).toBe('0.3281rem')
      }
      expectOnlyBetweenBoxes(pane, 'skill-separator')
      expect(pane.style.paddingBottom).toBe('')

      const sections = requireSlot('detail-sections')
      expect(sections.querySelector('.divide-y')).toBeNull()
      for (const title of sections.querySelectorAll('h2')) {
        expect(title.nextElementSibling?.getAttribute('data-slot')).not.toBe('separator')
      }
    },
    TEST_BUDGET_MS,
  )

  it(
    'frames the passive pane of an assistant at 15 units above and below with no inline padding, and draws a 5-unit line in the middle of each 80-unit gap',
    async () => {
      await mountBattle('assistant', '499901')

      const pane = paneOf(section('Passives'))
      expect(pane.style.padding).toBe('0.3281rem 0px')
      const separators = [...pane.querySelectorAll<HTMLElement>('[data-slot="passive-separator"]')]
      expect(pane.querySelectorAll('[data-passive-id]')).toHaveLength(3)
      expect(separators).toHaveLength(2)
      for (const separator of separators) {
        expect(separator.style.height).toBe('0.1094rem')
        expect(separator.style.marginBlock).toBe('0.8203rem')
      }
      expectOnlyBetweenBoxes(pane, 'passive-separator')
    },
    TEST_BUDGET_MS,
  )

  it(
    'places the battle and support passive headers of an event sinner at their client offsets with no line beside either',
    async () => {
      await mountBattle('sinnerEvent', '999901')

      const headers = [
        ...section('Passives').querySelectorAll<HTMLElement>('[data-slot="passive-header"]'),
      ]
      expect(headers).toHaveLength(2)
      const [battle, support] = headers as [HTMLElement, HTMLElement]
      expect(battle.style.marginLeft).toBe('0.3281rem')
      expect(battle.style.width).toBe('8.2906rem')
      expect(battle.style.height).toBe('1.7281rem')
      expect(battle.style.fontSize).toBe('0.9844rem')
      expect(battle.style.marginBottom).toBe('0.875rem')
      expect(support.style.marginTop).toBe('1.75rem')
      for (const header of headers) {
        expect(header.previousElementSibling?.getAttribute('data-slot')).not.toBe(
          'passive-separator',
        )
        expect(header.nextElementSibling?.getAttribute('data-slot')).not.toBe('passive-separator')
      }
    },
    TEST_BUDGET_MS,
  )

  it(
    'shows no sinner mark on an enemy that copies an identity',
    async () => {
      await mountBattle('enemy', '99901')

      expect(headerImageSources()).not.toContain(sinnerIconOf('10611'))
    },
    TEST_BUDGET_MS,
  )

  it(
    'shows the sinner mark on an event sinner',
    async () => {
      await mountBattle('sinnerEvent', '999901')

      expect(headerImageSources()).toContain(sinnerIconOf('10101'))
    },
    TEST_BUDGET_MS,
  )

  it(
    'titles the E.G.O card of an enemy with the plate of its E.G.O rank',
    async () => {
      await mountBattle('enemy', '99902')

      const ego = section('E.G.O')
      const block = await waitFor(() => {
        const found = ego.querySelector<HTMLElement>('[data-ego-id="20601"]')
        if (found === null) throw new Error('no 20601 block')
        return found
      })
      const plate = within(block).getByRole('img', { name: 'ZAYIN rank' })
      expect(plate.getAttribute('src')).toBe(getEGORankIconPath('ZAYIN'))
      expect(within(block).queryByRole('heading', { level: 3 })).toBeNull()
    },
    TEST_BUDGET_MS,
  )

  it(
    'reads the panic of an enemy from its own text with the keyword chip',
    async () => {
      await mountBattle('enemy', '99903')

      const sanity = section('Sanity')
      expect(await within(sanity).findByText('Atrophied')).toBeDefined()
      const chips = await within(sanity).findAllByRole('button', { name: 'Attack Power Down' })
      expect(
        chips.some((chip) => chip.closest('div')?.textContent?.includes('Turn Start: Gain 4')),
      ).toBe(true)
      expect(sanity.textContent).not.toContain('[Reduction]')
      expect(sanity.textContent).not.toContain('Shared panic text')
      const html = document.body.innerHTML
      expect(html).not.toMatch(/&lt;sprite|<sprite|&lt;link|<link/)
    },
    TEST_BUDGET_MS,
  )

  it(
    'hides a passive its texts mark hidden and lists the association of an assistant',
    async () => {
      await mountBattle('assistant', '499901')

      const passiveIds = [...section('Passives').querySelectorAll('[data-passive-id]')].map(
        (card) => card.getAttribute('data-passive-id'),
      )
      expect(passiveIds).toEqual(['49990101', '49990102', '49990103'])
      expect(
        await within(requireSlot('detail-metadata')).findByText(
          'Test Association',
          {},
          { timeout: LOAD_WAIT_MS },
        ),
      ).toBeDefined()
    },
    TEST_BUDGET_MS,
  )
})

function triangleRight(skillId: string): string {
  const card = requireSlot('detail-sections').querySelector<HTMLElement>(
    `[data-skill-id="${skillId}"]`,
  )
  if (card === null) throw new Error(`no skill card ${skillId}`)
  const decoration = card.parentElement?.querySelector<HTMLElement>(
    ':scope > [data-slot="importance-decoration"]',
  )
  if (decoration == null) throw new Error(`skill ${skillId} is not decorated`)
  return decoration.style.getPropertyValue('--importance-icon-right')
}

function selectPart(label: string) {
  const group = within(requireSlot('detail-selector')).getByRole('group', { name: 'Part' })
  fireEvent.click(within(group).getByRole('button', { name: label }))
}

describe('skill triangle position by unit owner', () => {
  it(
    'places the triangle of an abnormality skill at the base position, 286 units in',
    async () => {
      await mountBattle('enemy', '99904')

      expect(triangleRight('9990401')).toBe('6.2562rem')
    },
    TEST_BUDGET_MS,
  )

  it(
    'places the triangle of an enemy skill at the unlock position, 86 units in',
    async () => {
      await mountBattle('enemy', '99905')

      expect(triangleRight('9990501')).toBe('1.8813rem')
    },
    TEST_BUDGET_MS,
  )

  it(
    'moves the triangle of an abnormality from the base position under All to the unlock position once a part is selected',
    async () => {
      await mountBattle('enemy', '99906')

      expect(triangleRight('9990601')).toBe('6.2562rem')

      selectPart('Roots')

      await waitFor(() => expect(triangleRight('9990601')).toBe('1.8813rem'))
    },
    TEST_BUDGET_MS,
  )

  it(
    'places the triangle of an assistant skill at the unlock position',
    async () => {
      await mountBattle('assistant', '499902')

      expect(triangleRight('49990201')).toBe('1.8813rem')
    },
    TEST_BUDGET_MS,
  )
})

function partIconsOf(skillId: string): (string | undefined)[] {
  const card = requireSlot('detail-sections').querySelector<HTMLElement>(
    `[data-skill-id="${skillId}"]`,
  )
  if (card === null) throw new Error(`no skill card ${skillId}`)
  return [
    ...(card.parentElement?.querySelectorAll<HTMLElement>(
      ':scope > [data-slot="skill-part-icon"]',
    ) ?? []),
  ].map((icon) => icon.dataset.partType)
}

describe('skill part icons by view', () => {
  it(
    'draws the LEG icon of an abnormality skill under All and drops it once its part is selected',
    async () => {
      await mountBattle('enemy', '99906')

      expect(partIconsOf('9990601')).toEqual(['LEG'])

      selectPart('Roots')

      await waitFor(() => expect(partIconsOf('9990601')).toEqual([]))
    },
    TEST_BUDGET_MS,
  )
})

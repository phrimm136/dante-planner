import { describe, it, expect } from 'vitest'

import type { FilterState } from '@/components/hooks/filterStore'
import { AssistantSpecListSchema } from '../../schemas/AssistantSchemas'
import { BattleNameListSchema, type BattleNameList } from '../../schemas/BattleSpecSchemas'
import { SinnerEventSpecListSchema } from '../../schemas/SinnerEventSchemas'
import { EnemySpecListSchema } from '../../schemas/EnemySchemas'
import { toAssistantEntity } from '../assistant/assistantEntity'
import { matchesBattle, type BattleFacetState } from '../battleFilter'
import { battleEventTitle, buildBattleSearchTerms, type BattleCardItem } from '../battleListing'
import type { BattleCase, BattleFamily, HiddenBattle } from '../battleVocabulary'
import { toEnemyEntity } from '../enemy/enemyEntity'
import { toSinnerEventEntity } from '../sinnerEvent/sinnerEventEntity'

function rawSpec(fields: Record<string, unknown>) {
  return {
    cases: ['story'],
    chapters: [],
    themePacks: [],
    events: [],
    hidden: false,
    railwayLines: [],
    luxcavations: [],
    spriteId: 'sprite',
    sprite: { file: 'sprite.webp' },
    sortKey: { story: [1] },
    ...fields,
  }
}

const ENEMIES = EnemySpecListSchema.parse({
  '1000': rawSpec({ chapters: ['canto:8'], themePacks: ['1023'] }),
  '1001': rawSpec({ chapters: ['intervallo:7.5', 'canto:8'], themePacks: ['1023'] }),
  '1002': rawSpec({ chapters: ['canto:3'], themePacks: ['1023'] }),
  '1003': rawSpec({ chapters: ['canto:8'], themePacks: ['1124'] }),
  '1004': rawSpec({ hidden: true }),
  '1005': rawSpec({ railwayLines: [1001] }),
  '1006': rawSpec({}),
})
const ASSISTANTS = AssistantSpecListSchema.parse({ '400001': rawSpec({}) })

const NAMES = BattleNameListSchema.parse({
  '1000': { name: 'Zilu', aliases: [] },
  '1001': { name: 'Heishou', byCase: { story: 'Jia Mu' }, aliases: ['Jia Mu'] },
  '1002': { name: 'Barber', byCase: { refractionRailway: 'Refracted Barber' }, aliases: ['???'] },
})

const EMPTY: BattleFacetState = {
  selectedTypes: new Set<BattleFamily>(),
  selectedChapters: new Set<string>(),
  selectedThemePacks: new Set<string>(),
  selectedEvents: new Set<string>(),
  selectedHidden: new Set<HiddenBattle>(),
  selectedRailwayLines: new Set<number>(),
  selectedLuxcavations: new Set<string>(),
}

function enemy(id: string): BattleCardItem {
  const entry = Object.entries(ENEMIES).find(([key]) => key === id)
  if (entry === undefined) throw new Error(`no enemy ${id}`)
  return { family: 'enemy', entity: toEnemyEntity(id, entry[1]) }
}

function assistant(id: string): BattleCardItem {
  const entry = Object.entries(ASSISTANTS).find(([key]) => key === id)
  if (entry === undefined) throw new Error(`no assistant ${id}`)
  return { family: 'assistant', entity: toAssistantEntity(id, entry[1]) }
}

function matches(
  item: BattleCardItem,
  values: Partial<BattleFacetState>,
  searchQuery = '',
  mode: BattleCase = 'story',
  names: BattleNameList = NAMES,
): boolean {
  const state: FilterState<BattleFacetState> = { values: { ...EMPTY, ...values }, searchQuery }
  return matchesBattle(
    item,
    state,
    buildBattleSearchTerms(item.entity.id, names, mode, undefined, undefined),
  )
}

describe('matchesBattle', () => {
  it('shows every family when no type is selected and only the selected ones otherwise', () => {
    expect(matches(enemy('1000'), {})).toBe(true)
    expect(matches(assistant('400001'), {})).toBe(true)
    const assistantsOnly = { selectedTypes: new Set<BattleFamily>(['assistant']) }
    expect(matches(enemy('1000'), assistantsOnly)).toBe(false)
    expect(matches(assistant('400001'), assistantsOnly)).toBe(true)
  })

  it('matches any of the selected values within a facet', () => {
    const chapters = new Set(['canto:8', 'intervallo:7.5'])
    expect(matches(enemy('1000'), { selectedChapters: chapters })).toBe(true)
    expect(matches(enemy('1001'), { selectedChapters: chapters })).toBe(true)
    expect(matches(enemy('1002'), { selectedChapters: chapters })).toBe(false)
  })

  it('shows a card of two chapters under the filter of either', () => {
    expect(matches(enemy('1001'), { selectedChapters: new Set(['intervallo:7.5']) })).toBe(true)
    expect(matches(enemy('1001'), { selectedChapters: new Set(['canto:8']) })).toBe(true)
  })

  it('requires every facet with a selection', () => {
    const values = {
      selectedChapters: new Set(['canto:8']),
      selectedThemePacks: new Set(['1023']),
    }
    expect(matches(enemy('1000'), values)).toBe(true)
    expect(matches(enemy('1003'), values)).toBe(false)
  })

  it('matches the hidden battle option only on hidden enemies', () => {
    const values = { selectedHidden: new Set<HiddenBattle>(['hidden']) }
    expect(matches(enemy('1004'), values)).toBe(true)
    expect(matches(enemy('1000'), values)).toBe(false)
  })

  it('matches a railway line by its numeric id', () => {
    expect(matches(enemy('1005'), { selectedRailwayLines: new Set([1001]) })).toBe(true)
    expect(matches(enemy('1005'), { selectedRailwayLines: new Set([2]) })).toBe(false)
  })

  it('matches the search against the name the mode shows', () => {
    expect(matches(enemy('1000'), {}, 'zilu')).toBe(true)
    expect(matches(enemy('1006'), {}, 'zilu')).toBe(false)
    expect(matches(enemy('1001'), {}, 'jia mu', 'story')).toBe(true)
  })

  it('matches every unit name of the card in every mode', () => {
    expect(matches(enemy('1001'), {}, 'jia mu', 'refractionRailway')).toBe(true)
  })
})

describe('name search', () => {
  it('finds a card by its masked alias, by its name and by the name of its mode', () => {
    expect(matches(enemy('1002'), {}, '???')).toBe(true)
    expect(matches(enemy('1002'), {}, 'barber')).toBe(true)
    expect(matches(enemy('1002'), {}, 'barber', 'refractionRailway')).toBe(true)
    expect(matches(enemy('1002'), {}, 'refracted barber', 'refractionRailway')).toBe(true)
  })

  it('matches the composed envy name by its identity title', () => {
    const names = BattleNameListSchema.parse({ '1099': { name: '질투 죄종?', aliases: [] } })
    const terms = buildBattleSearchTerms('1099', names, 'story', 'W사 3등급\n정리 요원', undefined)
    expect(terms).toContain('질투 죄종? - w사 3등급 정리 요원')
  })
})

describe('sinner event search', () => {
  const specs = SinnerEventSpecListSchema.parse({
    '10101': rawSpec({ chapters: ['aprilFools:dream2'] }),
    '400025': rawSpec({ chapters: ['aprilFools:dream3'] }),
  })
  const names = BattleNameListSchema.parse({
    '10101': { name: '이상', aliases: [] },
    '400025': { name: '이상', aliases: [] },
  })
  const chapterNames = {
    'aprilFools:dream2': '한봄 밤의 꿈 2',
    'aprilFools:dream3': '한봄 밤의 꿈 3',
  }
  const t = (key: string) => key

  function found(id: string, searchQuery: string): boolean {
    const entry = Object.entries(specs).find(([key]) => key === id)
    if (entry === undefined) throw new Error(`no sinner event ${id}`)
    const item: BattleCardItem = {
      family: 'sinnerEvent',
      entity: toSinnerEventEntity(id, entry[1]),
    }
    const eventTitle = battleEventTitle('sinnerEvent', entry[1].chapters, chapterNames, t)
    return matchesBattle(
      item,
      { values: EMPTY, searchQuery },
      buildBattleSearchTerms(id, names, 'story', undefined, eventTitle),
    )
  }

  it('finds sinner event cards by their event name', () => {
    expect(found('10101', '한봄')).toBe(true)
    expect(found('400025', '한봄 밤의 꿈 3')).toBe(true)
    expect(found('10101', '한봄 밤의 꿈 3')).toBe(false)
  })
})

import { describe, it, expect } from 'vitest'

import enemySpec from '@static/data/enemySpecList.json'
import assistantSpec from '@static/data/assistantSpecList.json'
import sinnerEventSpec from '@static/data/sinnerEventSpecList.json'
import sinnerEventNamesKR from '@static/i18n/KR/sinnerEventNameList.json'
import facetNamesKR from '@static/i18n/KR/battleFacetNames.json'
import {
  BattleFacetNamesSchema,
  BattleNameListSchema,
  type BattleSortKeys,
} from '../../schemas/BattleSpecSchemas'
import {
  SinnerEventNameListSchema,
  SinnerEventSpecListSchema,
} from '../../schemas/SinnerEventSchemas'
import { AssistantSpecListSchema } from '../../schemas/AssistantSchemas'
import { EnemySpecListSchema } from '../../schemas/EnemySchemas'
import { toAssistantEntity } from '../assistant/assistantEntity'
import {
  battleCardName,
  battleDisplayName,
  battleEventTitle,
  battleListName,
  envyHeaderNames,
  envyIdentityTitle,
  modeItems,
} from '../battleListing'
import type { BattleFamily } from '../battleVocabulary'
import { toEnemyEntity } from '../enemy/enemyEntity'

const SHIPPED_ENTITIES = [
  ...Object.entries(EnemySpecListSchema.parse(enemySpec)).map(([id, entry]) => ({
    family: 'enemy' as const,
    entity: toEnemyEntity(id, entry),
  })),
  ...Object.entries(AssistantSpecListSchema.parse(assistantSpec)).map(([id, entry]) => ({
    family: 'assistant' as const,
    entity: toAssistantEntity(id, entry),
  })),
]

function item(family: BattleFamily, id: string, sortKey: BattleSortKeys) {
  return { family, entity: { id, sortKey } }
}

const keysOf = (items: readonly { family: string; entity: { id: string } }[]) =>
  items.map((each) => `${each.family}-${each.entity.id}`)

describe('per-mode card order', () => {
  it('orders a mode by its sort key, one element after another', () => {
    const items = [
      item('enemy', '1003', { story: [8, 1] }),
      item('enemy', '1001', { story: [4, 48] }),
      item('enemy', '1002', { story: [7.5, 16] }),
      item('enemy', '1000', { story: [4, 9] }),
    ]
    expect(keysOf(modeItems(items, 'story'))).toEqual([
      'enemy-1000',
      'enemy-1001',
      'enemy-1002',
      'enemy-1003',
    ])
  })

  it('puts a key before the longer keys it begins', () => {
    const items = [item('enemy', '1000', { story: [5, 1] }), item('enemy', '1001', { story: [5] })]
    expect(keysOf(modeItems(items, 'story'))).toEqual(['enemy-1001', 'enemy-1000'])
  })

  it('mixes the families of a mode into one order, and breaks a tie by family, then by id', () => {
    const items = [
      item('assistant', '400001', { story: [4] }),
      item('enemy', '1010', { story: [4] }),
      item('enemy', '1002', { story: [4] }),
      item('enemy', '1000', { story: [3] }),
      item('sinnerEvent', '10101', { story: [2] }),
    ]
    expect(keysOf(modeItems(items, 'story'))).toEqual([
      'sinnerEvent-10101',
      'enemy-1000',
      'enemy-1002',
      'enemy-1010',
      'assistant-400001',
    ])
  })

  it('leaves out the items with no key for the mode', () => {
    const items = [
      item('enemy', '1000', { story: [1] }),
      item('enemy', '1001', { mirrorDungeon: [1023, 1] }),
    ]
    expect(keysOf(modeItems(items, 'mirrorDungeon'))).toEqual(['enemy-1001'])
  })

  it('orders every shipped Mirror Dungeon card by theme pack id, then stage id', () => {
    const md = modeItems(SHIPPED_ENTITIES, 'mirrorDungeon')
    const keys = md.map((each) => each.entity.sortKey.mirrorDungeon ?? [])
    expect(keys.length).toBeGreaterThan(0)
    for (const [index, key] of keys.slice(1).entries()) {
      const previous = keys[index] ?? []
      const [pack = 0, stage = 0] = key
      const [previousPack = 0, previousStage = 0] = previous
      expect(pack > previousPack || (pack === previousPack && stage >= previousStage)).toBe(true)
    }
  })

  it('lists only the shipped entities the mode engages', () => {
    const lux = modeItems(SHIPPED_ENTITIES, 'luxcavation')
    expect(lux.every((each) => each.entity.cases.includes('luxcavation'))).toBe(true)
    expect(lux).toHaveLength(
      SHIPPED_ENTITIES.filter((each) => each.entity.cases.includes('luxcavation')).length,
    )
  })
})

describe('card name', () => {
  it('takes the mode name, else the group name, else the group id', () => {
    const entry = { name: 'Heishou', byCase: { story: 'Jia Mu' }, aliases: [] }
    expect(battleDisplayName(entry, 'story', '1152')).toBe('Jia Mu')
    expect(battleDisplayName(entry, 'refractionRailway', '1152')).toBe('Heishou')
    expect(battleDisplayName(undefined, 'story', '1152')).toBe('1152')
  })
})

describe('envy-sin card names', () => {
  const names = BattleNameListSchema.parse({
    '1099': {
      name: '질투 죄종?',
      byCase: { refractionRailway: '굴절된 질투 죄종?', mirrorDungeon: '굴절된 질투 죄종?' },
      aliases: [],
    },
    '8395': { name: '이발사', byCase: { refractionRailway: '굴절된 이발사' }, aliases: [] },
  })
  const titles = { '10302': 'W사 3등급\n정리 요원' }
  const title = envyIdentityTitle(10302, titles)

  it('reads the title of the copied identity', () => {
    expect(title).toBe('W사 3등급\n정리 요원')
  })

  it('lists a card by unit name and identity title on one line per mode', () => {
    expect(battleListName(names['1099'], 'story', '1099', title)).toBe(
      '질투 죄종? - W사 3등급 정리 요원',
    )
    expect(battleListName(names['1099'], 'refractionRailway', '1099', title)).toBe(
      '굴절된 질투 죄종? - W사 3등급 정리 요원',
    )
    expect(battleListName(names['1099'], 'mirrorDungeon', '1099', title)).toBe(
      '굴절된 질투 죄종? - W사 3등급 정리 요원',
    )
  })

  it('keeps a card without a copied identity on its name alone', () => {
    expect(envyIdentityTitle(undefined, titles)).toBeUndefined()
    expect(battleListName(names['8395'], 'refractionRailway', '8395', undefined)).toBe(
      '굴절된 이발사',
    )
  })

  it('heads the detail with the identity title and the unit name above it', () => {
    expect(envyHeaderNames('질투 죄종?', 'W사 3등급\n정리 요원')).toEqual({
      name: 'W사 3등급\n정리 요원',
      abnormalityLine: '질투 죄종?',
    })
  })
})

describe('sinner event card names', () => {
  const t = (key: string) => key

  it('appends the event name of the card chapter', () => {
    const names = BattleNameListSchema.parse({ '10101': { name: '이상', aliases: [] } })
    const chapterNames = { 'aprilFools:dream2': '한봄 밤의 꿈 2' }
    expect(
      battleCardName(
        battleListName(names['10101'], 'story', '10101', undefined),
        battleEventTitle('sinnerEvent', ['aprilFools:dream2'], chapterNames, t),
      ),
    ).toBe('이상 (한봄 밤의 꿈 2)')
  })

  it('gives every shipped sinner event card its own name', () => {
    const chapters = new Map(
      Object.entries(SinnerEventSpecListSchema.parse(sinnerEventSpec)).map(([id, spec]) => [
        id,
        spec.chapters,
      ]),
    )
    const names = SinnerEventNameListSchema.parse(sinnerEventNamesKR)
    const chapterNames = BattleFacetNamesSchema.parse(facetNamesKR).chapters
    const labels = [...chapters.keys()].map((id) =>
      battleCardName(
        battleListName(names[id], 'story', id, undefined),
        battleEventTitle('sinnerEvent', chapters.get(id) ?? [], chapterNames, t),
      ),
    )
    expect(labels.length).toBeGreaterThan(0)
    expect(new Set(labels).size).toBe(labels.length)
  })

  it('appends no event name to other families', () => {
    const chapterNames = { 'aprilFools:dream2': '한봄 밤의 꿈 2' }
    expect(battleEventTitle('enemy', ['aprilFools:dream2'], chapterNames, t)).toBeUndefined()
    expect(battleCardName('굴절된 이발사', undefined)).toBe('굴절된 이발사')
  })
})

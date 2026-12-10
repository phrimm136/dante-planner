import { describe, it, expect } from 'vitest'

import { AssistantSpecListSchema } from '../../schemas/AssistantSchemas'
import { EngagementRowSchema, type EngagementRow } from '../../schemas/BattleDetailSchemas'
import { BattleNameListSchema } from '../../schemas/BattleSpecSchemas'
import { EnemySpecListSchema } from '../../schemas/EnemySchemas'
import { SinnerEventSpecListSchema } from '../../schemas/SinnerEventSchemas'
import { battleEventTitle } from '../battleListing'
import { coUnitChips, type CoUnitCard, type CoUnitCatalog } from '../coUnits'

function rawSpec(chapters: string[] = []) {
  return {
    cases: ['story'],
    chapters,
    themePacks: [],
    events: [],
    hidden: false,
    railwayLines: [],
    luxcavations: [],
    spriteId: 'sprite',
    sprite: { file: 'sprite.webp' },
    sortKey: { story: [1] },
  }
}

const ENEMY_NAMES = {
  '2000': '장미 표지판',
  '2001': '분노를 머금은 장미',
  '2002': '색욕을 머금은 장미',
  '3000': '가치우',
  '3001': '자로',
  '3002': '흑수 - 묘 : 쾌격',
  '3003': '흑수 - 묘 : 암격',
}

const SINNER_EVENT_CHAPTERS = new Map([['10101', ['aprilFools:dream3']]])
const CHAPTER_NAMES = { 'aprilFools:dream3': '한봄 밤의 꿈 3' }

const catalog: CoUnitCatalog = {
  specs: {
    enemy: EnemySpecListSchema.parse(
      Object.fromEntries(Object.keys(ENEMY_NAMES).map((id) => [id, rawSpec()])),
    ),
    assistant: AssistantSpecListSchema.parse({}),
    sinnerEvent: SinnerEventSpecListSchema.parse({ '10101': rawSpec(['aprilFools:dream3']) }),
  },
  names: {
    enemy: BattleNameListSchema.parse(
      Object.fromEntries(
        Object.entries(ENEMY_NAMES).map(([id, name]) => [id, { name, aliases: [] }]),
      ),
    ),
    assistant: {},
    sinnerEvent: BattleNameListSchema.parse({ '10101': { name: '이상', aliases: [] } }),
  },
  identityTitles: {},
  eventTitle: (family, id) =>
    battleEventTitle(family, SINNER_EVENT_CHAPTERS.get(id) ?? [], CHAPTER_NAMES, (key) => key),
}

const card = (id: string): CoUnitCard => ({ family: 'enemy', id })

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

const enemyCoUnit = (id: number, relation?: string) => ({
  unit: id,
  card: { family: 'enemy', id },
  ...(relation === undefined ? {} : { relation }),
})

const plainRow = rowWith([enemyCoUnit(3001), enemyCoUnit(3002), enemyCoUnit(3003)])

const chipText = (row: EngagementRow, current: CoUnitCard) =>
  coUnitChips(row, catalog, current).map((chip) => [chip.label, chip.relation])

describe('co-appearing units', () => {
  it('names a sinner event co-unit with its event', () => {
    const row = rowWith([{ unit: 10101, card: { family: 'sinnerEvent', id: 10101 } }])
    expect(chipText(row, card('3000')).map(([label]) => label)).toEqual(['이상 (한봄 밤의 꿈 3)'])
  })

  it('marks the units a card summons', () => {
    const row = rowWith([enemyCoUnit(2001, 'summons'), enemyCoUnit(2002, 'summons')])
    expect(chipText(row, card('2000'))).toEqual([
      ['분노를 머금은 장미', 'summons'],
      ['색욕을 머금은 장미', 'summons'],
    ])
  })

  it('marks the summoner on the page of a summoned unit', () => {
    const row = rowWith([enemyCoUnit(2000, 'summonedBy'), enemyCoUnit(2002)])
    const chips = chipText(row, card('2001'))
    expect(chips).toContainEqual(['장미 표지판', 'summonedBy'])
    expect(chips).toContainEqual(['색욕을 머금은 장미', undefined])
  })

  it('lists the co-units in row order without a relation', () => {
    expect(chipText(plainRow, card('3000'))).toEqual([
      ['자로', undefined],
      ['흑수 - 묘 : 쾌격', undefined],
      ['흑수 - 묘 : 암격', undefined],
    ])
  })

  it('links a chip to the other card on the same stage', () => {
    const [first] = coUnitChips(plainRow, catalog, card('3000'))
    expect(first).toMatchObject({
      family: 'enemy',
      id: '3001',
      stage: 'abbattle-test.json#10827',
    })
  })

  it('drops a co-unit whose card is not in the loaded spec lists', () => {
    const missing = rowWith([{ unit: 1, card: { family: 'enemy', id: 1 } }])
    expect(coUnitChips(missing, catalog, card('3000'))).toEqual([])
  })

  it('shows one chip per card and relation', () => {
    const twice = { ...plainRow, coUnits: [...plainRow.coUnits, ...plainRow.coUnits] }
    expect(coUnitChips(twice, catalog, card('3000'))).toHaveLength(3)
  })

  it('shows nothing on a row without co-units', () => {
    expect(coUnitChips(rowWith([]), catalog, card('3000'))).toEqual([])
  })

  it('hides a co-unit whose card is the current card', () => {
    const row = rowWith([{ unit: 3010, card: { family: 'enemy', id: 3000 } }, enemyCoUnit(3001)])
    const ids = coUnitChips(row, catalog, card('3000')).map((chip) => chip.id)
    expect(ids).not.toContain('3000')
    expect(ids).toContain('3001')
  })

  it('keeps a co-unit of the same id from another family', () => {
    const row = rowWith([{ unit: 3010, card: { family: 'enemy', id: 3000 } }])
    const ids = coUnitChips(row, catalog, { family: 'assistant', id: '3000' }).map(
      (chip) => chip.id,
    )
    expect(ids).toContain('3000')
  })
})

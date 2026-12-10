import { describe, it, expect, beforeEach, vi } from 'vitest'

import i18n from '@/lib/i18n'
import { ThemePackI18nSchema } from '@/shared/themePack'
import {
  BattleStageListSchema,
  BattleStageTextsSchema,
  EngagementRowSchema,
  type EngagementRow,
} from '../../schemas/BattleDetailSchemas'
import { BattleFacetNamesSchema } from '../../schemas/BattleSpecSchemas'
import {
  engagementLabel,
  engagementPlace,
  eventPlaceText,
  stageLabelText,
  suffixedLabel,
  type EngagementSources,
} from '../engagementLabels'
import { rowContentKey } from '../battleDetail'
import { groupSelectorRows, selectorEntries } from '../engagementRows'
import type { Translate } from '../enemy/enemyFacetOptions'

const translate: Translate = (key, options) => i18n.t(key, { ns: 'database', ...options })

function rawStage(fields: Record<string, unknown>) {
  return {
    source: 'test.json',
    stageId: 1,
    case: 'story',
    kind: 'battle',
    stageLevel: 30,
    waveCount: 1,
    maps: [],
    ...fields,
  }
}

const CANTO = 'storybattle-test.json#10448'
const WALPURGIS = 'storybattle-event-test.json#10570'
const RERUN = 'railway-test.json#100101'
const THEME = 'mirrordungeon-theme-test.json#2069001'
const RPG = 'storybattle-rpg-test.json#11054'
const RPG_TWO_FLOORS = 'storybattle-rpg-test.json#11033'
const DUNGEON = 'abbattle-test.json#10412'
const DUNGEON_TWIN = 'abbattle-test.json#10413'
const LEVELLED = 'abbattle-test.json#10301'
const EVENTS = 'mirrordungeon-events-test.json#2060018'
const LONG_EVENT = 'mirrordungeon-long-test.json#2070512'

const sources: EngagementSources = {
  stages: BattleStageListSchema.parse({
    [CANTO]: rawStage({ labels: [{ kind: 'canto', canto: 4, node: 48 }] }),
    [WALPURGIS]: rawStage({
      labels: [{ kind: 'walpurgis', ordinal: 8, difficulty: 'Normal', anchor: { canto: 8 } }],
    }),
    [RERUN]: rawStage({ labels: [{ kind: 'railway', line: 1001, node: 1, rerun: true }] }),
    [THEME]: rawStage({ case: 'mirrorDungeon', mirror: { themeIds: [1505] } }),
    [RPG]: rawStage({ labels: [{ kind: 'rpg', canto: 10, node: 5, route: 'B', floor: 'B1' }] }),
    [RPG_TWO_FLOORS]: rawStage({
      labels: [
        { kind: 'rpg', canto: 10, node: 5, route: 'B', floor: 'B1' },
        { kind: 'rpg', canto: 10, node: 5, route: 'B', floor: 'B2' },
      ],
    }),
    [DUNGEON]: rawStage({
      labels: [{ kind: 'storyDungeon', chapter: { canto: 4 }, dungeonId: 10401, stage: 54 }],
    }),
    [DUNGEON_TWIN]: rawStage({
      labels: [{ kind: 'storyDungeon', chapter: { canto: 4 }, dungeonId: 10401, stage: 54 }],
    }),
    [LEVELLED]: rawStage({
      labels: [{ kind: 'storyDungeon', chapter: { canto: 3 }, dungeonId: 10301, stage: 22 }],
    }),
    [EVENTS]: rawStage({ case: 'mirrorDungeon', mirror: { eventIds: ['90102001', '900001'] } }),
    [LONG_EVENT]: rawStage({ case: 'mirrorDungeon', mirror: { eventIds: ['901063'] } }),
  }),
  texts: BattleStageTextsSchema.parse({
    [WALPURGIS]: { labelTexts: [{ title: 'The 8th Walpurgis Night' }] },
    [RERUN]: { labelTexts: [{ line: 'Line 1', node: 'First Stop: Contact' }] },
  }),
  facetNames: BattleFacetNamesSchema.parse({
    chapters: {},
    railwayLines: {},
    luxcavations: {},
    events: {
      '900001': 'A field of white',
      '901063': "'This is a warzone.' Everyone said so.",
    },
  }),
  themePacks: ThemePackI18nSchema.parse({ '1505': { name: 'Trash Crab Theme' } }),
}

function rowOn(stage: string, fields: Record<string, unknown> = {}): EngagementRow {
  const labels = sources.stages[stage]?.labels ?? []
  return EngagementRowSchema.parse({
    stage,
    case: sources.stages[stage]?.case ?? 'story',
    label: labels.map((_, index) => index),
    level: 30,
    unit: 1000,
    wave: 1,
    spawn: '',
    hidden: false,
    stageScripts: [],
    mapName: 'Map',
    rowParts: [],
    facts: { generatedParts: [], phaseUnits: [], summons: [], buffGrants: [] },
    coUnits: [],
    ...fields,
  })
}

function storyEntries(rows: readonly EngagementRow[]): string[] {
  const story = groupSelectorRows(rows).find((each) => each.battleCase === 'story')
  return selectorEntries(
    story?.rows ?? [],
    (row) => engagementLabel(row, sources, translate),
    rowContentKey,
  ).map((entry) => suffixedLabel(entry, translate))
}

beforeEach(async () => {
  await i18n.changeLanguage('EN')
})

describe('engagement labels', () => {
  it('labels a canto stage by chapter and node with its level', () => {
    expect(engagementLabel(rowOn(CANTO, { level: 35 }), sources, translate)).toBe('4-48 (Lv. 35)')
  })

  it('labels a walpurgis stage by the night and its difficulty', () => {
    expect(engagementLabel(rowOn(WALPURGIS, { level: 45 }), sources, translate)).toBe(
      'The 8th Walpurgis Night · Normal (Lv. 45)',
    )
  })

  it('labels a rerun railway node by the rerun line and node short name', () => {
    expect(engagementLabel(rowOn(RERUN, { level: 55 }), sources, translate)).toBe(
      'Line 1 BokGak · First Stop: Contact (Lv. 55)',
    )
  })

  it('labels a mirror dungeon row by its theme pack name', () => {
    expect(engagementLabel(rowOn(THEME, { level: 50 }), sources, translate)).toBe(
      'Trash Crab Theme (Lv. 50)',
    )
  })

  it('labels an RPG battle by route and floor with the same text in each language', async () => {
    const row = rowOn(RPG)
    expect(engagementPlace(row, sources, translate)).toBe('10-B B1F')
    await i18n.changeLanguage('KR')
    await vi.waitFor(() => expect(i18n.language).toBe('KR'))
    expect(engagementPlace(row, sources, translate)).toBe('10-B B1F')
  })

  it('labels an RPG battle on route A by its route letter and floor', () => {
    expect(
      stageLabelText(
        { kind: 'rpg', canto: 10, node: 4, route: 'A', floor: '1' },
        undefined,
        translate,
      ),
    ).toBe('10-A 1F')
  })

  it('labels an RPG battle on a basement floor with the floor suffix', () => {
    expect(
      stageLabelText(
        { kind: 'rpg', canto: 10, node: 5, route: 'B', floor: 'B1' },
        undefined,
        translate,
      ),
    ).toBe('10-B B1F')
  })

  it('labels an RPG battle with no floor by its route letter alone', () => {
    expect(
      stageLabelText({ kind: 'rpg', canto: 10, node: 6, route: 'C-1' }, undefined, translate),
    ).toBe('10-C')
  })

  it('labels an RPG battle on a C sub-route by the letter C and its floor', () => {
    expect(
      stageLabelText(
        { kind: 'rpg', canto: 10, node: 6, route: 'C-2', floor: '7' },
        undefined,
        translate,
      ),
    ).toBe('10-C 7F')
  })

  it('parses an RPG label with or without a floor and rejects an unknown key', () => {
    const withLabels = (labels: unknown[]) =>
      BattleStageListSchema.safeParse({ 'rpg#1': rawStage({ labels }) }).success
    const floorless = { kind: 'rpg', canto: 10, node: 6, route: 'C-1' }
    expect(withLabels([floorless])).toBe(true)
    expect(withLabels([{ ...floorless, floor: '7' }])).toBe(true)
    expect(withLabels([{ ...floorless, extra: 1 }])).toBe(false)
  })

  it('joins every label of a row placed on two floors', () => {
    expect(engagementPlace(rowOn(RPG_TWO_FLOORS), sources, translate)).toBe('10-B B1F / 10-B B2F')
  })

  it('labels a row without a level by its place alone', () => {
    expect(engagementLabel(rowOn(CANTO, { level: null }), sources, translate)).toBe('4-48')
  })

  it('keeps one numbered entry per unit a stage spawns', () => {
    const night = 'The 8th Walpurgis Night · Normal (Lv. 45)'
    const labels = storyEntries([
      rowOn(WALPURGIS, { level: 45, unit: 1000 }),
      rowOn(WALPURGIS, { level: 45, unit: 1001 }),
      rowOn(WALPURGIS, { level: 45, unit: 1002 }),
    ])
    expect(labels).toEqual([`${night} (1)`, `${night} (2)`, `${night} (3)`])
  })

  it('collapses the rows of two stages with the same label and content', () => {
    const labels = storyEntries([rowOn(DUNGEON, { level: 14 }), rowOn(DUNGEON_TWIN, { level: 14 })])
    expect(labels).toEqual(['4-54 (Lv. 14)'])
  })

  it('omits an event place with no text and keeps the named ones', () => {
    const place = engagementPlace(rowOn(EVENTS), sources, translate)
    expect(place).toBe('A field of white')
    expect(place).not.toContain('90102001')
  })

  it('falls back to the case label when no place has text', () => {
    const row = rowOn(EVENTS, { stage: 'nowhere#1' })
    expect(engagementPlace(row, sources, translate)).toBe('MD')
  })
})

describe('story-dungeon labels', () => {
  it('labels a dungeon stage by chapter and dungeon stage with its level', () => {
    expect(engagementLabel(rowOn(DUNGEON, { level: 31 }), sources, translate)).toBe('4-54 (Lv. 31)')
  })

  it('keeps one entry per level for dungeon rows whose content matches per level', () => {
    const labels = storyEntries(
      [23, 24, 25].flatMap((level) => [
        rowOn(LEVELLED, { level }),
        rowOn(LEVELLED, { level, wave: 2 }),
      ]),
    )
    expect(labels).toEqual(['3-22 (Lv. 23)', '3-22 (Lv. 24)', '3-22 (Lv. 25)'])
  })

  it('labels an intervallo dungeon by intervallo part and dungeon stage', () => {
    expect(
      stageLabelText(
        {
          kind: 'storyDungeon',
          chapter: { number: '5.5', part: '2' },
          dungeonId: 910701,
          stage: 24,
        },
        undefined,
        translate,
      ),
    ).toBe('5.5-2-24')
  })

  it('labels an EX intervallo stage by the EX part and node', () => {
    expect(
      stageLabelText(
        { kind: 'intervallo', number: '8.5', part: 'EX', node: 1 },
        undefined,
        translate,
      ),
    ).toBe('8.5-EX-1')
  })

  it('labels a hard EX intervallo stage with the same node and Hard', () => {
    expect(
      stageLabelText(
        { kind: 'intervallo', number: '8.5', part: 'EX', node: 4, difficulty: 'HARD' },
        undefined,
        translate,
      ),
    ).toBe('8.5-EX-4 · Hard')
  })

  it('labels a hard EX dungeon battle by its dungeon stage and Hard', () => {
    expect(
      stageLabelText(
        {
          kind: 'storyDungeon',
          chapter: { number: '8.5', part: 'EX', difficulty: 'HARD' },
          dungeonId: 912101,
          stage: 14,
        },
        undefined,
        translate,
      ),
    ).toBe('8.5-EX-14 · Hard')
  })

  it('rejects a story-dungeon label carrying a dungeon node id', () => {
    const label = {
      kind: 'storyDungeon',
      chapter: { canto: 4 },
      dungeonId: 10401,
      stage: 54,
      dungeonNodeId: '10412',
    }
    expect(BattleStageListSchema.safeParse({ 'd#1': rawStage({ labels: [label] }) }).success).toBe(
      false,
    )
  })
})

describe('mirror event places', () => {
  it('shows the first 20 characters of a longer event text', () => {
    expect(engagementPlace(rowOn(LONG_EVENT), sources, translate)).toBe("'This is a warzone.'…")
  })

  it('shows an event text of 20 characters or fewer whole', () => {
    const short: EngagementSources = {
      ...sources,
      stages: {
        ...sources.stages,
        ...BattleStageListSchema.parse({
          'short#1': rawStage({ case: 'mirrorDungeon', mirror: { eventIds: ['1'] } }),
        }),
      },
      facetNames: { ...sources.facetNames, events: { '1': 'Twenty chars exactly' } },
    }
    const row = rowOn(LONG_EVENT, { stage: 'short#1' })
    expect(engagementPlace(row, short, translate)).toBe('Twenty chars exactly')
  })

  it('counts characters by code point', () => {
    expect(eventPlaceText('\u{1D49C}'.repeat(21))).toBe(`${'\u{1D49C}'.repeat(20)}…`)
    expect(eventPlaceText('\u{1D49C}'.repeat(20))).toBe('\u{1D49C}'.repeat(20))
  })
})

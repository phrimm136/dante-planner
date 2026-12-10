import { describe, it, expect } from 'vitest'

import { EngagementRowSchema } from '../../schemas/BattleDetailSchemas'
import { defaultRowIndex, groupSelectorRows, selectorEntries } from '../engagementRows'

function rowOf(battleCase: string, stage: string) {
  return EngagementRowSchema.parse({
    stage,
    case: battleCase,
    label: [],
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
  })
}

const rows = [
  rowOf('mirrorDungeon', 'mirrordungeon-test.json#1'),
  rowOf('story', 'storybattle-test.json#2'),
  rowOf('story', 'storybattle-test.json#3'),
  rowOf('luxcavation', 'exp-test.json#4'),
  rowOf('story', 'storybattle-test.json#5'),
  rowOf('story', 'storybattle-test.json#6'),
]
const groups = groupSelectorRows(rows)

describe('selector rows', () => {
  it('groups rows by mode in the list order, keeping file order inside a mode', () => {
    expect(groups.map((group) => group.battleCase)).toEqual([
      'story',
      'luxcavation',
      'mirrorDungeon',
    ])
    expect(groups[0]?.rows.map(({ index }) => index)).toEqual([1, 2, 4, 5])
  })

  it('collapses rows whose label and content match and numbers those whose content differs', () => {
    const specs = [
      { index: 0, label: 'A', content: 'x' },
      { index: 1, label: 'A', content: 'x' },
      { index: 2, label: 'A', content: 'y' },
      { index: 3, label: 'B', content: 'x' },
    ]
    const story = groups[0]?.rows ?? []
    const byRow = new Map(story.map((each, position) => [each.row, specs[position]]))
    const entries = selectorEntries(
      story,
      (row) => byRow.get(row)?.label ?? '',
      (row) => byRow.get(row)?.content ?? '',
    )
    expect(entries.map(({ index, label, suffix }) => [index, label, suffix])).toEqual([
      [1, 'A', 1],
      [4, 'A', 2],
      [5, 'B', undefined],
    ])
  })

  it('opens on the first row of the arrival mode, else the first row', () => {
    expect(defaultRowIndex(groups, 'mirrorDungeon')).toBe(0)
    expect(defaultRowIndex(groups, 'story')).toBe(1)
    expect(defaultRowIndex(groups, 'refractral')).toBe(1)
    expect(defaultRowIndex([], 'story')).toBeUndefined()
  })

  it('opens on the first row of a linked stage', () => {
    expect(defaultRowIndex(groups, 'story', 'storybattle-test.json#5')).toBe(4)
  })

  it('opens a linked stage in another mode than the arrival mode', () => {
    expect(defaultRowIndex(groups, 'story', 'exp-test.json#4')).toBe(3)
  })

  it('falls back to the arrival default on a stage the card does not hold', () => {
    expect(defaultRowIndex(groups, 'story', 'storybattle-test.json#99')).toBe(1)
    expect(defaultRowIndex(groups, 'story', undefined)).toBe(1)
  })
})

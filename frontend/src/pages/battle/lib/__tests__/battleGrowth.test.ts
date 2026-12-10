import { describe, it, expect } from 'vitest'

import { selectSkillLevel } from '@/shared/skill'
import {
  BattlePhaseSchema,
  type BattleGrowth,
  type BattlePhase,
} from '../../schemas/BattleDetailSchemas'
import { phaseTier, skillLevelAdder, statusView } from '../battleDetail'
import {
  clampGrowthInput,
  defaultGrowthInputs,
  growthState,
  grownPhase,
  passiveSlotIds,
  type GrowthInputs,
} from '../battleGrowth'

const WISDOM = 'ProjectGSTestWisdom'
const COURAGE = 'ProjectGSTestCourage'
const BENEVOLENCE = 'ProjectGSTestBenevolence'
const BASE_LEVEL = 50

const atLeast = (condition: string, value: number) => ({ condition, value })

function skillLevel(
  level: number,
  defType: string,
  skillLevelCorrection: number,
  unlock?: { condition: { condition: string; value: number }[] },
) {
  return {
    level,
    defType,
    attributeType: 'CRIMSON',
    atkType: defType === 'EVADE' ? 'NONE' : 'SLASH',
    defaultValue: 4,
    targetNum: 1,
    skillLevelCorrection,
    coins: [],
    coinString: '',
    ...(unlock === undefined ? {} : { unlock }),
  }
}

function skillEntry(levels: ReturnType<typeof skillLevel>[], fields: Record<string, unknown> = {}) {
  return {
    skillTier: 1,
    skillType: 'NORMAL',
    importanceLevel: 0,
    mpUsage: 0,
    isArea: false,
    levels,
    ...fields,
  }
}

const RAW_PHASE = {
  id: 1000,
  spriteId: '1000',
  hp: { defaultStat: 100, incrementByLevel: 2 },
  defCorrection: 0,
  minSpeedList: [3, 4],
  maxSpeedList: [5, 6],
  resistInfo: {
    atkResistList: [
      { type: 'SLASH', value: 2 },
      { type: 'PENETRATE', value: 1 },
      { type: 'HIT', value: 0.5 },
    ],
    attributeResistList: [],
  },
  battleKeywordList: [],
  skills: {
    '100001': skillEntry([
      skillLevel(1, 'ATTACK', 0),
      skillLevel(2, 'ATTACK', 0, { condition: [atLeast(COURAGE, 200)] }),
    ]),
    '100002': skillEntry([skillLevel(1, 'ATTACK', 3)]),
    '100003': skillEntry([skillLevel(1, 'EVADE', 0)]),
    '100004': skillEntry([skillLevel(1, 'ATTACK', 0)], {
      acquire: [
        { condition: [atLeast(WISDOM, 800)] },
        { condition: [atLeast(WISDOM, 500), atLeast(COURAGE, 500)] },
      ],
    }),
  },
  passives: {
    battlePassiveList: [
      ['200001', '200002'],
      ['200011', '200012'],
    ],
    supportPassiveList: [[], []],
    conditions: {},
    unlock: {
      '1': { '200002': { condition: [atLeast(BENEVOLENCE, 100)] } },
      '2': {
        '200011': { condition: [atLeast(WISDOM, 200)] },
        '200012': { condition: [atLeast(COURAGE, 200)] },
      },
    },
  },
  sanity: { hasSanity: false },
  growth: {
    tracks: [WISDOM, COURAGE, BENEVOLENCE],
    max: 1000,
    rows: [
      { category: 'UNIT_LEVEL_UPGRADE', value: 5, conditions: [atLeast(WISDOM, 200)] },
      { category: 'UNIT_LEVEL_UPGRADE', value: 5, conditions: [atLeast(COURAGE, 1000)] },
      { category: 'MAX_HP_ADD_UPGRADE', value: 300, conditions: [atLeast(BENEVOLENCE, 500)] },
      { category: 'SPEED_RANGE_UPGRADE', value: 3, conditions: [atLeast(WISDOM, 1000)] },
      { category: 'ATK_UPGRADE', value: 7, conditions: [atLeast(COURAGE, 700)] },
      { category: 'DEF_UPGRADE', value: 4, conditions: [atLeast(BENEVOLENCE, 900)] },
      { category: 'ATK_SLASH_RESIST_UPGRADE', floatValue: -1.5, conditions: [] },
    ],
  },
}

const phase: BattlePhase = BattlePhaseSchema.parse(RAW_PHASE)
if (phase.growth === undefined) throw new Error('no growth')
const growth: BattleGrowth = phase.growth

function skillOf(grown: BattlePhase, skillId: string) {
  const entry = grown.skills[skillId]
  if (entry === undefined) throw new Error(`no skill ${skillId}`)
  return entry
}

function inputs(wisdom: number, courage: number, benevolence: number): GrowthInputs {
  return { [WISDOM]: wisdom, [COURAGE]: courage, [BENEVOLENCE]: benevolence }
}

function shownSkillLevel(grown: BattlePhase, skillId: string, level: number, state: GrowthInputs) {
  const shown = selectSkillLevel(skillOf(grown, skillId).levels, phaseTier(grown, undefined)).level
  const adders = growthState(growth, state, BASE_LEVEL).skillLevelAdders
  return level + shown.skillLevelCorrection + skillLevelAdder(shown.defType, adders)
}

function passiveLists(grown: BattlePhase) {
  if (!('battlePassiveList' in grown.passives)) throw new Error('no passive lists')
  return grown.passives
}

const FULL = inputs(1000, 1000, 1000)
const NONE = inputs(0, 0, 0)

describe('growth inputs', () => {
  it('defaults every track to its maximum', () => {
    expect(defaultGrowthInputs(growth)).toEqual(FULL)
  })

  it('clamps an input into 0..max', () => {
    expect(clampGrowthInput(-5, growth)).toBe(0)
    expect(clampGrowthInput(1200, growth)).toBe(1000)
    expect(clampGrowthInput(499.7, growth)).toBe(499)
    expect(clampGrowthInput(Number.NaN, growth)).toBe(0)
  })
})

describe('growth at every track maximum', () => {
  const grown = grownPhase(phase, FULL)
  const state = growthState(growth, FULL, BASE_LEVEL)

  it('reaches the base level plus every level row, with every stat add', () => {
    expect(state).toEqual({
      level: 60,
      hpAdd: 300,
      speedAdd: 3,
      skillLevelAdders: { attack: 7, defense: 4 },
      slashResistAdd: -1.5,
    })
  })

  it('shows the grown status', () => {
    const view = statusView(grown, undefined, [], state.level, phaseTier(grown, undefined))
    expect(grown.hp).toEqual({ defaultStat: 400, incrementByLevel: 2 })
    expect(view.hp).toBe(520)
    expect(grown.minSpeedList).toEqual([6, 7])
    expect(grown.maxSpeedList).toEqual([8, 9])
    expect(view.defense).toEqual({ kind: 'shown', value: { level: 60, correction: 0 } })
    expect(view.physical).toEqual({ kind: 'shown', value: { slash: 0.5, pierce: 1, blunt: 0.5 } })
  })

  it('adds the attack adder, over the correction, and the defense adder to evade', () => {
    expect(shownSkillLevel(grown, '100001', state.level, FULL)).toBe(67)
    expect(shownSkillLevel(grown, '100002', state.level, FULL)).toBe(70)
    expect(shownSkillLevel(grown, '100003', state.level, FULL)).toBe(64)
  })

  it('unlocks the skill levels and acquires the acquired skill', () => {
    expect(skillOf(grown, '100001').levels.map((level) => level.level)).toEqual([1, 2])
    expect(Object.keys(grown.skills)).toContain('100004')
  })

  it('holds the last passive of every slot', () => {
    const { battlePassiveList, unlock } = passiveLists(phase)
    expect(passiveSlotIds(battlePassiveList, unlock, growth, FULL)).toEqual(battlePassiveList[1])
  })
})

describe('growth at zero on every track', () => {
  const grown = grownPhase(phase, NONE)
  const state = growthState(growth, NONE, BASE_LEVEL)

  it('stays at the base level with only the unconditional adds', () => {
    expect(state).toEqual({
      level: 50,
      hpAdd: 0,
      speedAdd: 0,
      skillLevelAdders: { attack: 0, defense: 0 },
      slashResistAdd: -1.5,
    })
  })

  it('keeps every skill at level 1 and hides the acquired skill', () => {
    for (const [id, entry] of Object.entries(grown.skills)) {
      expect([id, entry.levels.map((level) => level.level)]).toEqual([id, [1]])
    }
    expect(Object.keys(grown.skills)).not.toContain('100004')
  })

  it('keeps the base passives and leaves the locked slot empty', () => {
    const { battlePassiveList, unlock } = passiveLists(phase)
    expect(passiveSlotIds(battlePassiveList, unlock, growth, NONE)).toEqual(['200001', undefined])
  })
})

describe('an acquired skill', () => {
  it.each([
    ['wisdom 500 and courage 500', inputs(500, 500, 0), true],
    ['wisdom 800 alone', inputs(800, 0, 0), true],
    ['wisdom 499 and courage 1000', inputs(499, 1000, 0), false],
  ])('%s → shown %s', (_, state, shown) => {
    expect(Object.keys(grownPhase(phase, state).skills).includes('100004')).toBe(shown)
  })
})

describe('a phase without growth', () => {
  it('keeps the static kit', () => {
    const { growth: _growth, ...raw } = RAW_PHASE
    const plain = BattlePhaseSchema.parse(raw)
    expect(plain.growth).toBeUndefined()
    expect(grownPhase(plain, FULL)).toBe(plain)
  })
})

import { describe, expect, it } from 'vitest'

import assistant400001 from '@static/data/assistant/400001.json'
import {
  AssistantDataSchema,
  BattleStageListSchema,
  EnemyDataSchema,
  SinnerEventDataSchema,
} from '../BattleDetailSchemas'

function rawSkill(fields: Record<string, unknown> = {}, levelFields: Record<string, unknown> = {}) {
  return {
    skillTier: 1,
    skillType: 'NORMAL',
    importanceLevel: 0,
    mpUsage: 0,
    isArea: false,
    levels: [
      {
        level: 1,
        defType: 'ATTACK',
        attributeType: 'CRIMSON',
        atkType: 'SLASH',
        defaultValue: 4,
        targetNum: 1,
        skillLevelCorrection: 0,
        coins: [],
        coinString: '',
        ...levelFields,
      },
    ],
    ...fields,
  }
}

function rawPhase(fields: Record<string, unknown> = {}) {
  return {
    id: 1000,
    spriteId: '1000',
    hp: { defaultStat: 100, incrementByLevel: 5 },
    battleKeywordList: [],
    skills: { '100001': rawSkill() },
    passives: {},
    sanity: { hasSanity: false },
    ...fields,
  }
}

function rawPart(fields: Record<string, unknown> = {}) {
  return {
    id: 100001,
    partType: 'BODY',
    passives: {},
    skillIds: [100001],
    passiveIds: [],
    ownerType: 'ABNORMALITY',
    ...fields,
  }
}

function rawRow(fields: Record<string, unknown> = {}) {
  return {
    stage: 'storybattle-test.json#1',
    case: 'story',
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
    ...fields,
  }
}

function rawGroup(
  phaseFields: Record<string, unknown> = {},
  rowFields: Record<string, unknown> = {},
  kitFields: Record<string, unknown> = {},
) {
  return {
    units: { '1000': { phases: [rawPhase(phaseFields)], ...kitFields } },
    engagements: [rawRow(rowFields)],
  }
}

function rawStage(labels: unknown[]) {
  return {
    source: 'test.json',
    stageId: 1,
    case: 'story',
    kind: 'battle',
    stageLevel: 30,
    waveCount: 1,
    maps: [],
    labels,
  }
}

describe('battle unit owner type', () => {
  it('reads ABNORMALITY on a phase and its part', () => {
    const group = EnemyDataSchema.parse(
      rawGroup({ ownerType: 'ABNORMALITY', parts: [rawPart({ ownerType: 'ABNORMALITY' })] }),
    )
    const [phase] = group.units['1000']?.phases ?? []
    expect(phase?.ownerType).toBe('ABNORMALITY')
    expect(phase?.parts?.map((part) => part.ownerType)).toEqual(['ABNORMALITY'])
  })

  it('reads ENEMY on a phase', () => {
    const [phase] =
      EnemyDataSchema.parse(rawGroup({ ownerType: 'ENEMY' })).units['1000']?.phases ?? []
    expect(phase?.ownerType).toBe('ENEMY')
  })

  it('parses an assistant and an event sinner without an owner type', () => {
    const [assistant] = AssistantDataSchema.parse(rawGroup()).units['1000']?.phases ?? []
    const [sinner] =
      SinnerEventDataSchema.parse(rawGroup({}, {}, { eventCode: 'E', level: 30, uptie: 3 })).units[
        '1000'
      ]?.phases ?? []
    expect(assistant?.ownerType).toBeUndefined()
    expect(sinner?.ownerType).toBeUndefined()
  })

  it('rejects an owner type outside the client enum', () => {
    expect(EnemyDataSchema.safeParse(rawGroup({ ownerType: 'SINNER' })).success).toBe(false)
  })
})

describe('battle skill linked part types', () => {
  it('reads the linked part types of a skill', () => {
    const [phase] =
      EnemyDataSchema.parse(
        rawGroup({
          skills: {
            '100001': rawSkill({ linkedPartTypes: ['BODY'] }),
            '100002': rawSkill({ linkedPartTypes: ['HEAD', 'BODY'] }),
          },
        }),
      ).units['1000']?.phases ?? []
    const linked = Object.fromEntries(
      Object.entries(phase?.skills ?? {}).map(([id, skill]) => [id, skill.linkedPartTypes]),
    )
    expect(linked).toEqual({ '100001': ['BODY'], '100002': ['HEAD', 'BODY'] })
  })

  it('rejects a linked part type outside AB_PART_TYPE', () => {
    const skills = { '100001': rawSkill({ linkedPartTypes: ['WING'] }) }
    expect(EnemyDataSchema.safeParse(rawGroup({ skills })).success).toBe(false)
  })

  it('parses skills without linked part types', () => {
    const [phase] = EnemyDataSchema.parse(rawGroup()).units['1000']?.phases ?? []
    const skills = Object.values(phase?.skills ?? {})
    expect(skills.length).toBeGreaterThan(0)
    expect(skills.every((skill) => skill.linkedPartTypes === undefined)).toBe(true)
  })
})

describe('battle growth, form and co-unit fields', () => {
  const growth = {
    tracks: ['ProjectGSTestWisdom'],
    max: 1000,
    rows: [
      { category: 'UNIT_LEVEL_UPGRADE', value: 5, conditions: [] },
      { category: 'ATK_SLASH_RESIST_UPGRADE', floatValue: -0.5, conditions: [] },
    ],
  }

  it('reads the growth rows, the slash resist rows by float value', () => {
    const [phase] = AssistantDataSchema.parse(rawGroup({ growth })).units['1000']?.phases ?? []
    expect(phase?.growth?.max).toBe(1000)
    expect(phase?.growth?.rows).toEqual(growth.rows)
  })

  it('rejects a slash resist row by value and a value row by float value', () => {
    const swapped = (row: object) => rawGroup({ growth: { ...growth, rows: [row] } })
    expect(
      AssistantDataSchema.safeParse(
        swapped({ category: 'ATK_SLASH_RESIST_UPGRADE', value: -0.5, conditions: [] }),
      ).success,
    ).toBe(false)
    expect(
      AssistantDataSchema.safeParse(
        swapped({ category: 'UNIT_LEVEL_UPGRADE', floatValue: 5, conditions: [] }),
      ).success,
    ).toBe(false)
  })

  it('reads the skill level and passive unlocks', () => {
    const unlock = { condition: [{ condition: 'ProjectGSTestCourage', value: 200 }] }
    const skill = rawSkill()
    const [phase] =
      AssistantDataSchema.parse(
        rawGroup({
          skills: {
            '100001': {
              ...skill,
              levels: [...skill.levels, { ...skill.levels[0], level: 2, unlock }],
            },
          },
          passives: {
            battlePassiveList: [['200001'], ['200002']],
            supportPassiveList: [[], []],
            conditions: {},
            unlock: { '2': { '200002': unlock } },
          },
        }),
      ).units['1000']?.phases ?? []
    expect(phase?.skills['100001']?.levels[1]?.unlock).toEqual(unlock)
    const passives = phase?.passives
    const unlocks: Record<string, Record<string, unknown>> | undefined =
      passives !== undefined && 'unlock' in passives ? passives.unlock : undefined
    expect(unlocks?.['2']?.['200002']).toEqual(unlock)
  })

  it('rejects the retired skill level adders on a phase', () => {
    const raw = rawGroup({ skillLevelAdders: { attack: 7, defense: 4 } })
    expect(AssistantDataSchema.safeParse(raw).success).toBe(false)
  })

  it('rejects a growth row of an unknown category', () => {
    const unknown = { ...growth, rows: [{ category: 'CRIT_UPGRADE', value: 1, conditions: [] }] }
    expect(AssistantDataSchema.safeParse(rawGroup({ growth: unknown })).success).toBe(false)
  })

  it('reads the kit forms with their gifts and start buffs', () => {
    const startBuffs = [{ keywordId: 'Charge', stack: 4 }, { keywordId: 'BuffetShoes' }]
    const forms = [
      { key: 'base', giftIds: [], phase: rawPhase() },
      { key: 'shoes', giftIds: [990417, 990812], phase: rawPhase({ startBuffs }) },
    ]
    const parsed = AssistantDataSchema.parse(rawGroup({}, { forms: ['base', 'shoes'] }, { forms }))
    const kitForms = parsed.units['1000']?.forms ?? []
    expect(kitForms.map((form) => form.key)).toEqual(['base', 'shoes'])
    expect(kitForms[1]?.giftIds).toEqual([990417, 990812])
    expect(kitForms[1]?.phase.startBuffs).toEqual(startBuffs)
    expect(parsed.engagements[0]?.forms).toEqual(['base', 'shoes'])
  })

  it('rejects a row form outside base, shoes and cape', () => {
    expect(AssistantDataSchema.safeParse(rawGroup({}, { forms: ['wings'] })).success).toBe(false)
  })

  it('reads the phase maps and the co-units with their relations', () => {
    const coUnit = { unit: 1027, card: { family: 'enemy', id: 8564 }, relation: 'summons' }
    const [row] = EnemyDataSchema.parse(
      rawGroup({}, { phaseMaps: { '10002': 'Map__second' }, coUnits: [coUnit] }),
    ).engagements
    expect(row?.phaseMaps).toEqual({ '10002': 'Map__second' })
    expect(row?.coUnits).toEqual([coUnit])
  })

  it('reads the copied identity of a phase', () => {
    const [phase] =
      EnemyDataSchema.parse(rawGroup({ overridePersonalityId: 10302 })).units['1000']?.phases ?? []
    expect(phase?.overridePersonalityId).toBe(10302)
  })

  it('reads the story-dungeon and walpurgis label shapes', () => {
    const dungeon = { kind: 'storyDungeon', chapter: { canto: 4 }, dungeonId: 10401, stage: 54 }
    const walpurgis = {
      kind: 'walpurgis',
      ordinal: 5,
      difficulty: 'Normal',
      anchor: { number: '5.5', part: '1' },
    }
    const stages = BattleStageListSchema.parse({
      'dungeon#1': rawStage([dungeon]),
      'walpurgis#1': rawStage([walpurgis]),
    })
    expect(stages['dungeon#1']?.labels).toEqual([dungeon])
    expect(stages['walpurgis#1']?.labels).toEqual([walpurgis])
  })
})

describe('trigger-gated skill fields', () => {
  const withGate = (rowPatch: Record<string, unknown>) =>
    rawGroup(
      { gatedSkillIds: [100002], skills: { '100001': rawSkill(), '100002': rawSkill() } },
      rowPatch,
    )

  it('reads gatedSkillIds on a phase and unlockedSkillIds on a row', () => {
    const group = AssistantDataSchema.parse(withGate({ unlockedSkillIds: [100002] }))
    expect(group.units['1000']?.phases[0].gatedSkillIds).toEqual([100002])
    expect(group.engagements[0]?.unlockedSkillIds).toEqual([100002])
  })

  it('parses the shipped gates of 400005, each unlocked on some row', () => {
    const group = AssistantDataSchema.parse(assistant400001)
    const gatedIds = group.units['400005']?.phases.flatMap((one) => one.gatedSkillIds ?? []) ?? []
    const unlockedIds = new Set(group.engagements.flatMap((row) => row.unlockedSkillIds ?? []))
    expect(gatedIds.length).toBeGreaterThan(0)
    expect(gatedIds.filter((skillId) => !unlockedIds.has(skillId))).toEqual([])
  })

  it('rejects a non-numeric unlocked skill id', () => {
    expect(AssistantDataSchema.safeParse(withGate({ unlockedSkillIds: ['100002'] })).success).toBe(
      false,
    )
  })
})

describe('battle group units', () => {
  it('refuses a row whose unit the group lacks', () => {
    const result = EnemyDataSchema.safeParse(rawGroup({}, { unit: 8070 }))

    expect(result.success).toBe(false)
    expect(result.error?.issues).toContainEqual(
      expect.objectContaining({
        message: 'battle group has no unit 8070',
        path: ['engagements', 0, 'unit'],
      }),
    )
  })

  it('refuses a group without units', () => {
    const result = EnemyDataSchema.safeParse({ units: {}, engagements: [] })

    expect(result.success).toBe(false)
    expect(result.error?.issues.map((issue) => issue.message)).toContain(
      'battle group has no units',
    )
  })
})

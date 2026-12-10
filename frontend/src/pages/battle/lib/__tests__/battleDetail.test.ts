import { describe, it, expect } from 'vitest'

import {
  BattlePartSchema,
  BattlePhaseSchema,
  EngagementRowSchema,
  EnemyDataSchema,
  type BattlePhase,
  type EngagementRow,
} from '../../schemas/BattleDetailSchemas'
import {
  ALL_PARTS,
  acquireConditionText,
  displayedUnit,
  formName,
  headerMapName,
  isIdentityShaped,
  isShownPassive,
  rowParts,
  shownStageEffects,
  unitName,
  selectedPart,
  skillLevelAdder,
  skillLevelName,
  stageEffectEntries,
  stageEffectGrants,
  statAtLevel,
  statusView,
  visiblePassives,
  visibleSkills,
  withShownPassives,
} from '../battleDetail'

const skillIdsOf = (skills: { id: string }[]) => skills.map((skill) => skill.id)

function skillEntry() {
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
      },
    ],
  }
}

function skillsOf(...ids: number[]) {
  return Object.fromEntries(ids.map((id) => [String(id), skillEntry()]))
}

function rawPhase(fields: Record<string, unknown> = {}) {
  return {
    id: 1000,
    spriteId: '1000',
    hp: { defaultStat: 100, incrementByLevel: 5 },
    battleKeywordList: [],
    skills: skillsOf(100001),
    passives: {},
    sanity: { hasSanity: false },
    ...fields,
  }
}

function phaseOf(fields: Record<string, unknown> = {}): BattlePhase {
  return BattlePhaseSchema.parse(rawPhase(fields))
}

function partOf(id: number, partType: string, fields: Record<string, unknown> = {}) {
  return BattlePartSchema.parse({
    id,
    partType,
    passives: {},
    skillIds: [],
    passiveIds: [],
    ownerType: 'ABNORMALITY',
    ...fields,
  })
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

function rowOf(fields: Record<string, unknown> = {}): EngagementRow {
  return EngagementRowSchema.parse(rawRow(fields))
}

function grantOf(keywordId: string, derivable: boolean, stack = 1) {
  return {
    buffId: 1,
    keywordId,
    target: 'enemy' as const,
    stack,
    derivable,
    source: { kind: 'stageScript' as const, class: 'StageScript_Test' },
  }
}

describe('hp at a level', () => {
  it('floors defaultStat + incrementByLevel x level', () => {
    expect(statAtLevel({ defaultStat: 95, incrementByLevel: 12 }, 50)).toBe(695)
    expect(statAtLevel({ defaultStat: 20, incrementByLevel: 1.25 }, 50)).toBe(82)
  })
})

describe('part selection', () => {
  const head = partOf(11, 'HEAD', {
    skillIds: [100001, 100002],
    passiveIds: [200001],
    passives: { '200001': { importanceLevel: 0 } },
  })
  const body = partOf(12, 'BODY', { skillIds: [100003] })
  const phase = phaseOf({
    skills: skillsOf(100004, 100002, 100003, 100001),
    parts: [head, body],
  })
  const parts = rowParts(phase, undefined)

  it('offers HEAD and BODY and filters HEAD to its linked skills and passive', () => {
    expect(parts.map((part) => part.partType)).toEqual(['HEAD', 'BODY'])

    const selected = selectedPart(parts, 11)
    expect(skillIdsOf(visibleSkills(phase, parts, selected, undefined))).toEqual([
      '100001',
      '100002',
    ])
    expect(visiblePassives(phase, parts, selected)).toEqual([['200001', 0]])
  })

  it('shows every skill in ascending id order under All', () => {
    expect(
      skillIdsOf(visibleSkills(phase, parts, selectedPart(parts, ALL_PARTS), undefined)),
    ).toEqual(['100001', '100002', '100003', '100004'])
  })

  it('offers the one part of a single-part phase', () => {
    const single = phaseOf({ parts: [partOf(13, 'BODY')] })
    const singleParts = rowParts(single, undefined)
    expect(singleParts.map((part) => part.id)).toEqual([13])
    expect(selectedPart(singleParts, 13)?.partType).toBe('BODY')
  })

  it('lists every head-linked skill under each of several HEAD parts', () => {
    const linked = { skillIds: [100001, 100002, 100003] }
    const heavy = phaseOf({
      skills: skillsOf(100001, 100002, 100003),
      parts: [partOf(21, 'HEAD', linked), partOf(22, 'HEAD', linked), partOf(23, 'HEAD', linked)],
    })
    const heads = rowParts(heavy, undefined)
    expect(heads.map((part) => part.partType)).toEqual(['HEAD', 'HEAD', 'HEAD'])
    for (const each of heads) {
      expect(skillIdsOf(visibleSkills(heavy, heads, each, undefined))).toEqual([
        '100001',
        '100002',
        '100003',
      ])
    }
  })

  it('keeps an unlinked skill under All only', () => {
    expect(skillIdsOf(visibleSkills(phase, parts, undefined, undefined))).toContain('100004')
    for (const part of parts) {
      expect(skillIdsOf(visibleSkills(phase, parts, part, undefined))).not.toContain('100004')
    }
  })

  describe('a generated part', () => {
    const bull = phaseOf({
      skills: skillsOf(100001, 100002, 100003, 100004),
      parts: [
        partOf(31, 'BODY', { skillIds: [100001, 100002] }),
        partOf(32, 'HEAD', { skillIds: [100003, 100004], generatedBy: ['StageScript_Test'] }),
      ],
    })
    const withHead = rowOf({ rowParts: [32] })
    const withoutHead = rowOf()

    it('shows a generated part only on the rows that list it', () => {
      const partIds = (row: EngagementRow) => rowParts(bull, row).map((part) => part.id)
      expect(partIds(withHead)).toEqual([31, 32])
      expect(partIds(withoutHead)).toEqual([31])
    })

    it('lists the generated head part skills only on the rows that carry the head', () => {
      const skillsOn = (row: EngagementRow, selection: 'all' | number) => {
        const parts = rowParts(bull, row)
        return skillIdsOf(visibleSkills(bull, parts, selectedPart(parts, selection), row))
      }
      expect(skillsOn(withoutHead, ALL_PARTS)).toEqual(['100001', '100002'])
      expect(skillsOn(withHead, ALL_PARTS)).toEqual(['100001', '100002', '100003', '100004'])
      expect(skillsOn(withHead, 32)).toEqual(['100003', '100004'])
    })
  })
})

describe('trigger-gated skills', () => {
  const ungated = phaseOf({ skills: skillsOf(100001, 100002, 100003) })
  const phase: BattlePhase = { ...ungated, gatedSkillIds: [100003] }
  const unlocking = rowOf({ stage: 'storybattle-test.json#2', unlockedSkillIds: [100003] })
  const other = rowOf({ stage: 'storybattle-test.json#3' })
  const skillsOn = (row: EngagementRow | undefined) =>
    skillIdsOf(visibleSkills(phase, [], undefined, row))

  it('hides a gated skill on a row that does not unlock it', () => {
    expect(skillsOn(other)).not.toContain('100003')
  })

  it('hides a gated skill when no row is selected', () => {
    expect(skillsOn(undefined)).not.toContain('100003')
  })

  it('shows a gated skill on the row that unlocks it', () => {
    expect(skillsOn(unlocking)).toContain('100003')
  })

  it('shows an ungated skill on every row', () => {
    for (const row of [unlocking, other, undefined]) expect(skillsOn(row)).toContain('100002')
  })

  it('changes nothing for an unlocking row on a phase without gated skills', () => {
    expect(ungated).not.toHaveProperty('gatedSkillIds')
    expect(skillIdsOf(visibleSkills(ungated, [], undefined, unlocking))).toEqual(
      skillIdsOf(visibleSkills(ungated, [], undefined, other)),
    )
  })

  describe('combined with part selection', () => {
    const gated = phaseOf({
      skills: skillsOf(100001, 100002, 100003, 100004),
      parts: [
        partOf(41, 'HEAD', { skillIds: [100001, 100002] }),
        partOf(42, 'BODY', { skillIds: [100003] }),
      ],
      gatedSkillIds: [100002],
    })
    const parts = rowParts(gated, undefined)
    const row = rowOf()
    const unlocked = rowOf({ unlockedSkillIds: [100002] })
    const skillsOnPart = (selection: 'all' | number, each: EngagementRow) =>
      skillIdsOf(visibleSkills(gated, parts, selectedPart(parts, selection), each))

    it('drops the gated skill from All and from its part on a row without the unlock', () => {
      expect(skillsOnPart(ALL_PARTS, row)).toEqual(['100001', '100003', '100004'])
      expect(skillsOnPart(41, row)).toEqual(['100001'])
    })

    it('keeps the gated skill under All and its part on the unlocking row', () => {
      expect(skillsOnPart(ALL_PARTS, unlocked)).toContain('100002')
      expect(skillsOnPart(41, unlocked)).toEqual(['100001', '100002'])
    })
  })
})

describe('displayed unit', () => {
  it('takes the row unit, else the group id, else the first unit', () => {
    const group = EnemyDataSchema.parse({
      units: { '1000': { phases: [rawPhase()] }, '2000': { phases: [rawPhase({ id: 2000 })] } },
      engagements: [rawRow({ unit: 2000 })],
    })
    const [row] = group.engagements
    if (row === undefined) throw new Error('no row')
    const only2000 = EnemyDataSchema.parse({
      units: { '2000': { phases: [rawPhase({ id: 2000 })] } },
      engagements: [],
    })

    const shown = displayedUnit(group, '1000', row)
    expect(shown.unitId).toBe('2000')
    expect(shown.kit).toBe(group.units['2000'])
    expect(displayedUnit(group, '1000', undefined).unitId).toBe('1000')
    expect(displayedUnit(only2000, '1000', undefined).unitId).toBe('2000')
  })
})

describe('unit name', () => {
  it('falls back to the group id when the unit has no name', () => {
    const i18n = { units: { '8063': { name: 'King Trash Crab' }, '1280': {} } }
    expect(unitName(i18n, '8063', '8063')).toBe('King Trash Crab')
    expect(unitName(i18n, '1280', '8063')).toBe('8063')
  })
})

describe('shown passives', () => {
  it('drops the passives the texts mark hidden or leave out', () => {
    const phase = phaseOf({
      passives: {
        '1000001': { importanceLevel: 0 },
        '1000002': { importanceLevel: 0 },
        '9999994': { importanceLevel: 0 },
      },
    })
    const texts = { '1000001': { name: 'Shown' }, '1000002': { name: 'Hidden', hidden: true } }
    expect(
      visiblePassives(phase, rowParts(phase, undefined), undefined)
        .map(([id]) => id)
        .filter((id) => isShownPassive(texts, id)),
    ).toEqual(['1000001'])
  })

  it('drops a passive without any text', () => {
    expect(isShownPassive({}, '9999994')).toBe(false)
    expect(isShownPassive(undefined, '9999994')).toBe(false)
  })

  it('keeps the uptie slots of an identity-shaped list while dropping hidden passives', () => {
    const phase = phaseOf({
      passives: {
        battlePassiveList: [['1000001'], ['1000002'], [], []],
        supportPassiveList: [['1000003'], [], [], []],
        conditions: {},
      },
    })
    const texts = { '1000001': { name: 'Shown' }, '1000002': { hidden: true } }
    if (!isIdentityShaped(phase.passives)) throw new Error('not identity-shaped')
    const shown = withShownPassives(phase.passives, texts)
    expect(shown.battlePassiveList).toEqual([['1000001'], [], [], []])
    expect(shown.supportPassiveList).toEqual([[], [], [], []])
  })
})

describe('stage effect grants', () => {
  const row = rowOf({
    facts: {
      generatedParts: [],
      phaseUnits: [],
      summons: [],
      buffGrants: [
        grantOf('ChargeNoir', true),
        grantOf('ChargeNoir', false, 2),
        grantOf('GoldenBough', true),
        grantOf('ThirdPhase', false),
        grantOf('ChargeNoir', false, 5),
      ],
    },
  })
  const keywords = stageEffectGrants(row).map((grant) => grant.keywordId)

  it('shows every grant no spawned unit explains', () => {
    expect(keywords).toEqual(['ChargeNoir', 'ThirdPhase'])
  })

  it('leaves out the grants a spawned unit explains', () => {
    expect(keywords).not.toContain('GoldenBough')
  })

  it('keeps the first grant of a keyword granted more than once', () => {
    expect(stageEffectGrants(row).filter((grant) => grant.keywordId === 'ChargeNoir')).toEqual([
      grantOf('ChargeNoir', false, 2),
    ])
  })
})

describe('status view', () => {
  const blank = { kind: 'blank' }
  const pearl = partOf(100302, 'HEAD', {
    hp: { defaultStat: 120, incrementByLevel: 10 },
    defCorrection: -5,
    minSpeedList: [3],
    maxSpeedList: [6],
    resistInfo: {
      atkResistList: [
        { type: 'SLASH', value: 0.9 },
        { type: 'PENETRATE', value: 1.2 },
        { type: 'HIT', value: 0.9 },
      ],
      attributeResistList: [
        { type: 'CRIMSON', value: 1.2 },
        { type: 'INDIGO', value: 1.2 },
      ],
    },
    breakSection: { sectionList: [50] },
  })
  const whole = phaseOf({
    ownerType: 'ABNORMALITY',
    hp: { defaultStat: 17, incrementByLevel: 16 },
    parts: [partOf(100301, 'BODY'), pearl],
  })
  const wholeParts = rowParts(whole, undefined)
  const shadow = phaseOf({
    ownerType: 'ABNORMALITY',
    unitKeywordList: ['SHADOW_ENEMY'],
    hp: { defaultStat: 28, incrementByLevel: 4 },
    defCorrection: 3,
    minSpeedList: [2, 3],
    maxSpeedList: [5, 6],
    resistInfo: {
      atkResistList: [
        { type: 'SLASH', value: 2 },
        { type: 'PENETRATE', value: 0.5 },
      ],
      attributeResistList: [
        { type: 'AZURE', value: 2 },
        { type: 'INDIGO', value: 0.75 },
      ],
    },
    breakSection: { sectionList: [70, 30] },
    parts: [partOf(100303, 'BODY')],
  })
  const shadowShown = {
    hp: 188,
    speed: { kind: 'shown', value: { min: 2, max: 5 } },
    defense: { kind: 'shown', value: { level: 43, correction: 3 } },
    physical: { kind: 'shown', value: { slash: 2, pierce: 0.5, blunt: 1 } },
    sins: { kind: 'shown', value: { AZURE: 2, INDIGO: 0.75 } },
    breakSection: [70, 30],
  }

  it('blanks everything but HP for the whole of a two-part abnormality', () => {
    expect(statusView(whole, undefined, wholeParts, 40, 1)).toEqual({
      hp: 657,
      speed: blank,
      defense: blank,
      physical: blank,
      sins: blank,
      breakSection: undefined,
    })
  })

  it('blanks the whole of a one-part abnormality and shows its part when selected', () => {
    const phase = phaseOf({ ownerType: 'ABNORMALITY', parts: [pearl] })
    const parts = rowParts(phase, undefined)
    const wholeView = statusView(phase, undefined, parts, 40, 1)
    expect([wholeView.speed, wholeView.defense, wholeView.physical, wholeView.sins]).toEqual([
      blank,
      blank,
      blank,
      blank,
    ])
    const partView = statusView(phase, parts[0], parts, 40, 1)
    expect(partView.speed).toEqual({ kind: 'shown', value: { min: 3, max: 6 } })
    expect(partView.physical).toEqual({
      kind: 'shown',
      value: { slash: 0.9, pierce: 1.2, blunt: 0.9 },
    })
    expect(partView.breakSection).toEqual([50])
  })

  it('shows the values of a part when it is selected', () => {
    const view = statusView(whole, selectedPart(wholeParts, 100302), wholeParts, 40, 1)
    expect(view.hp).toBe(520)
    expect(view.defense).toEqual({ kind: 'shown', value: { level: 35, correction: -5 } })
    expect(view.sins).toEqual(
      expect.objectContaining({ value: expect.objectContaining({ CRIMSON: 1.2, INDIGO: 1.2 }) }),
    )
    expect(view.breakSection).toEqual([50])
  })

  it('keeps every value of a shadow abnormality under All', () => {
    expect(statusView(shadow, undefined, rowParts(shadow, undefined), 40, 1)).toEqual(shadowShown)
  })

  it('blanks a shadow abnormality once its unit keywords lose SHADOW_ENEMY', () => {
    const unshadowed = { ...shadow, unitKeywordList: [] }
    expect(statusView(unshadowed, undefined, rowParts(unshadowed, undefined), 40, 1).speed).toEqual(
      blank,
    )
  })

  it('reads SHADOW_ENEMY from the unit keywords, not the battle keywords', () => {
    const moved = { ...shadow, unitKeywordList: [], battleKeywordList: ['SHADOW_ENEMY'] }
    expect(statusView(moved, undefined, rowParts(moved, undefined), 40, 1).physical).toEqual(blank)
  })

  it('keeps the phase values of a non-abnormality with parts', () => {
    const enemy: BattlePhase = { ...shadow, ownerType: 'ENEMY', unitKeywordList: [] }
    expect(statusView(enemy, undefined, rowParts(enemy, undefined), 40, 1)).toEqual(shadowShown)
  })

  it('keeps the phase values of an abnormality with no parts', () => {
    const lone: BattlePhase = { ...shadow, unitKeywordList: [], parts: [] }
    expect(statusView(lone, undefined, [], 40, 1)).toEqual(shadowShown)
  })
})

describe('grown assist skills', () => {
  const KR_JOINERS = { and: ', ', or: ' 또는 ' }
  const WISDOM = 'ProjectGSTestWisdom'
  const COURAGE = 'ProjectGSTestCourage'
  const LESSON = 'ProjectGSTestLessonGrade'
  const conditionNames = { [WISDOM]: '지(智)', [COURAGE]: '용(勇)', [LESSON]: '형이상학 탐구' }
  const conditionGrades = { '3': '고급' }
  const acquire = [
    { condition: [{ condition: WISDOM, value: 800 }] },
    {
      condition: [
        { condition: WISDOM, value: 500 },
        { condition: COURAGE, value: 500 },
      ],
    },
  ]
  const lessonUnlock = { condition: [{ condition: LESSON, value: 3 }] }

  const ADDERS = { attack: 7, defense: 4 }

  it('adds the attack adder to attack and counter skills', () => {
    expect(skillLevelAdder('ATTACK', ADDERS)).toBe(7)
    expect(skillLevelAdder('COUNTER', ADDERS)).toBe(7)
  })

  it('adds the defense adder to guard and evade skills', () => {
    expect(skillLevelAdder('GUARD', ADDERS)).toBe(4)
    expect(skillLevelAdder('EVADE', ADDERS)).toBe(4)
  })

  it('reads the raw defense level of a phase, without the defense adder', () => {
    expect(statusView(phaseOf({ defCorrection: 0 }), undefined, [], 60, 5).defense).toEqual({
      kind: 'shown',
      value: { level: 60, correction: 0 },
    })
  })

  it('adds nothing without adders', () => {
    expect(skillLevelAdder('ATTACK', undefined)).toBe(0)
    expect(skillLevelAdder('GUARD', undefined)).toBe(0)
  })

  it('names a level of a skill by its own desc name', () => {
    const descs = [
      { name: '적격 1형' },
      { name: '적격 2형 - 파(破)' },
      { name: '적격 3형' },
      { name: '적격 4형' },
      { name: '적격 5형 - 진(進)' },
    ]
    expect(skillLevelName(descs, 2, '적격')).toBe('적격 2형 - 파(破)')
    expect(skillLevelName(descs, 5, '적격')).toBe('적격 5형 - 진(進)')
  })

  it('falls back to the skill name past the descs or on a desc without a name', () => {
    expect(skillLevelName([{ name: 'Lv1' }], 2, 'Skill')).toBe('Skill')
    expect(skillLevelName([{ desc: 'text' }], 1, 'Skill')).toBe('Skill')
  })

  it('joins the acquire sets by or and their conditions by and', () => {
    expect(acquireConditionText(acquire, conditionNames, KR_JOINERS)).toBe(
      '지(智) 800 또는 지(智) 500, 용(勇) 500',
    )
  })

  it('writes one AND set without or, and an unnamed condition by its key', () => {
    const [, both] = acquire
    if (both === undefined) throw new Error('no second acquire set')
    expect(acquireConditionText([both], { [WISDOM]: '지(智)' }, KR_JOINERS)).toBe(
      `지(智) 500, ${COURAGE} 500`,
    )
  })

  it('names a lesson-grade unlock by the lesson and its grade word', () => {
    expect(acquireConditionText([lessonUnlock], conditionNames, KR_JOINERS, conditionGrades)).toBe(
      '형이상학 탐구 고급',
    )
  })

  it('writes the lesson grade as its number without grade words', () => {
    expect(acquireConditionText([lessonUnlock], conditionNames, KR_JOINERS)).toBe('형이상학 탐구 3')
  })

  it('keeps track conditions as numbers beside grade words', () => {
    expect(acquireConditionText(acquire, conditionNames, KR_JOINERS, conditionGrades)).toBe(
      '지(智) 800 또는 지(智) 500, 용(勇) 500',
    )
  })
})

describe('header map', () => {
  const first = phaseOf({ id: 8044 })
  const second = phaseOf({ id: 80442 })
  const row = rowOf({ mapName: 'Cp4_Map', phaseMaps: { '80442': 'Cp4_Map__second' } })

  it('shows the phase map on the phase that has one and the row map on the others', () => {
    expect(headerMapName(row, second)).toBe('Cp4_Map__second')
    expect(headerMapName(row, first)).toBe('Cp4_Map')
  })

  it('has no map without a row', () => {
    expect(headerMapName(undefined, first)).toBeUndefined()
  })
})

describe('stage effect entries', () => {
  const grant = (keywordId: string, target: 'enemy' | 'ally' | 'unknown') => ({
    buffId: 1,
    keywordId,
    target,
    stack: 1,
    derivable: false,
    source: { kind: 'stageScript' as const, class: 'StageScript_Test' },
  })

  it('lists the form start buffs before the row grants, unsided', () => {
    expect(
      stageEffectEntries(
        [{ keywordId: 'Charge', stack: 3 }, { keywordId: 'BuffetShoes' }],
        [grant('MeursaultBuffet', 'unknown'), grant('Laceration', 'enemy')],
      ),
    ).toEqual([
      { keywordId: 'Charge', stack: 3, side: undefined },
      { keywordId: 'BuffetShoes', stack: undefined, side: undefined },
      { keywordId: 'MeursaultBuffet', stack: 1, side: undefined },
      { keywordId: 'Laceration', stack: 1, side: 'enemy' },
    ])
  })

  it('keeps one entry per keyword, the form start buff', () => {
    expect(
      stageEffectEntries([{ keywordId: 'Charge', stack: 4 }], [grant('Charge', 'ally')]),
    ).toEqual([{ keywordId: 'Charge', stack: 4, side: undefined }])
  })

  it('lists the row grants alone without start buffs', () => {
    expect(stageEffectEntries([], [grant('Laceration', 'ally')])).toEqual([
      { keywordId: 'Laceration', stack: 1, side: 'ally' },
    ])
  })
})

describe('shown stage effects', () => {
  const entry = (keywordId: string) => ({ keywordId, stack: undefined, side: undefined })
  const keyword = (name: string) => ({ name, desc: '', iconId: null, buffType: 'Neutral' })
  const entries = [entry('Charge'), entry('BuffetShoes')]

  it('drops an entry whose keyword has no text and counts it missing', () => {
    const { shown, missing } = shownStageEffects(entries, { Charge: keyword('C') })

    expect(shown.map((card) => card.entry.keywordId)).toEqual(['Charge'])
    expect(missing).toBe(1)
  })

  it('keeps every entry in order when all keywords have text', () => {
    const { shown, missing } = shownStageEffects(entries, {
      Charge: keyword('C'),
      BuffetShoes: keyword('S'),
    })

    expect(shown.map((card) => card.entry.keywordId)).toEqual(['Charge', 'BuffetShoes'])
    expect(missing).toBe(0)
  })

  it('keeps duplicate entries as given', () => {
    const { shown } = shownStageEffects([entry('Charge'), entry('Charge')], {
      Charge: keyword('C'),
    })

    expect(shown.map((card) => card.entry.keywordId)).toEqual(['Charge', 'Charge'])
  })

  it('shows nothing and misses nothing without entries', () => {
    expect(shownStageEffects([], { Charge: keyword('C') })).toEqual({ shown: [], missing: 0 })
  })
})

describe('form name', () => {
  it('reads the form name from the phase texts', () => {
    expect(formName({ formNames: { shoes: 'S' } }, 'shoes')).toBe('S')
  })

  it('has no name for a form the phase texts lack', () => {
    expect(formName({ formNames: { shoes: 'S' } }, 'cape')).toBeUndefined()
  })

  it('has no name without form names', () => {
    expect(formName({}, 'shoes')).toBeUndefined()
  })

  it('has no name without phase texts', () => {
    expect(formName(undefined, 'shoes')).toBeUndefined()
  })
})

/** Shared spec/i18n fixtures for the identity detail page tests. */

import { IdentityDataSchema, IdentityI18nSchema } from '../schemas/IdentitySchemas'

function handSkill(
  skillTier: number,
  defType: string,
  attributeType: string,
  atkType: string,
  firstLevel: number,
) {
  return {
    skillTier,
    skillType: 'SKILL',
    importanceLevel: 0,
    mpUsage: 0,
    isArea: false,
    levels: [
      {
        level: firstLevel,
        defType,
        attributeType,
        atkType,
        defaultValue: 4,
        targetNum: 1,
        skillLevelCorrection: 0,
        coins: [{ scale: 2, operator: 'ADD', grade: 1, color: 'GOLD', special: false }],
        coinString: 'C',
      },
    ],
  }
}

export const identitySpec = IdentityDataSchema.parse({
  updatedDate: 20250101,
  skillKeywordList: ['Burst'],
  battleKeywordList: ['Burst'],
  panicType: '9999',
  season: 6,
  rank: 3,
  hp: { defaultStat: 66, incrementByLevel: 3.5 },
  defCorrection: 5,
  minSpeedList: [3, 3, 4, 4],
  maxSpeedList: [5, 6, 7, 7],
  unitKeywordList: ['SMALL', 'SYNTHETIC_GROUP'],
  staggerList: [60, 30],
  ResistInfo: { SLASH: 0.5, PENETRATE: 2, HIT: 1 },
  mentalConditionInfo: {
    add: ['OnWinDuelAsParryingCountMultiply10AndPlus20Percent'],
    min: ['OnDieAllyAsLevelRatio10'],
  },
  skills: {
    '1011401': handSkill(1, 'ATTACK', 'AMBER', 'SLASH', 1),
    '1011402': handSkill(2, 'ATTACK', 'VIOLET', 'SLASH', 1),
    '1011403': handSkill(3, 'ATTACK', 'SHAMROCK', 'SLASH', 3),
    '1011404': handSkill(4, 'GUARD', 'NEUTRAL', 'NONE', 1),
  },
  passives: {
    battlePassiveList: [
      ['1011402', '1011403'],
      ['1011402', '1011403', '1011401'],
      [],
      ['1011402', '1011403', '1011411'],
    ],
    supportPassiveList: [[], [], ['1011421'], []],
    conditions: {
      '1011401': { type: 'STOCK', values: { SHAMROCK: 5 } },
      '1011411': { type: 'STOCK', values: { SHAMROCK: 5 } },
      '1011421': { type: 'STOCK', values: { SHAMROCK: 4 } },
    },
  },
})

export const identityI18n = IdentityI18nSchema.parse({
  name: 'Synthetic -\nIdentity',
  skills: {
    '1011401': { name: 'Skill One', descs: [{ desc: 'Test skill', coinDescs: [] }] },
    '1011402': { name: 'Skill Two', descs: [{ desc: 'Test skill 2', coinDescs: [] }] },
    '1011403': { name: 'Skill Three', descs: [{ desc: 'Test skill 3', coinDescs: [] }] },
    '1011404': { name: 'Defense Skill', descs: [{ desc: 'Defense skill', coinDescs: [] }] },
  },
  passives: {
    '1011402': { name: 'Passive 1', desc: 'Passive description 1' },
    '1011403': { name: 'Passive 2', desc: 'Passive description 2' },
    '1011411': { name: 'Passive 3', desc: 'Passive description 3' },
    '1011421': { name: 'Support Passive', desc: 'Support passive description' },
    '1011401': { name: 'Battle Passive', desc: 'Battle passive description' },
  },
})

export const pairedSkillsIdentitySpec = IdentityDataSchema.parse({
  ...identitySpec,
  skills: {
    '1031001': handSkill(1, 'ATTACK', 'AMBER', 'PENETRATE', 1),
    '1031002': handSkill(2, 'ATTACK', 'CRIMSON', 'PENETRATE', 1),
    '1031003': handSkill(3, 'ATTACK', 'SCARLET', 'PENETRATE', 3),
    '1031004': handSkill(1, 'COUNTER', 'SCARLET', 'PENETRATE', 1),
    '1031005': handSkill(1, 'ATTACK', 'AMBER', 'PENETRATE', 1),
    '1031006': handSkill(2, 'ATTACK', 'CRIMSON', 'PENETRATE', 1),
    '1031007': handSkill(3, 'ATTACK', 'SCARLET', 'PENETRATE', 3),
    '1031008': handSkill(1, 'COUNTER', 'SCARLET', 'PENETRATE', 1),
  },
})

export const pairedSkillsIdentityI18n = IdentityI18nSchema.parse({
  name: 'Paired\nSkills',
  skills: Object.fromEntries(
    Object.keys(pairedSkillsIdentitySpec.skills).map((skillId) => [
      skillId,
      { name: `Skill ${skillId}`, descs: [] },
    ]),
  ),
  passives: identityI18n.passives,
})

export const identityTraitLabels = {
  SYNTHETIC_GROUP: 'Synthetic Group',
}

export const identityTranslations: Record<string, string> = {
  'skill.skill1': 'Skill 1',
  'skill.skill2': 'Skill 2',
  'skill.skill3': 'Skill 3',
  'skill.defense': 'Defense',
  'passive.battle': 'Battle Passives',
  'passive.support': 'Support Passives',
  'passive.resonance': 'Resonance',
  'passive.stock': 'Stock',
  'sanity.title': 'Sanity',
  'sanity.panicType': 'Panic Type',
  'sanity.panicEffect': 'Panic Effect',
  'sanity.increaseHeader': 'Factors increasing Sanity',
  'sanity.decreaseHeader': 'Factors decreasing Sanity',
  'identity.unitKeyword': 'Unit Keywords',
  'section.skills': 'Skills',
  'section.passives': 'Passives',
  'section.ego': 'E.G.O',
  'section.sanity': 'Sanity',
}

const SYNTHETIC_FONT_ADVANCE_TABLE = {
  face: 'Synthetic',
  source: 'synthetic',
  ascender: 0.8,
  descender: 0.2,
  capLine: 0.7,
  lineHeight: 1.2,
  normalSpacingOffset: 0,
  averageAdvance: 0.5,
  advances: {},
  inkTop: [],
  inkBottom: [],
  fallbacks: [],
}

const SYNTHETIC_STATIC_DATA: Record<string, unknown> = {
  'fontAdvances/name/EN': SYNTHETIC_FONT_ADVANCE_TABLE,
  'keyword/list/spec': {
    Burst: {
      iconId: null,
      buffType: 'Negative',
      identities: [],
      egos: [],
      egoGifts: [],
      enemies: [],
      assistants: [],
      sinnerEvents: [],
    },
  },
  'keyword/list/i18n/EN': { Burst: { name: 'Synthetic Burst', desc: 'Synthetic keyword' } },
  colorCode: {},
  'skillTag/EN': {},
}

export function syntheticImporter(
  queryKey: readonly unknown[],
): () => Promise<{ default: unknown }> {
  const sourceKey = queryKey.join('/')
  const data = SYNTHETIC_STATIC_DATA[sourceKey]
  if (data === undefined) throw new Error(`no synthetic static data for ${sourceKey}`)
  return () => Promise.resolve({ default: data })
}

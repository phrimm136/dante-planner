/** Shared spec/i18n fixtures for the EGO detail page tests. */

import { EGODataSchema, EGOI18nSchema } from '../schemas/EGOSchemas'

function egoSkillLevel(level: number, operator: string, defaultValue: number, scale: number) {
  return {
    level,
    defType: 'ATTACK',
    attributeType: 'CRIMSON',
    atkType: 'SLASH',
    defaultValue,
    targetNum: 3,
    skillLevelCorrection: 2,
    coins: [{ scale, operator, grade: 1, color: 'GOLD', special: false }],
    coinString: 'C',
  }
}

function egoSkill(skillType: string, levels: ReturnType<typeof egoSkillLevel>[]) {
  return { skillTier: 3, skillType, importanceLevel: 0, mpUsage: 20, isArea: false, levels }
}

export const egoSpec = EGODataSchema.parse({
  updatedDate: 20230101,
  egoType: 'TETH',
  season: 1,
  attributeResist: {
    CRIMSON: 0.5,
    SCARLET: 1,
    AMBER: 2,
    SHAMROCK: 1,
    AZURE: 2,
    INDIGO: 1,
    VIOLET: 1,
    WHITE: 2,
    BLACK: 2,
  },
  requirements: { CRIMSON: 5, AMBER: 1, SHAMROCK: 1 },
  skills: {
    '2010211': egoSkill('EGO_AWAKEN', [
      egoSkillLevel(1, 'ADD', 12, 8),
      egoSkillLevel(4, 'ADD', 14, 12),
    ]),
    '2010221': egoSkill('EGO_EROSION', [egoSkillLevel(1, 'SUB', 24, 12)]),
  },
  maxThreadspin: 5,
  passives: { passiveList: [[], ['2010211'], [], [], ['2010212']] },
  battleKeywordList: ['Combustion'],
})

export const egoI18n = EGOI18nSchema.parse({
  name: 'Synthetic EGO',
  skills: {
    '2010211': {
      name: 'Synthetic Awakening',
      descs: [
        { desc: '', coinDescs: ['Inflict 2 Combustion'] },
        {},
        { desc: '', coinDescs: ['Inflict 4 Combustion'] },
        { desc: '', coinDescs: ['Inflict 4 Combustion'] },
        { desc: 'Awakening tier 5', coinDescs: ['Inflict 6 Combustion'] },
      ],
    },
    '2010221': {
      name: 'Synthetic Corrosion',
      descs: [
        { desc: 'Targets randomly', coinDescs: ['Inflict 2 Combustion'] },
        {},
        { desc: 'Targets randomly', coinDescs: ['Inflict 4 Combustion'] },
        { desc: 'Targets randomly', coinDescs: ['Inflict 4 Combustion'] },
        { desc: 'Erosion tier 5', coinDescs: ['Inflict 6 Combustion'] },
      ],
    },
  },
  passives: {
    '2010211': { name: 'Ember', desc: 'On Clash Win, inflict Combustion' },
    '2010212': { name: 'Ember', desc: 'On Use of a Wrath Skill, Clash Power +1' },
  },
})

export const egoTranslations: Record<string, string> = {
  'skill.awakening': 'Awakening',
  'skill.corrosion': 'Corrosion',
  'passive.none': 'No passives',
  'tabs.skills': 'Skills',
  'passive.battle': 'Battle Passives',
  'meta.season': 'Season',
  'meta.releaseDate': 'Release Date',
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
    Combustion: {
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
  'keyword/list/i18n/EN': {
    Combustion: { name: 'Synthetic Combustion', desc: 'Synthetic keyword' },
  },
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

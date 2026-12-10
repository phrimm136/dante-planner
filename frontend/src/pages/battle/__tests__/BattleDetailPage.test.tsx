import { describe, it, expect, beforeEach, vi } from 'vitest'
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { QueryClientProvider } from '@tanstack/react-query'
import {
  RouterProvider,
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
} from '@tanstack/react-router'
import type { ReactNode } from 'react'

import i18n from '@/lib/i18n'
import {
  getBattleKeywordIconPath,
  getBattleSkillIconPath,
  getBattleSpritePath,
  getHazardGradedPlatePath,
  getHazardHiddenPlatePath,
  getHazardPlatePath,
  getHazardSupplementPlatePath,
  getLevelNumberHyphenPlatePath,
  getLevelNumberUndefPlatePath,
  getPanicIconPath,
  getStageBackgroundPath,
} from '@/shared/assets'
import { useEntityListI18n, useEntityListSpec } from '@/shared/entityCatalog'
import { createTestQueryClient } from '@/test-utils/queryClient'
import { mountRoute } from '@/test-utils/mountRoute'
import AssistantDetailPage from '../AssistantDetailPage'
import BattlePage from '../BattlePage'
import EnemyDetailPage from '../EnemyDetailPage'
import { BattleEgoDataSchema, BattleEgoI18nSchema } from '../schemas/BattleDetailSchemas'
import { battleFilterStore } from '../stores/battleFilterStore'
import { battleModeStore, setBattleMode } from '../stores/battleModeStore'

const LOAD_WAIT_MS = 10000
const TEST_BUDGET_MS = 30000

type Raw = Record<string, unknown>
type ByLanguage = Record<string, Raw>

function skillLevel(fields: Raw = {}) {
  return {
    level: 1,
    defType: 'ATTACK',
    attributeType: 'CRIMSON',
    atkType: 'SLASH',
    defaultValue: 4,
    targetNum: 1,
    skillLevelCorrection: 0,
    coins: [],
    coinString: '',
    ...fields,
  }
}

function skill(fields: Raw = {}) {
  return {
    skillTier: 1,
    skillType: 'NORMAL',
    importanceLevel: 0,
    mpUsage: 0,
    isArea: false,
    levels: [skillLevel()],
    ...fields,
  }
}

function skillsOf(...ids: number[]) {
  return Object.fromEntries(ids.map((id) => [String(id), skill()]))
}

function phase(id: number, fields: Raw = {}) {
  return {
    id,
    spriteId: String(id),
    hp: { defaultStat: 100, incrementByLevel: 1 },
    battleKeywordList: [],
    skills: skillsOf(id * 100 + 1),
    passives: {},
    sanity: { hasSanity: false },
    ...fields,
  }
}

function part(id: number, partType: string, fields: Raw = {}) {
  return {
    id,
    partType,
    passives: {},
    skillIds: [],
    passiveIds: [],
    ownerType: 'ABNORMALITY',
    ...fields,
  }
}

const storyStage = (node: number) => `storybattle-test.json#${String(node)}`
const MIRROR_STAGE = 'mirrordungeon-test.json#1'

function row(unit: number, stage: string, fields: Raw = {}) {
  return {
    stage,
    case: stage === MIRROR_STAGE ? 'mirrorDungeon' : 'story',
    label: stage === MIRROR_STAGE ? [] : [0],
    level: 30,
    unit,
    wave: 1,
    spawn: '',
    hidden: false,
    stageScripts: [],
    mapName: 'TestMap',
    rowParts: [],
    facts: { generatedParts: [], phaseUnits: [], summons: [], buffGrants: [] },
    coUnits: [],
    ...fields,
  }
}

function grant(keywordId: string, derivable: boolean, stack = 1) {
  return {
    buffId: 1,
    keywordId,
    target: 'enemy',
    stack,
    derivable,
    source: { kind: derivable ? 'passive' : 'stageScript', class: 'Test' },
  }
}

function withGrants(...grants: Raw[]): Raw {
  return { facts: { generatedParts: [], phaseUnits: [], summons: [], buffGrants: grants } }
}

function single(unit: number, kit: Raw, rowFields: Raw = {}) {
  return { units: { [String(unit)]: kit }, engagements: [row(unit, storyStage(1), rowFields)] }
}

function unitTexts(unit: number, phases: Raw, fields: Raw = {}) {
  return { units: { [String(unit)]: { ...fields, phases } } }
}

const STAGE_NODES = [1, 2, 3, 10, 11, 12, 20, 21, 22, 23, 24, 25, 26, 27]

const STAGES = {
  ...Object.fromEntries(
    STAGE_NODES.map((node) => [
      storyStage(node),
      {
        source: 'storybattle-test.json',
        stageId: node,
        case: 'story',
        kind: 'test',
        stageLevel: 30,
        waveCount: 1,
        maps: [],
        labels: [{ kind: 'canto', canto: 4, node }],
      },
    ]),
  ),
  [MIRROR_STAGE]: {
    source: 'mirrordungeon-test.json',
    stageId: 1,
    case: 'mirrorDungeon',
    kind: 'test',
    stageLevel: 60,
    waveCount: 1,
    maps: [],
  },
}

const STAGE_TEXTS = { [MIRROR_STAGE]: { title: 'Test Floor' } }

const PLACED_SPRITE = {
  file: 'placed.webp',
  feetY: 0,
  ppu: 100,
  anchorX: 0.5,
  anchorY: 0,
  width: 400,
  height: 300,
  massBox: [0.1, 0.1, 0.4, 0.5],
  centroid: [0.25, 0.3],
  drawnBox: [0, 0, 0.5, 0.6],
}

const RICH_PASSIVE_DESC =
  'Turn Start: <color=#ff6000><mark=#ff000040><b><u>Gain 8 [Protection]</u></b></mark></color>\n- Gain 2 fewer [Protection] at Turn Start <color=#ff6000><mark=#ff000040><b><u>for every type of negative effect on this unit</u></b></mark></color>'

const PLATES: Record<string, Raw> = {
  '98070': { classType: 'ZAYIN' },
  '98071': { classType: 'TETH', hazardGrade: '03' },
  '98072': { classType: 'HYPHEN' },
  '98073': { classType: 'SUPPLEMENT', hazardGrade: '01' },
  '98074': { classType: 'HIDDEN' },
  '98075': { classType: 'HE', hazardGrade: '02' },
  '98076': { classType: 'WAW', hazardGrade: '01' },
  '98077': { classType: 'UNDEF' },
}

const growthPhase = phase(499915, {
  minSpeedList: [3],
  maxSpeedList: [6],
  defCorrection: 0,
  growth: {
    tracks: ['ZHI', 'YONG', 'REN'],
    max: 1000,
    rows: [
      {
        category: 'UNIT_LEVEL_UPGRADE',
        value: 10,
        conditions: [{ condition: 'ZHI', value: 1000 }],
      },
      { category: 'ATK_UPGRADE', value: 4, conditions: [{ condition: 'YONG', value: 500 }] },
      { category: 'DEF_UPGRADE', value: 3, conditions: [{ condition: 'REN', value: 500 }] },
    ],
  },
  skills: {
    '49991501': skill({
      levels: [
        skillLevel(),
        skillLevel({ level: 2, unlock: { condition: [{ condition: 'ZHI', value: 1000 }] } }),
      ],
    }),
    '49991503': skill({ levels: [skillLevel({ defType: 'GUARD' })] }),
    '49991505': skill({
      acquire: [
        {
          condition: [
            { condition: 'ZHI', value: 500 },
            { condition: 'YONG', value: 500 },
          ],
        },
        { condition: [{ condition: 'ZHI', value: 800 }] },
      ],
    }),
    '49991506': skill(),
  },
  gatedSkillIds: [49991506],
  passives: {
    battlePassiveList: [
      ['49991511', '49991521'],
      ['49991512', '49991521'],
    ],
    supportPassiveList: [['949991501'], ['949991501']],
    conditions: {},
    unlock: {
      '1': {
        '949991501': { condition: [{ condition: 'ProjectGSTestLessonGrade', value: 3 }] },
      },
      '2': { '49991512': { condition: [{ condition: 'ZHI', value: 1000 }] } },
    },
  },
})

const formPhase = (id: number, file: string, startBuffs: Raw[]) =>
  phase(id, { sprite: { file: `${file}.webp` }, startBuffs })

const GROWTH_STAGE = storyStage(11)
const GROWTH_UNLOCK_STAGE = storyStage(12)

const GROUPS: Record<string, Record<string, Raw>> = {
  enemy: {
    '98001': {
      units: {
        '98001': { phases: [phase(98001)] },
        '98002': { phases: [phase(98002)] },
        '98003': { phases: [phase(98003)] },
      },
      engagements: [
        row(98001, storyStage(3), { mapName: 'MapFirst' }),
        row(98002, storyStage(3), { mapName: 'MapFirst' }),
        row(98003, storyStage(3), { mapName: 'MapFirst' }),
        row(98001, MIRROR_STAGE, { level: 60, mapName: 'MapMirror' }),
        row(98002, MIRROR_STAGE, { level: 60, mapName: 'MapMirror' }),
      ],
    },
    '98010': {
      units: {
        '98010': {
          phases: [
            phase(98010, {
              ownerType: 'ENEMY',
              skills: skillsOf(9801001, 9801002, 9801003, 9801004, 9801005, 9801006),
              parts: [
                part(9801001, 'BODY', {
                  skillIds: [9801001, 9801002, 9801003, 9801004],
                  ownerType: 'ENEMY',
                }),
                part(9801002, 'HEAD', {
                  skillIds: [9801005, 9801006],
                  generatedBy: ['StageScript_Test'],
                  ownerType: 'ENEMY',
                }),
              ],
            }),
          ],
        },
      },
      engagements: [
        row(98010, storyStage(1), { mapName: 'MapOne' }),
        row(98010, storyStage(2), { mapName: 'MapTwo', rowParts: [9801002] }),
      ],
    },
    '98020': single(
      98020,
      {
        phases: [
          phase(98020, { sprite: { file: 'phase1.webp' } }),
          phase(98021, { sprite: { file: 'phase2.webp' } }),
          phase(98022, { sprite: { file: 'phase3.webp' } }),
          phase(98023, { sprite: { file: 'phase4.webp' } }),
        ],
      },
      { mapName: 'MapRow', phaseMaps: { '98021': 'MapSecond' } },
    ),
    '98030': {
      units: { '98030': { phases: [phase(98030)] } },
      engagements: [
        row(98030, storyStage(1), withGrants(grant('KwStage', false), grant('KwPassive', true))),
        row(98030, storyStage(2)),
      ],
    },
    '98040': single(98040, {
      phases: [
        phase(98040, {
          ownerType: 'ABNORMALITY',
          hp: { defaultStat: 500, incrementByLevel: 2 },
          skills: skillsOf(9804001, 9804002, 9804003, 9804004),
          parts: [
            part(9804001, 'HEAD', {
              hp: { defaultStat: 300, incrementByLevel: 1 },
              minSpeedList: [2],
              maxSpeedList: [4],
              defCorrection: 1,
              breakSection: { sectionList: [50] },
              resistInfo: {
                atkResistList: [{ type: 'SLASH', value: 1.2 }],
                attributeResistList: [],
              },
              passives: { '9804001': { importanceLevel: 0 } },
              passiveIds: [9804001],
              skillIds: [9804001, 9804002],
            }),
            part(9804002, 'BODY', {
              passives: { '9804002': { importanceLevel: 0 } },
              passiveIds: [9804002],
              skillIds: [9804003],
            }),
          ],
        }),
      ],
    }),
    '98050': single(
      98050,
      {
        phases: [
          phase(98050, {
            ownerType: 'ABNORMALITY',
            skills: { '9805001': skill({ levels: [skillLevel({ skillLevelCorrection: 3 })] }) },
            parts: [
              part(9805001, 'BODY', {
                hp: { defaultStat: 200, incrementByLevel: 1 },
                minSpeedList: [3],
                maxSpeedList: [6],
                defCorrection: 2,
                resistInfo: {
                  atkResistList: [{ type: 'SLASH', value: 1.2 }],
                  attributeResistList: [
                    { type: 'CRIMSON', value: 1.2 },
                    { type: 'INDIGO', value: 1.2 },
                  ],
                },
                skillIds: [9805001],
              }),
            ],
          }),
        ],
      },
      { level: 40 },
    ),
    '98060': single(98060, {
      phases: [
        phase(98060, {
          ownerType: 'ABNORMALITY',
          unitKeywordList: ['SHADOW_ENEMY'],
          minSpeedList: [2],
          maxSpeedList: [5],
          defCorrection: 3,
          breakSection: { sectionList: [50] },
          resistInfo: {
            atkResistList: [{ type: 'SLASH', value: 2 }],
            attributeResistList: [{ type: 'INDIGO', value: 0.75 }],
          },
          parts: [part(9806001, 'BODY')],
        }),
      ],
    }),
    ...Object.fromEntries(
      Object.entries(PLATES).map(([id, badge]) => [
        id,
        single(Number(id), { phases: [phase(Number(id))], badge }),
      ]),
    ),
    '98080': single(98080, { phases: [phase(98080)] }),
    '98081': single(98081, {
      phases: [
        phase(98081, {
          egoList: [
            { egoID: 20101, egoLevel: 2 },
            { egoID: 20103, egoLevel: 2 },
          ],
        }),
      ],
    }),
    '98082': single(98082, {
      phases: [phase(98082, { sanity: { hasSanity: true, panicType: 9998 } })],
    }),
    '98083': single(98083, {
      phases: [phase(98083, { sanity: { hasSanity: true, panicType: 9997 } })],
    }),
    '98084': single(98084, {
      phases: [phase(98084), phase(98085, { passives: { '9808502': { importanceLevel: 0 } } })],
    }),
    '98086': single(
      98086,
      { phases: [phase(98086, { skills: skillsOf(9808601, 9808602), gatedSkillIds: [9808602] })] },
      { unlockedSkillIds: [9808602] },
    ),
    '98087': single(98087, { phases: [phase(98087, { sprite: PLACED_SPRITE })] }),
    '98088': single(98088, { phases: [phase(98088, { overridePersonalityId: 10106 })] }),
    '98089': single(98089, {
      phases: [phase(98089, { sanity: { hasSanity: true, panicType: 1234 } })],
    }),
    '98090': {
      units: {
        '98090': { phases: [phase(98090)] },
        '98091': { phases: [phase(98091, { skills: skillsOf(9809101, 9809102) })] },
      },
      engagements: [row(98090, storyStage(1)), row(98091, storyStage(2))],
    },
  },
  assistant: {
    '499910': {
      units: {
        '499910': {
          level: 50,
          phases: [phase(499910, { skills: skillsOf(49991001, 49991002, 49991003, 49991004) })],
        },
        '499915': { level: 50, phases: [growthPhase] },
      },
      engagements: [
        row(499910, storyStage(10), { level: null }),
        row(499915, GROWTH_STAGE, { level: null }),
        row(499915, GROWTH_UNLOCK_STAGE, { level: null, unlockedSkillIds: [49991506] }),
      ],
    },
    '499920': {
      units: {
        '499920': {
          level: 30,
          phases: [formPhase(499920, 'form-base', [])],
          forms: [
            { key: 'base', giftIds: [], phase: formPhase(499920, 'form-base', []) },
            {
              key: 'shoes',
              giftIds: [],
              phase: formPhase(499920, 'form-shoes', [
                { keywordId: 'Charge', stack: 3 },
                { keywordId: 'BuffetShoes' },
              ]),
            },
            {
              key: 'cape',
              giftIds: [],
              phase: formPhase(499920, 'form-cape', [
                { keywordId: 'Charge', stack: 4 },
                { keywordId: 'BuffetShoes' },
                { keywordId: 'BuffetGoldenClothes' },
              ]),
            },
          ],
        },
        '499921': { level: 1, phases: [formPhase(499921, 'cocoon', [])] },
      },
      engagements: [
        row(499920, storyStage(20), { forms: ['base'] }),
        row(499920, storyStage(21), { forms: ['shoes'], ...withGrants(grant('Charge', false)) }),
        row(499920, storyStage(22), { forms: ['cape'], ...withGrants(grant('Charge', false)) }),
        row(499920, storyStage(23), { forms: ['base', 'shoes', 'cape'] }),
        row(499920, storyStage(24), { forms: ['base', 'shoes'] }),
        row(499920, storyStage(25), { forms: ['shoes', 'cape'] }),
        row(499921, storyStage(26), { level: 1 }),
      ],
    },
    '499930': single(499930, {
      level: 30,
      phases: [phase(499930, { sanity: { hasSanity: true, panicType: 7008 } })],
    }),
  },
}

const GROWTH_TEXTS: ByLanguage = {
  EN: unitTexts(499915, {
    '499915': {
      conditionNames: {
        ZHI: 'Zhi (智)',
        YONG: 'Yong (勇)',
        REN: 'Ren (仁)',
        ProjectGSTestLessonGrade: 'Metaphysics',
      },
      conditionGrades: { '3': 'Advanced' },
      skills: {
        '49991501': { name: 'Strike', descs: [{ name: 'Strike I' }, { name: 'Strike II' }] },
      },
      passives: {
        '49991511': { name: 'Base Passive' },
        '49991512': { name: 'Grown Passive' },
        '49991521': { name: 'Plain Passive' },
        '949991501': { name: 'Lesson Passive' },
      },
    },
  }),
  KR: unitTexts(499915, {
    '499915': {
      conditionNames: {
        ZHI: '지(智)',
        YONG: '용(勇)',
        REN: '인(仁)',
        ProjectGSTestLessonGrade: '형이상학적 탐구',
      },
      conditionGrades: { '3': '고급' },
      passives: {
        '49991511': { name: '기본 패시브' },
        '49991512': { name: '성장 패시브' },
        '49991521': { name: '일반 패시브' },
        '949991501': { name: '수업 패시브' },
      },
    },
  }),
}

const FORM_TEXTS: ByLanguage = {
  EN: unitTexts(499920, {
    '499920': { formNames: { shoes: 'Pink Mary Janes', cape: 'Golden Shroud' } },
  }),
  KR: unitTexts(499920, {
    '499920': { formNames: { shoes: '분홍색 메리 제인', cape: '황금 수의' } },
  }),
}

const ENVY_TEXTS: ByLanguage = {
  EN: unitTexts(98088, {}, { name: 'Peccatulum Invidiae?' }),
  KR: unitTexts(98088, {}, { name: '질투 죄종?' }),
}

const TEXTS: Record<string, Record<string, ByLanguage>> = {
  enemy: {
    '98010': {
      EN: unitTexts(98010, { '98010': { parts: { '9801001': { name: 'Body' } } } }),
    },
    '98030': {
      EN: unitTexts(98030, {}),
    },
    '98040': {
      EN: unitTexts(98040, {
        '98040': {
          parts: { '9804001': { name: 'Head' }, '9804002': { name: 'Shell' } },
          passives: { '9804001': { name: 'Head Passive' }, '9804002': { name: 'Shell Passive' } },
        },
      }),
    },
    '98080': {
      EN: unitTexts(98080, {
        '98080': {
          skills: {
            '9808001': { name: 'Cut', descs: [], flavor: 'A cut through the test.' },
          },
        },
      }),
    },
    '98082': {
      EN: unitTexts(98082, {
        '98082': {
          sanity: {
            panicName: 'Test Panic',
            panicText: 'Does not act.',
            lowMoraleText: 'Gain 1 Paralysis (3 times per turn)',
          },
        },
      }),
    },
    '98083': {
      EN: unitTexts(98083, { '98083': { sanity: { panicText: 'Unobservable' } } }),
    },
    '98084': {
      EN: unitTexts(98084, {
        '98085': { passives: { '9808502': { name: 'Rich Passive', desc: RICH_PASSIVE_DESC } } },
      }),
    },
    '98088': ENVY_TEXTS,
    '98089': {
      EN: unitTexts(98089, { '98089': { sanity: { panicText: 'Does not act.' } } }),
    },
  },
  assistant: {
    '499910': GROWTH_TEXTS,
    '499920': FORM_TEXTS,
    '499930': {
      EN: unitTexts(499930, { '499930': { sanity: { panicText: 'Does not act.' } } }),
    },
  },
}

const EGO_SPECS = {
  '20101': BattleEgoDataSchema.parse({
    egoType: 'ZAYIN',
    skills: { '2010111': skill() },
    passives: { passiveList: [[], ['2010111'], [], [], ['2010112']] },
  }),
  '20103': BattleEgoDataSchema.parse({
    egoType: 'TETH',
    skills: {
      '2010311': skill({ skillType: 'AWAKEN' }),
      '2010321': skill({ skillType: 'EROSION' }),
    },
    passives: { passiveList: [['2010311']] },
  }),
}

const EGO_TEXTS = {
  '20101': BattleEgoI18nSchema.parse({
    name: 'First E.G.O',
    skills: { '2010111': { name: 'First Skill', descs: [] } },
    passives: { '2010111': { name: 'First Passive', desc: '' } },
  }),
  '20103': BattleEgoI18nSchema.parse({
    name: 'Second E.G.O',
    skills: {
      '2010311': { name: 'Awakening', descs: [] },
      '2010321': { name: 'Corrosion', descs: [] },
    },
    passives: { '2010311': { name: 'Second Passive', desc: '' } },
  }),
}

const KEYWORD_NAMES: Record<string, Record<string, string>> = {
  EN: {
    KwStage: 'Stage Blessing',
    KwPassive: 'Own Passive',
    Charge: 'Charge',
    BuffetShoes: 'Pink Mary Janes',
    BuffetGoldenClothes: 'Golden Shroud',
    Protection: 'Protection',
  },
  KR: {
    KwStage: '무대 축복',
    KwPassive: '자기 패시브',
    Charge: '충전',
    BuffetShoes: '분홍색 메리 제인',
    BuffetGoldenClothes: '황금 수의',
    Protection: '보호',
  },
}

const keywordSpec = {
  iconId: null,
  buffType: 'Positive',
  identities: [],
  egos: [],
  egoGifts: [],
  enemies: [],
  assistants: [],
  sinnerEvents: [],
}

const LIST_CARD = {
  cases: ['story'],
  chapters: [],
  themePacks: [],
  events: [],
  hidden: false,
  railwayLines: [],
  luxcavations: [],
  spriteId: '98000',
  sprite: { file: '98000.webp' },
  sortKey: { story: [1] },
}

const IDENTITY_TITLES: Record<string, Raw> = {
  EN: { '10106': 'W Corp. L3 Cleanup Agent' },
  KR: { '10106': 'W사 3등급 정리 요원' },
}

const FACET_NAMES = { chapters: {}, railwayLines: {}, luxcavations: {}, events: {} }

const loaded = (data: unknown) => Promise.resolve({ default: data })

const inLanguage = <T,>(table: Record<string, T>, language: string): T | undefined =>
  table[language] ?? table.EN

vi.mock(import('@/shared/entityCatalog'), async (importOriginal) => {
  const actual = await importOriginal()
  const withKeywords = <T extends { kind: string }>(config: T): T =>
    config.kind === 'keyword'
      ? {
          ...config,
          specImport: () =>
            loaded(
              Object.fromEntries(
                Object.keys(KEYWORD_NAMES.EN ?? {}).map((key) => [key, keywordSpec]),
              ),
            ),
          i18nImport: (language: string) =>
            loaded(
              Object.fromEntries(
                Object.entries(inLanguage(KEYWORD_NAMES, language) ?? {}).map(([key, name]) => [
                  key,
                  { name, desc: '' },
                ]),
              ),
            ),
        }
      : config
  return {
    ...actual,
    useEntityListSpec: (config) => actual.useEntityListSpec(withKeywords(config)),
    useEntityListI18n: (config) => actual.useEntityListI18n(withKeywords(config)),
  }
})

vi.mock(import('../hooks/useBattleDetailData'), async (importOriginal) => {
  const actual = await importOriginal()
  const synthetic = <T extends { kind: string }>(config: T): T => ({
    ...config,
    specImport: (id: string) => loaded(GROUPS[config.kind]?.[id]),
    i18nImport: (id: string, language: string) =>
      loaded(inLanguage(TEXTS[config.kind]?.[id] ?? {}, language) ?? { units: {} }),
  })
  return {
    ...actual,
    ENEMY_DETAIL: synthetic(actual.ENEMY_DETAIL),
    ASSISTANT_DETAIL: synthetic(actual.ASSISTANT_DETAIL),
    SINNER_EVENT_DETAIL: synthetic(actual.SINNER_EVENT_DETAIL),
  }
})

vi.mock(import('../hooks/useBattleStageData'), async (importOriginal) => {
  const actual = await importOriginal()
  const config = {
    ...actual.BATTLE_STAGES,
    specImport: () => loaded(STAGES),
    i18nImport: () => loaded(STAGE_TEXTS),
  }
  return {
    ...actual,
    BATTLE_STAGES: config,
    useBattleStageListSpec: () => useEntityListSpec(config),
    useBattleStageListI18n: () => useEntityListI18n(config),
  }
})

vi.mock(import('../hooks/useBattleFacetNames'), async (importOriginal) => {
  const actual = await importOriginal()
  const config = { ...actual.BATTLE_FACET_NAMES, i18nImport: () => loaded(FACET_NAMES) }
  return {
    ...actual,
    BATTLE_FACET_NAMES: config,
    useBattleFacetNames: () => useEntityListI18n(config),
  }
})

vi.mock(import('../hooks/useBattleEgoDetailData'), () => ({
  useBattleEgoDetailSpec: (id: string) => {
    const spec = Object.entries(EGO_SPECS).find(([egoId]) => egoId === id)?.[1]
    if (spec === undefined) throw new Error(`no synthetic E.G.O ${id}`)
    return spec
  },
  useBattleEgoDetailI18n: (id: string) => {
    const texts = Object.entries(EGO_TEXTS).find(([egoId]) => egoId === id)?.[1]
    if (texts === undefined) throw new Error(`no synthetic E.G.O texts ${id}`)
    return texts
  },
}))

vi.mock(import('../hooks/useEnemyListData'), async (importOriginal) => {
  const actual = await importOriginal()
  const config = {
    ...actual.ENEMY_LIST,
    specImport: () => loaded({ '98000': LIST_CARD }),
    i18nImport: () => loaded({ '98000': { name: 'Listed Enemy', aliases: [] } }),
  }
  return {
    ...actual,
    ENEMY_LIST: config,
    useEnemyListSpec: () => useEntityListSpec(config),
    useEnemyListI18n: () => useEntityListI18n(config),
  }
})

vi.mock(import('../hooks/useAssistantListData'), async (importOriginal) => {
  const actual = await importOriginal()
  const config = {
    ...actual.ASSISTANT_LIST,
    specImport: () => loaded({}),
    i18nImport: () => loaded({}),
  }
  return {
    ...actual,
    ASSISTANT_LIST: config,
    useAssistantListSpec: () => useEntityListSpec(config),
    useAssistantListI18n: () => useEntityListI18n(config),
  }
})

vi.mock(import('../hooks/useSinnerEventListData'), async (importOriginal) => {
  const actual = await importOriginal()
  const config = {
    ...actual.SINNER_EVENT_LIST,
    specImport: () => loaded({}),
    i18nImport: () => loaded({}),
  }
  return {
    ...actual,
    SINNER_EVENT_LIST: config,
    useSinnerEventListSpec: () => useEntityListSpec(config),
    useSinnerEventListI18n: () => useEntityListI18n(config),
  }
})

vi.mock(import('@/pages/identity'), async (importOriginal) => {
  const actual = await importOriginal()
  const config = {
    ...actual.IDENTITY_LIST,
    i18nImport: (language: string) => loaded(inLanguage(IDENTITY_TITLES, language)),
  }
  return {
    ...actual,
    IDENTITY_LIST: config,
    useIdentityListI18n: () => useEntityListI18n(config),
  }
})

vi.mock(import('@/shared/themePack'), async (importOriginal) => ({
  ...(await importOriginal()),
  useThemePackListI18n: () => ({}),
}))

vi.mock(import('@/shared/sanity'), async (importOriginal) => ({
  ...(await importOriginal()),
  usePanicInfo: () => ({
    data: { '7008': { name: 'Shared Panic', lowMoraleDesc: '', panicDesc: '', iconId: 7008 } },
  }),
}))

vi.mock(import('@/shared/filter'), async (importOriginal) => ({
  ...(await importOriginal()),
  useUnitKeywordsAll: () => ({}),
}))

vi.mock(import('@/shared/assets'), async (importOriginal) => ({
  ...(await importOriginal()),
  getStageBackgroundPath: (mapName: string) => `/test/stage/${mapName}`,
  getBattleSpritePath: (family: string, file: string) => `/test/sprite/${family}/${file}`,
  getBattleSkillIconPath: (iconId: string) => `/test/skill/${iconId}`,
  getBattleKeywordIconPath: (keyword: string) => `/test/keyword/${keyword}`,
  getPanicIconPath: (panicType: string) => `/test/panic/${panicType}`,
}))

beforeEach(async () => {
  await i18n.changeLanguage('EN')
  battleFilterStore.resetAll()
  battleModeStore.setState(battleModeStore.getInitialState())
})

function requireSlot(name: string): HTMLElement {
  const element = document.querySelector<HTMLElement>(`[data-slot="${name}"]`)
  if (element === null) throw new Error(`no ${name} slot rendered`)
  return element
}

function stageQuery(stage: string | undefined): string {
  return stage === undefined ? '' : `?stage=${encodeURIComponent(stage)}`
}

async function settled() {
  await waitFor(() => expect(requireSlot('detail-sections')).toBeDefined(), {
    timeout: LOAD_WAIT_MS,
  })
  await waitFor(() => expect(document.querySelectorAll('[data-slot="skeleton"]').length).toBe(0), {
    timeout: LOAD_WAIT_MS,
  })
}

async function mountEnemy(id: string, stage?: string) {
  mountRoute('/battle/enemy/$id', `/battle/enemy/${id}${stageQuery(stage)}`, EnemyDetailPage)
  await settled()
}

async function mountAssistant(id: string, stage?: string) {
  mountRoute(
    '/battle/assistant/$id',
    `/battle/assistant/${id}${stageQuery(stage)}`,
    AssistantDetailPage,
  )
  await settled()
}

function selectorGroup(name: string) {
  return within(requireSlot('detail-selector')).queryByRole('group', { name })
}

function groupButtons(name: string): string[] {
  const group = selectorGroup(name)
  if (group === null) return []
  return within(group)
    .getAllByRole('button')
    .map((button) => button.textContent ?? '')
}

function pressed(name: string): string | undefined {
  const group = selectorGroup(name)
  if (group === null) return undefined
  return within(group)
    .getAllByRole('button')
    .find((button) => button.getAttribute('aria-pressed') === 'true')?.textContent
}

function selectIn(group: string, label: string) {
  const found = selectorGroup(group)
  if (found === null) throw new Error(`no ${group} group`)
  fireEvent.click(within(found).getByRole('button', { name: label }))
}

function renderedSkillIds(): string[] {
  return [...requireSlot('detail-sections').querySelectorAll('[data-skill-id]')].map(
    (card) => card.getAttribute('data-skill-id') ?? '',
  )
}

function renderedPassiveIds(): (string | null)[] {
  return [...requireSlot('detail-sections').querySelectorAll('[data-passive-id]')].map((card) =>
    card.getAttribute('data-passive-id'),
  )
}

function metadata() {
  return within(requireSlot('detail-metadata'))
}

function stageEffectKeywords(): (string | null)[] {
  const block = within(requireSlot('detail-selector')).queryByTestId('battle-stage-effects')
  if (block === null) return []
  return [...block.querySelectorAll('[data-keyword-id]')].map((card) =>
    card.getAttribute('data-keyword-id'),
  )
}

function statCell(alt: string): string | null | undefined {
  return requireSlot('detail-metadata').querySelector(`img[alt="${alt}"]`)?.parentElement
    ?.textContent
}

function statCells(alts: readonly string[]): (string | null | undefined)[] {
  return alts.map(statCell)
}

const SIN_CELLS = ['CRIMSON', 'SCARLET', 'AMBER', 'SHAMROCK', 'AZURE', 'INDIGO', 'VIOLET']
const RESIST_CELLS = ['Slash', 'Pierce', 'Blunt', ...SIN_CELLS]
const WHOLE_BLANK_CELLS = ['Speed', 'Defense', ...RESIST_CELLS]

describe('engagement selector', () => {
  it(
    'opens on the first Mirror Dungeon row when arriving from Mirror Dungeon',
    async () => {
      setBattleMode('mirrorDungeon')
      await mountEnemy('98001')

      expect(pressed('MD')).toBe('Test Floor (Lv. 60) (1)')
      expect(pressed('Story')).toBeUndefined()
    },
    TEST_BUDGET_MS,
  )

  it(
    'opens on the first story row and numbers the units a stage spawns',
    async () => {
      await mountEnemy('98001')

      expect(pressed('Story')).toBe('4-3 (Lv. 30) (1)')
      expect(groupButtons('Story')).toEqual([
        '4-3 (Lv. 30) (1)',
        '4-3 (Lv. 30) (2)',
        '4-3 (Lv. 30) (3)',
      ])
    },
    TEST_BUDGET_MS,
  )

  it(
    'shows a generated part only on the row that carries it',
    async () => {
      await mountEnemy('98010')

      expect(pressed('Story')).toBe('4-1 (Lv. 30)')
      expect(groupButtons('Part')).toEqual(['All', 'Body'])
      expect(renderedSkillIds()).toEqual(['9801001', '9801002', '9801003', '9801004'])

      selectIn('Story', '4-2 (Lv. 30)')

      await waitFor(() => expect(groupButtons('Part')).toEqual(['All', 'Body', 'Head']))
      expect(renderedSkillIds()).toEqual([
        '9801001',
        '9801002',
        '9801003',
        '9801004',
        '9801005',
        '9801006',
      ])
    },
    TEST_BUDGET_MS,
  )

  it(
    'shows a phase selector with one button per phase',
    async () => {
      await mountEnemy('98020')

      expect(groupButtons('Phase')).toHaveLength(4)
    },
    TEST_BUDGET_MS,
  )
})

describe('stage effects', () => {
  it(
    'shows the keywords the stage grants, without the unit own passives',
    async () => {
      await mountEnemy('98030')

      await waitFor(() => expect(stageEffectKeywords()).toEqual(['KwStage']))
    },
    TEST_BUDGET_MS,
  )

  it(
    'shows no block for a row without granted buffs',
    async () => {
      await mountEnemy('98030')

      selectIn('Story', '4-2 (Lv. 30)')

      await waitFor(() => expect(pressed('Story')).toBe('4-2 (Lv. 30)'))
      expect(
        within(requireSlot('detail-selector')).queryByTestId('battle-stage-effects'),
      ).toBeNull()
    },
    TEST_BUDGET_MS,
  )
})

describe('parts', () => {
  it(
    'shows only the whole HP of a two-part abnormality under All and narrows a part to its status, skills and passive',
    async () => {
      await mountEnemy('98040')

      expect(groupButtons('Part')).toEqual(['All', 'Head', 'Shell'])
      expect(metadata().queryAllByTestId('battle-part-hp')).toHaveLength(0)
      expect(metadata().getAllByTestId('battle-status-block')).toHaveLength(1)
      expect(statCell('HP')).toBe('560')
      expect(statCells(WHOLE_BLANK_CELLS)).toEqual(WHOLE_BLANK_CELLS.map(() => '-'))
      expect(metadata().queryByText('Stagger')).toBeNull()
      expect(metadata().queryByText(/\(x/)).toBeNull()
      expect(renderedPassiveIds()).toEqual(['9804001', '9804002'])

      selectIn('Part', 'Head')

      await waitFor(() => expect(renderedSkillIds()).toEqual(['9804001', '9804002']))
      const blocks = metadata().getAllByTestId('battle-status-block')
      expect(blocks).toHaveLength(1)
      const [head] = blocks
      if (head === undefined) throw new Error('no status block')
      expect(within(head).queryByText('Head')).toBeNull()
      expect(within(head).getByText('330')).toBeDefined()
      expect(within(head).getByText('Resistances')).toBeDefined()
      expect(within(head).getByText('Stagger')).toBeDefined()
      expect(metadata().queryAllByTestId('battle-part-hp')).toHaveLength(0)
      expect(renderedPassiveIds()).toEqual(['9804001'])
    },
    TEST_BUDGET_MS,
  )
})

describe('single-part units', () => {
  it(
    'offers All and the one part and draws its skills at the row level',
    async () => {
      await mountEnemy('98050')

      expect(groupButtons('Part')).toEqual(['All', 'Body'])

      const card = requireSlot('detail-sections').querySelector('[data-skill-id="9805001"]')
      expect(card?.querySelector('[data-slot="skill-level"]')?.textContent).toBe('43')
    },
    TEST_BUDGET_MS,
  )

  it(
    'shows no speed or multiplier for the whole of a one-part abnormality and shows them for its part',
    async () => {
      await mountEnemy('98050')

      expect(statCells(WHOLE_BLANK_CELLS)).toEqual(WHOLE_BLANK_CELLS.map(() => '-'))
      expect(metadata().queryByText(/\(x/)).toBeNull()

      selectIn('Part', 'Body')

      await waitFor(() => expect(statCell('Speed')).toBe('3-6'))
      expect(statCell('Slash')).toBe('Weak(x1.2)')
      expect(statCell('CRIMSON')).toBe('Weak(x1.2)')
      expect(statCell('INDIGO')).toBe('Weak(x1.2)')
    },
    TEST_BUDGET_MS,
  )
})

describe('abnormality whole', () => {
  it(
    'keeps the speed, defense and resistances of a shadow abnormality under All',
    async () => {
      await mountEnemy('98060')

      expect(pressed('Part')).toBe('All')
      expect(statCell('Speed')).toBe('2-5')
      expect(statCell('Defense')).toBe('33 (+3)')
      expect(statCell('Slash')).toBe('Fatal(x2)')
      expect(statCell('INDIGO')).toBe('Endure(x0.75)')
      expect(metadata().queryByText('Stagger')).not.toBeNull()
    },
    TEST_BUDGET_MS,
  )
})

describe('header', () => {
  it(
    'draws the first engagement map behind the sprite',
    async () => {
      await mountEnemy('98001')

      const background = within(requireSlot('detail-header')).getByTestId(
        'battle-detail-background',
      )
      expect(background.getAttribute('src')).toBe(getStageBackgroundPath('MapFirst'))
    },
    TEST_BUDGET_MS,
  )

  it(
    'draws the selected engagement map behind the sprite',
    async () => {
      await mountEnemy('98010')

      const header = within(requireSlot('detail-header'))
      expect(header.getByTestId('battle-detail-background').getAttribute('src')).toBe(
        getStageBackgroundPath('MapOne'),
      )

      selectIn('Story', '4-2 (Lv. 30)')

      await waitFor(
        () =>
          expect(
            within(requireSlot('detail-header'))
              .getByTestId('battle-detail-background')
              .getAttribute('src'),
          ).toBe(getStageBackgroundPath('MapTwo')),
        { timeout: LOAD_WAIT_MS },
      )
    },
    TEST_BUDGET_MS,
  )

  it(
    'shows the hazard plate for a ZAYIN enemy',
    async () => {
      await mountEnemy('98070')

      const plate = within(requireSlot('detail-header')).getByTestId('battle-hazard-plate')
      expect(plate.getAttribute('alt')).toBe('ZAYIN')
      expect(plate.getAttribute('src')).toBe(getHazardPlatePath('ZAYIN'))
      expect(within(requireSlot('detail-header')).queryByTestId('battle-hazard-grade')).toBeNull()
    },
    TEST_BUDGET_MS,
  )

  it(
    'draws a graded TETH enemy on the graded plate with its grade in the plate',
    async () => {
      await mountEnemy('98071')

      const header = within(requireSlot('detail-header'))
      expect(header.getByTestId('battle-hazard-plate').getAttribute('src')).toBe(
        getHazardGradedPlatePath('TETH'),
      )
      const grade = header.getByTestId('battle-hazard-grade')
      expect(grade.textContent).toBe('-03')
      expect(grade.style.color).toBe('#f8c200')
    },
    TEST_BUDGET_MS,
  )

  it(
    'draws the hyphen level-number plate for a HYPHEN enemy',
    async () => {
      await mountEnemy('98072')

      const header = within(requireSlot('detail-header'))
      expect(header.getByTestId('battle-hazard-plate').getAttribute('src')).toBe(
        getLevelNumberHyphenPlatePath(),
      )
      expect(header.queryByTestId('battle-hazard-grade')).toBeNull()
    },
    TEST_BUDGET_MS,
  )

  it(
    'draws the blank plate and the grade for a SUPPLEMENT enemy',
    async () => {
      await mountEnemy('98073')

      const header = within(requireSlot('detail-header'))
      expect(header.getByTestId('battle-hazard-plate').getAttribute('src')).toBe(
        getHazardSupplementPlatePath(),
      )
      expect(header.getByTestId('battle-hazard-grade').textContent).toBe('-01')
    },
    TEST_BUDGET_MS,
  )

  it(
    'draws the hidden plate without a grade for a HIDDEN enemy',
    async () => {
      await mountEnemy('98074')

      const header = within(requireSlot('detail-header'))
      expect(header.getByTestId('battle-hazard-plate').getAttribute('src')).toBe(
        getHazardHiddenPlatePath(),
      )
      expect(header.queryByTestId('battle-hazard-grade')).toBeNull()
    },
    TEST_BUDGET_MS,
  )

  it.each([
    ['98075', 'HE', '#f8c200'],
    ['98076', 'WAW', '#ff9600'],
  ])(
    'shows the graded hazard plate of %s as %s with its grade in %s',
    async (id, classType, color) => {
      await mountEnemy(id)

      const header = within(requireSlot('detail-header'))
      expect(header.getByTestId('battle-hazard-plate').getAttribute('src')).toBe(
        getHazardGradedPlatePath(classType),
      )
      expect(header.getByTestId('battle-hazard-grade').style.color).toBe(color)
    },
    TEST_BUDGET_MS,
  )

  it(
    'draws the page language UNDEF plate for an UNDEF enemy',
    async () => {
      await mountEnemy('98077')

      const plate = within(requireSlot('detail-header')).getByTestId('battle-hazard-plate')
      expect(plate.getAttribute('src')).toBe(getLevelNumberUndefPlatePath('en'))

      await i18n.changeLanguage('KR')

      await waitFor(
        () =>
          expect(
            within(requireSlot('detail-header'))
              .getByTestId('battle-hazard-plate')
              .getAttribute('src'),
          ).toBe(getLevelNumberUndefPlatePath('kr')),
        { timeout: LOAD_WAIT_MS },
      )
    },
    TEST_BUDGET_MS,
  )
})

describe('skills', () => {
  it(
    'shows the flavor of a skill',
    async () => {
      await mountEnemy('98080')

      const card = requireSlot('detail-sections').querySelector<HTMLElement>(
        '[data-skill-id="9808001"]',
      )
      if (card === null) throw new Error('no skill card')
      expect(await within(card).findByTestId('skill-flavor')).toHaveTextContent(
        'A cut through the test.',
      )
    },
    TEST_BUDGET_MS,
  )

  it(
    'reads the battle skill icon and keeps only the frame when the file is missing',
    async () => {
      await mountEnemy('98080')

      const card = requireSlot('detail-sections').querySelector<HTMLElement>(
        '[data-skill-id="9808001"]',
      )
      if (card === null) throw new Error('no skill card')
      const icon = card.querySelector('img.object-cover')
      if (icon === null) throw new Error('no skill icon')
      expect(icon.getAttribute('src')).toBe(getBattleSkillIconPath('9808001'))

      fireEvent.error(icon)

      expect(card.querySelector('img.object-cover')).toBeNull()
      expect(within(card).queryByText('Missing')).toBeNull()
    },
    TEST_BUDGET_MS,
  )

  it(
    'shows the E.G.O skill and passive cards of a unit at its E.G.O level',
    async () => {
      await mountEnemy('98081')

      const section = within(requireSlot('detail-sections'))
        .getAllByRole('region')
        .find((region) => within(region).queryByRole('heading', { level: 2, name: 'E.G.O' }))
      if (section === undefined) throw new Error('no E.G.O section')
      await waitFor(() =>
        expect(
          [...section.querySelectorAll('[data-ego-id]')].map((block) =>
            block.getAttribute('data-ego-id'),
          ),
        ).toEqual(['20101', '20103']),
      )
      expect(
        [...section.querySelectorAll('[data-skill-id]')].map((card) =>
          card.getAttribute('data-skill-id'),
        ),
      ).toEqual(['2010111', '2010311', '2010321'])
      const lockOf = (passiveId: string) =>
        section.querySelector(`[data-passive-id="${passiveId}"]`)?.getAttribute('data-locked')
      expect(lockOf('2010111')).toBe('false')
      expect(lockOf('2010112')).toBeUndefined()
    },
    TEST_BUDGET_MS,
  )
})

describe('battle list cards', () => {
  it(
    'navigate to the detail route of the clicked card',
    async () => {
      const rootRoute = createRootRoute()
      const listRoute = createRoute({
        getParentRoute: () => rootRoute,
        path: '/battle',
        component: BattlePage,
      })
      const detailRoute = createRoute({
        getParentRoute: () => rootRoute,
        path: '/battle/enemy/$id',
        component: (): ReactNode => <div data-testid="enemy-detail-route" />,
      })
      const router = createRouter({
        routeTree: rootRoute.addChildren([listRoute, detailRoute]),
        history: createMemoryHistory({ initialEntries: ['/battle'] }),
        defaultPendingMs: 0,
      })
      render(
        <QueryClientProvider client={createTestQueryClient()}>
          <RouterProvider router={router} />
        </QueryClientProvider>,
      )

      const card = await screen.findByTestId('battle-card-98000', {}, { timeout: LOAD_WAIT_MS })
      fireEvent.click(card)

      expect(await screen.findByTestId('enemy-detail-route')).toBeDefined()
      expect(router.state.location.pathname).toBe('/battle/enemy/98000')
    },
    TEST_BUDGET_MS,
  )
})

describe('restored coverage', () => {
  it(
    'shows no phase selector for a single-phase unit',
    async () => {
      await mountEnemy('98010')

      expect(selectorGroup('Phase')).toBeNull()
    },
    TEST_BUDGET_MS,
  )

  it(
    'renders no Encounters panel on a detail page',
    async () => {
      await mountEnemy('98001')

      expect(metadata().queryByTestId('battle-engagements')).toBeNull()
      expect(metadata().queryByText('Encounters')).toBeNull()
    },
    TEST_BUDGET_MS,
  )
})

describe('sanity', () => {
  it(
    'shows the low-morale effect beside the panic',
    async () => {
      await mountEnemy('98082')

      const lowMorale = await within(requireSlot('detail-sections')).findByText(
        '·Low Morale Effects',
      )
      const block = lowMorale.closest('[data-slot="low-morale-effect"]')
      expect(block?.textContent).toContain('(3 times per turn)')
      expect(within(requireSlot('detail-sections')).getByText('·Panic Effects')).toBeDefined()
    },
    TEST_BUDGET_MS,
  )

  it(
    'shows only the panic description of a panic without a low-morale text, with no labels',
    async () => {
      await mountEnemy('98083')

      const desc = await waitFor(() => requireSlot('panic-desc'))
      await waitFor(() => expect(desc.textContent).toContain('Unobservable'))
      expect(desc.textContent).not.toContain('·')
      expect(desc.querySelector('[data-slot="low-morale-effect"]')).toBeNull()
    },
    TEST_BUDGET_MS,
  )
})

describe('client text styles', () => {
  it(
    'draws the OrangeMark clauses of a passive as mark runs around their keyword chips',
    async () => {
      await mountEnemy('98084')

      selectIn('Phase', 'Phase 2')

      const card = await waitFor(() => {
        const found = requireSlot('detail-sections').querySelector<HTMLElement>(
          '[data-passive-id="9808502"]',
        )
        if (found === null) throw new Error('no passive 9808502')
        return found
      })
      const marks = await waitFor(() => {
        const found = [...card.querySelectorAll<HTMLElement>('.rt-mark')]
        expect(found.length).toBeGreaterThan(1)
        return found
      })
      const [first] = marks
      expect(first?.textContent).toContain('Gain 8')
      expect(first?.querySelector('button')).not.toBeNull()
      expect(card.textContent).not.toContain('<')
    },
    TEST_BUDGET_MS,
  )
})

function headerSprite(): HTMLImageElement {
  return within(requireSlot('detail-header')).getByTestId<HTMLImageElement>(
    'battle-detail-sprite-image',
  )
}

function headerBackground(): string | null {
  return within(requireSlot('detail-header'))
    .getByTestId('battle-detail-background')
    .getAttribute('src')
}

function growthInput(label: string): HTMLInputElement {
  const group = selectorGroup('Growth')
  if (group === null) throw new Error('no growth group')
  return within(group).getByLabelText<HTMLInputElement>(label)
}

function growthInputs(): HTMLInputElement[] {
  const group = selectorGroup('Growth')
  if (group === null) return []
  return within(group).getAllByRole<HTMLInputElement>('spinbutton')
}

function setGrowth(values: readonly number[]) {
  growthInputs().forEach((input, index) => {
    fireEvent.change(input, { target: { value: String(values[index]) } })
  })
}

function skillLevelOf(skillId: string): string | null | undefined {
  return requireSlot('detail-sections').querySelector(
    `[data-skill-id="${skillId}"] [data-slot="skill-level"]`,
  )?.textContent
}

function skillNameOf(skillId: string): string | null | undefined {
  return requireSlot('detail-sections').querySelector(
    `[data-skill-id="${skillId}"] [data-slot="name-plate"]`,
  )?.textContent
}

describe('assistant growth', () => {
  it(
    'shows no growth inputs on the rows of a unit without growth',
    async () => {
      await mountAssistant('499910')

      expect(selectorGroup('Growth')).toBeNull()
      expect(renderedSkillIds()).toEqual(['49991001', '49991002', '49991003', '49991004'])
      expect(skillLevelOf('49991001')).toBe('50')
    },
    TEST_BUDGET_MS,
  )

  it(
    'labels one input 0 to max per track by the track names and opens them at max with the grown kit',
    async () => {
      await mountAssistant('499910', GROWTH_STAGE)

      const inputs = growthInputs()
      expect(inputs).toHaveLength(3)
      for (const input of inputs) {
        expect(input.value).toBe('1000')
        expect(input.min).toBe('0')
        expect(input.max).toBe('1000')
      }
      expect(growthInput('Zhi (智)')).toBe(inputs[0])
      expect(growthInput('Yong (勇)')).toBe(inputs[1])
      expect(growthInput('Ren (仁)')).toBe(inputs[2])
      expect(skillLevelOf('49991501')).toBe('64')
      expect(skillLevelOf('49991503')).toBe('63')
      expect(skillNameOf('49991501')).toBe('Strike II')
      expect(statCell('Defense')).toMatch(/^60\b/)
      expect(renderedSkillIds()).toContain('49991505')
      expect(renderedSkillIds()).not.toContain('49991506')
    },
    TEST_BUDGET_MS,
  )

  it(
    'drops to the base level, level-1 skills, no acquired skill and the base passives at 0/0/0',
    async () => {
      await mountAssistant('499910', GROWTH_UNLOCK_STAGE)

      setGrowth([0, 0, 0])

      await waitFor(() => expect(skillLevelOf('49991501')).toBe('50'))
      expect(statCell('Defense')).toMatch(/^50\b/)
      expect(renderedSkillIds()).not.toContain('49991505')
      expect(renderedSkillIds()).toContain('49991506')
      expect(skillNameOf('49991501')).toBe('Strike I')
      const passives = renderedPassiveIds()
      expect(passives).toContain('49991511')
      expect(passives).toContain('949991501')
      expect(passives).not.toContain('49991512')
    },
    TEST_BUDGET_MS,
  )

  it.each([
    [[500, 500, 0], true],
    [[800, 0, 0], true],
    [[499, 1000, 0], false],
  ] as const)(
    'shows the acquired skill at growth %j: %s',
    async (values, shown) => {
      await mountAssistant('499910', GROWTH_STAGE)

      setGrowth(values)

      await waitFor(() => expect(growthInputs()[0]?.value).toBe(String(values[0])))
      expect(renderedSkillIds().includes('49991505')).toBe(shown)
    },
    TEST_BUDGET_MS,
  )

  it(
    'writes the lesson-grade unlock of a passive at the sync-lock position and none on a passive without one',
    async () => {
      await mountAssistant('499910', GROWTH_STAGE)

      const card = requireSlot('detail-sections').querySelector<HTMLElement>(
        '[data-passive-id="949991501"]',
      )
      if (card === null) throw new Error('no passive 949991501')
      const unlock = await within(card).findByText(/^Unlock: /)
      expect(unlock.textContent).toBe('Unlock: Metaphysics Advanced')
      expect(unlock.getAttribute('data-slot')).toBe('passive-unlock')
      expect(unlock.style.right).toBe('0.4375rem')
      expect(unlock.style.bottom).toBe('0.4375rem')
      expect(
        requireSlot('detail-sections').querySelector(
          '[data-passive-id="49991521"] [data-slot="passive-unlock"]',
        ),
      ).toBeNull()
    },
    TEST_BUDGET_MS,
  )

  it(
    'names the lesson and grade of a passive unlock in KR at 0/0/0, the third input by its KR track name',
    async () => {
      await i18n.changeLanguage('KR')
      await mountAssistant('499910', GROWTH_STAGE)

      const inputs = within(requireSlot('detail-selector')).getAllByRole<HTMLInputElement>(
        'spinbutton',
      )
      expect(within(requireSlot('detail-selector')).getByLabelText('인(仁)')).toBe(inputs[2])
      for (const input of inputs) fireEvent.change(input, { target: { value: '0' } })

      await waitFor(() => expect(inputs[0]?.value).toBe('0'))
      const unlock = requireSlot('detail-sections').querySelector<HTMLElement>(
        '[data-passive-id="949991501"] [data-slot="passive-unlock"]',
      )
      expect(unlock?.textContent).toBe('해금 조건: 형이상학적 탐구 고급')
    },
    TEST_BUDGET_MS,
  )
})

describe('swapped skills', () => {
  it(
    'lists the swap-in skill a row unlocks as an ordinary card',
    async () => {
      await mountEnemy('98086')

      expect(renderedSkillIds()).toContain('9808602')
      const card = requireSlot('detail-sections').querySelector('[data-skill-id="9808602"]')
      expect(card?.querySelector('[data-slot="skill-acquire"]')).toBeNull()
    },
    TEST_BUDGET_MS,
  )

  it(
    'lists the swap-in skill right after the acquired skill, with no acquire line',
    async () => {
      await mountAssistant('499910', GROWTH_UNLOCK_STAGE)

      const skillIds = renderedSkillIds()
      expect(skillIds.indexOf('49991506')).toBe(skillIds.indexOf('49991505') + 1)
      expect(skillIds.indexOf('49991505')).toBeGreaterThan(0)
      const swapped = requireSlot('detail-sections').querySelector('[data-skill-id="49991506"]')
      const acquired = requireSlot('detail-sections').querySelector('[data-skill-id="49991505"]')
      expect(acquired?.querySelector('[data-slot="skill-acquire"]')).not.toBeNull()
      expect(swapped?.querySelector('[data-slot="skill-acquire"]')).toBeNull()
    },
    TEST_BUDGET_MS,
  )
})

function formButtons(name = 'Form'): { label: string; pressed: boolean; disabled: boolean }[] {
  const group = selectorGroup(name)
  if (group === null) return []
  return within(group)
    .getAllByRole<HTMLButtonElement>('button')
    .map((button) => ({
      label: button.textContent ?? '',
      pressed: button.getAttribute('aria-pressed') === 'true',
      disabled: button.disabled,
    }))
}

const FORMS = '499920'

describe('assistant forms', () => {
  it.each([
    [20, 'Base'],
    [21, 'Pink Mary Janes'],
    [22, 'Golden Shroud'],
  ] as const)(
    'locks a row of one form on it: node %i on %s',
    async (node, label) => {
      await mountAssistant(FORMS, storyStage(node))

      expect(formButtons()).toEqual([{ label, pressed: true, disabled: true }])
    },
    TEST_BUDGET_MS,
  )

  it.each([
    [23, ['Base', 'Pink Mary Janes', 'Golden Shroud']],
    [24, ['Base', 'Pink Mary Janes']],
    [25, ['Pink Mary Janes', 'Golden Shroud']],
  ] as const)(
    'enables the forms row node %i can be fought in: %j',
    async (node, labels) => {
      await mountAssistant(FORMS, storyStage(node))

      const buttons = formButtons()
      expect(buttons.map((button) => button.label)).toEqual(labels)
      expect(buttons.every((button) => !button.disabled)).toBe(true)
      expect(buttons[0]?.pressed).toBe(true)
    },
    TEST_BUDGET_MS,
  )

  it(
    'shows no form buttons on a row without forms and draws its unit at its level',
    async () => {
      await mountAssistant(FORMS, storyStage(26))

      expect(selectorGroup('Form')).toBeNull()
      expect(pressed('Story')).toBe('4-26 (Lv. 1)')
      expect(headerSprite().getAttribute('src')).toBe(getBattleSpritePath('assistant', 'cocoon'))
    },
    TEST_BUDGET_MS,
  )

  it(
    'switches the sprite and kit with the form',
    async () => {
      await mountAssistant(FORMS, storyStage(23))

      expect(headerSprite().getAttribute('src')).toBe(getBattleSpritePath('assistant', 'form-base'))

      selectIn('Form', 'Pink Mary Janes')
      await waitFor(() =>
        expect(headerSprite().getAttribute('src')).toBe(
          getBattleSpritePath('assistant', 'form-shoes'),
        ),
      )

      selectIn('Form', 'Golden Shroud')
      await waitFor(() =>
        expect(headerSprite().getAttribute('src')).toBe(
          getBattleSpritePath('assistant', 'form-cape'),
        ),
      )
    },
    TEST_BUDGET_MS,
  )

  it(
    'reads the KR form names',
    async () => {
      await i18n.changeLanguage('KR')
      await mountAssistant(FORMS, storyStage(23))

      await waitFor(() =>
        expect(formButtons('형태').map((button) => button.label)).toEqual([
          '기본',
          '분홍색 메리 제인',
          '황금 수의',
        ]),
      )
    },
    TEST_BUDGET_MS,
  )

  it.each([
    [
      21,
      ['Charge', 'BuffetShoes'],
      [
        ['충전', '3'],
        ['분홍색 메리 제인', ''],
      ],
    ],
    [
      22,
      ['Charge', 'BuffetShoes', 'BuffetGoldenClothes'],
      [
        ['충전', '4'],
        ['분홍색 메리 제인', ''],
        ['황금 수의', ''],
      ],
    ],
  ] as const)(
    'lists the form start buffs of row node %i first in the stage effects: %j',
    async (node, keywordIds, cards) => {
      await i18n.changeLanguage('KR')
      await mountAssistant(FORMS, storyStage(node))

      await waitFor(() =>
        expect(stageEffectKeywords().slice(0, keywordIds.length)).toEqual(keywordIds),
      )
      const block = within(requireSlot('detail-selector')).getByTestId('battle-stage-effects')
      for (const [index, keywordId] of keywordIds.entries()) {
        const card = block.querySelector<HTMLElement>(`[data-keyword-id="${keywordId}"]`)
        const [name, stack] = cards[index] ?? []
        const title = card?.querySelector('.font-semibold')
        expect(title?.textContent).toBe(`${name ?? ''}${stack ?? ''}`)
        expect(card?.querySelector('img')?.getAttribute('src')).toBe(
          getBattleKeywordIconPath(keywordId),
        )
      }
      expect(stageEffectKeywords().filter((keywordId) => keywordId === 'Charge')).toHaveLength(1)
    },
    TEST_BUDGET_MS,
  )

  it.each([20, 26])(
    'lists no form start buff on row node %i',
    async (node) => {
      await mountAssistant(FORMS, storyStage(node))

      expect(stageEffectKeywords()).not.toContain('Charge')
      expect(stageEffectKeywords()).not.toContain('BuffetShoes')
      expect(stageEffectKeywords()).not.toContain('BuffetGoldenClothes')
    },
    TEST_BUDGET_MS,
  )
})

describe('header sprite and map', () => {
  it(
    'places the sprite file of a placed sprite by its measures',
    async () => {
      await mountEnemy('98087')

      const image = headerSprite()
      expect(image.getAttribute('src')).toBe(getBattleSpritePath('enemy', 'placed'))
      expect(image.style.position).toBe('absolute')
      expect(image.style.maxWidth).toBe('none')
      expect(image.classList).not.toContain('object-contain')
    },
    TEST_BUDGET_MS,
  )

  it(
    'switches the sprite with the phase',
    async () => {
      await mountEnemy('98020')

      expect(headerSprite().getAttribute('src')).toBe(getBattleSpritePath('enemy', 'phase1'))
      selectIn('Phase', 'Phase 2')
      await waitFor(() =>
        expect(headerSprite().getAttribute('src')).toBe(getBattleSpritePath('enemy', 'phase2')),
      )
      selectIn('Phase', 'Phase 3')
      await waitFor(() =>
        expect(headerSprite().getAttribute('src')).toBe(getBattleSpritePath('enemy', 'phase3')),
      )
    },
    TEST_BUDGET_MS,
  )

  it(
    'draws the phase map behind the phase that has one and the row map behind the others',
    async () => {
      await mountEnemy('98020')

      expect(headerBackground()).toBe(getStageBackgroundPath('MapRow'))
      selectIn('Phase', 'Phase 2')
      await waitFor(() => expect(headerBackground()).toBe(getStageBackgroundPath('MapSecond')))
    },
    TEST_BUDGET_MS,
  )
})

describe('envy name tag', () => {
  it.each([
    ['EN', 'Peccatulum Invidiae?', 'W Corp. L3 Cleanup Agent'],
    ['KR', '질투 죄종?', 'W사 3등급 정리 요원'],
  ] as const)(
    'titles an envy card in %s by its copied identity with the unit name above',
    async (language, unitLine, title) => {
      await i18n.changeLanguage(language)
      await mountEnemy('98088')

      const header = within(requireSlot('detail-header'))
      expect(await header.findByRole('heading', { level: 1 })).toHaveTextContent(title)
      expect(header.getByTestId('battle-abnormality-line').textContent).toBe(unitLine)
    },
    TEST_BUDGET_MS,
  )
})

describe('panic icon', () => {
  it.each([
    ['assistant', '499930', '7008'],
    ['enemy', '98089', '9999'],
  ] as const)(
    'draws the panic of %s card %s with the %s icon',
    async (family, id, icon) => {
      if (family === 'assistant') await mountAssistant(id)
      else await mountEnemy(id)

      const iconImage = await waitFor(() => requireSlot('panic-icon'))
      expect(iconImage.getAttribute('src')).toBe(getPanicIconPath(icon))
    },
    TEST_BUDGET_MS,
  )
})

describe('linked stage', () => {
  it(
    'opens on the row its stage search names',
    async () => {
      await mountEnemy('98090', storyStage(2))

      expect(pressed('Story')).toBe('4-2 (Lv. 30)')
      expect(renderedSkillIds()).toEqual(['9809101', '9809102'])
    },
    TEST_BUDGET_MS,
  )
})

import { beforeEach, describe, expect, it, vi } from 'vitest'
import { screen, waitFor } from '@testing-library/react'

import i18n from '@/lib/i18n'
import { SkillIdSchema } from '@/shared/gameData'
import { renderWithProviders } from '@/test-utils/renderWithProviders'
import { ENEMY_DETAIL } from '../../../hooks/useBattleDetailData'
import { BattlePhaseSchema } from '../../../schemas/BattleDetailSchemas'
import type { SkillLevelAdders } from '../../../lib/battleGrowth'
import { BattleSkillCard, type BattleTextSource } from '../BattleSkillCard'

const WISDOM = 'ProjectGSTestWisdom'
const COURAGE = 'ProjectGSTestCourage'

vi.mock(import('../../../hooks/useBattleDetailData'), async (importOriginal) => ({
  ...(await importOriginal()),
  useBattleDetailI18n: () => ({
    units: {
      '1000': {
        phases: {
          '1000': {
            skills: {
              '100001': {
                name: '적격',
                descs: [
                  { name: '적격 1형' },
                  { name: '적격 2형 - 파(破)' },
                  { name: '적격 3형' },
                  { name: '적격 4형' },
                  { name: '적격 5형 - 진(進)' },
                ],
              },
              '100002': {
                name: 'Destroy the Sound, Crush Flat the Thought',
                descs: [{ desc: 'Hit.' }],
              },
              '100003': { name: '수회유환', descs: [{ desc: 'Evade.' }] },
              '100004': { name: 'Acquired Skill', descs: [{ desc: 'Strike.' }] },
            },
            conditionNames: { [WISDOM]: 'Zhi (智)', [COURAGE]: 'Yong (勇)' },
          },
        },
      },
    },
  }),
}))

const UNIT_LEVEL = 60
const FULL_GROWTH: SkillLevelAdders = { attack: 7, defense: 4 }
const SOURCE: BattleTextSource = {
  config: ENEMY_DETAIL,
  id: '1000',
  unitId: '1000',
  phaseId: '1000',
}

function rawSkill(
  defType: string,
  skillLevelCorrection: number,
  fields: Record<string, unknown> = {},
) {
  return {
    skillTier: 1,
    skillType: 'NORMAL',
    importanceLevel: 0,
    mpUsage: 0,
    isArea: false,
    levels: [1, 2, 3, 4, 5].map((level) => ({
      level,
      defType,
      attributeType: 'CRIMSON',
      atkType: defType === 'EVADE' ? 'NONE' : 'SLASH',
      defaultValue: 4,
      targetNum: 1,
      skillLevelCorrection,
      coins: [],
      coinString: '',
    })),
    ...fields,
  }
}

const phase = BattlePhaseSchema.parse({
  id: 1000,
  spriteId: '1000',
  hp: { defaultStat: 100, incrementByLevel: 5 },
  battleKeywordList: [],
  skills: {
    '100001': rawSkill('ATTACK', 0),
    '100002': rawSkill('ATTACK', 3),
    '100003': rawSkill('EVADE', 0),
    '100004': rawSkill('ATTACK', 0, {
      acquire: [
        { condition: [{ condition: WISDOM, value: 800 }] },
        {
          condition: [
            { condition: WISDOM, value: 500 },
            { condition: COURAGE, value: 500 },
          ],
        },
      ],
    }),
    '100005': rawSkill('ATTACK', 0),
  },
  passives: {},
  sanity: { hasSanity: false },
})

beforeEach(async () => {
  await i18n.changeLanguage('KR')
})

function renderSkill(
  skillId: string,
  tier: number,
  unitLevel: number,
  skillLevelAdders?: SkillLevelAdders,
) {
  const entry = phase.skills[skillId]
  if (entry === undefined) throw new Error(`no skill ${skillId}`)
  return renderWithProviders(
    <BattleSkillCard
      source={SOURCE}
      imageOwnerId={undefined}
      skillId={SkillIdSchema.parse(skillId)}
      entry={entry}
      tier={tier}
      palette="player"
      importancePosition="unlock"
      unitLevel={unitLevel}
      skillLevelAdders={skillLevelAdders}
    />,
  )
}

function skillLevel(container: HTMLElement): string | null | undefined {
  return container.querySelector('[data-slot="skill-level"]')?.textContent
}

describe('skill level adders', () => {
  it('reads unit level + 7 on an attack skill and + 10 on one with correction 3', () => {
    const strike = renderSkill('100001', 5, UNIT_LEVEL, FULL_GROWTH)
    expect(skillLevel(strike.container)).toBe(String(UNIT_LEVEL + 7))
    strike.unmount()
    const corrected = renderSkill('100002', 5, UNIT_LEVEL, FULL_GROWTH)
    expect(skillLevel(corrected.container)).toBe(String(UNIT_LEVEL + 10))
  })

  it('reads unit level + 4 on an evade skill', () => {
    const { container } = renderSkill('100003', 5, UNIT_LEVEL, FULL_GROWTH)
    expect(skillLevel(container)).toBe(String(UNIT_LEVEL + 4))
  })

  it('reads unit level alone with no adders', () => {
    const { container } = renderSkill('100001', 5, UNIT_LEVEL)
    expect(skillLevel(container)).toBe(String(UNIT_LEVEL))
  })

  it('reads unit level + skill level correction with no adders', () => {
    const { container } = renderSkill('100002', 1, UNIT_LEVEL)
    expect(skillLevel(container)).toBe(String(UNIT_LEVEL + 3))
  })
})

describe('level names', () => {
  it.each([
    ['100001', 2, '적격 2형 - 파(破)'],
    ['100001', 5, '적격 5형 - 진(進)'],
    ['100003', 4, '수회유환'],
    ['100003', 5, '수회유환'],
  ] as const)('titles %s at skill level %i as %s', async (skillId, tier, name) => {
    const { container } = renderSkill(skillId, tier, UNIT_LEVEL)
    expect(await screen.findByText(name)).toBeDefined()
    expect(container.querySelector('[data-slot="name-plate"]')?.textContent).toBe(name)
  })

  it('titles a skill whose descs carry no name by its skill name', async () => {
    const { container } = renderSkill('100002', 1, UNIT_LEVEL)
    expect(await screen.findByText('Destroy the Sound, Crush Flat the Thought')).toBeDefined()
    expect(container.querySelector('[data-slot="name-plate"]')?.textContent).toBe(
      'Destroy the Sound, Crush Flat the Thought',
    )
  })

  it('titles a skill that has no text row blank', async () => {
    const { container } = renderSkill('100005', 1, 1)
    await waitFor(() => {
      expect(container.querySelector('[data-slot="name-plate"]')).not.toBeNull()
    })
    expect(container.querySelector('[data-slot="name-plate"]')?.textContent).toBe('')
    expect(screen.queryByText('100005')).toBeNull()
  })
})

describe('acquire line', () => {
  it.each([
    ['KR', '획득 조건: Zhi (智) 800 또는 Zhi (智) 500, Yong (勇) 500'],
    ['EN', 'Acquired: Zhi (智) 800 or Zhi (智) 500, Yong (勇) 500'],
  ] as const)('shows the %s acquire conditions of an acquired skill', async (language, line) => {
    await i18n.changeLanguage(language)
    renderSkill('100004', 5, UNIT_LEVEL)
    expect(await screen.findByText(line)).toBeDefined()
  })

  it('shows no acquire line on a skill without acquire conditions', async () => {
    const { container } = renderSkill('100001', 5, UNIT_LEVEL)
    expect(await screen.findByText('적격 5형 - 진(進)')).toBeDefined()
    expect(container.querySelector('[data-slot="skill-acquire"]')).toBeNull()
  })
})

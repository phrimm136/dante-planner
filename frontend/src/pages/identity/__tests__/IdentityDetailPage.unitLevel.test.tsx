import { describe, it, expect, beforeEach, vi } from 'vitest'
import { fireEvent, screen, waitFor } from '@testing-library/react'

import i18n from '@/lib/i18n'
import { IDENTITY_LEVEL_CAP } from '@/shared/gameData'
import { mountRoute } from '@/test-utils/mountRoute'
import { IdentityDataSchema, IdentityI18nSchema } from '../schemas/IdentitySchemas'
import IdentityDetailPage from '../IdentityDetailPage'

const LOAD_WAIT_MS = 5000
const TEST_BUDGET_MS = 20000

const IDENTITY_ID = '10199'
const UNCORRECTED_SKILL_ID = '1019901'
const DEFENSE_SKILL_ID = '1019904'
const DEFENSE_CORRECTION = -2

function skillEntry(defType: string, atkType: string, skillLevelCorrection: number) {
  return {
    skillTier: 1,
    skillType: 'SKILL',
    importanceLevel: 0,
    mpUsage: 0,
    isArea: false,
    levels: [
      {
        level: 1,
        defType,
        attributeType: 'AZURE',
        atkType,
        defaultValue: 4,
        targetNum: 1,
        skillLevelCorrection,
        coins: [{ scale: 3, operator: 'ADD', grade: 1, color: 'GOLD', special: false }],
        coinString: 'C',
      },
    ],
  }
}

const SPEC = IdentityDataSchema.parse({
  updatedDate: 20230101,
  skillKeywordList: [],
  battleKeywordList: [],
  panicType: '9999',
  season: 0,
  rank: 1,
  hp: { defaultStat: 70, incrementByLevel: 2.5 },
  defCorrection: 0,
  minSpeedList: [3, 3, 3, 3],
  maxSpeedList: [6, 6, 6, 6],
  unitKeywordList: [],
  staggerList: [],
  ResistInfo: { SLASH: 1, PENETRATE: 1, HIT: 1 },
  mentalConditionInfo: { add: [], min: [] },
  skills: {
    [UNCORRECTED_SKILL_ID]: skillEntry('ATTACK', 'SLASH', 0),
    [DEFENSE_SKILL_ID]: skillEntry('GUARD', 'NONE', DEFENSE_CORRECTION),
  },
  passives: {
    battlePassiveList: [[], [], [], []],
    supportPassiveList: [[], [], [], []],
    conditions: {},
  },
})

const I18N = IdentityI18nSchema.parse({
  name: 'Synthetic Identity',
  skills: {
    [UNCORRECTED_SKILL_ID]: { name: 'Synthetic Slash', descs: [] },
    [DEFENSE_SKILL_ID]: { name: 'Synthetic Guard', descs: [] },
  },
  passives: {},
})

vi.mock(import('../hooks/useIdentityDetailData'), async (importOriginal) => ({
  ...(await importOriginal()),
  useIdentityDetailSpec: () => SPEC,
  useIdentityDetailI18n: () => I18N,
}))

function attackLevel(skillId: string): string | null | undefined {
  return document.querySelector(`[data-skill-id="${skillId}"] [data-slot="skill-level"]`)
    ?.textContent
}

async function mountAndSettle(): Promise<HTMLElement> {
  mountRoute('/identity/$id', `/identity/${IDENTITY_ID}`, IdentityDetailPage)
  await waitFor(() => expect(attackLevel(DEFENSE_SKILL_ID)).toBeDefined(), {
    timeout: LOAD_WAIT_MS,
  })
  return screen.getByRole('slider')
}

beforeEach(async () => {
  await i18n.changeLanguage('EN')
})

describe('identity skill attack level follows the page level', () => {
  it(
    'reads the maximum level plus the correction by default',
    async () => {
      await mountAndSettle()

      expect(attackLevel(UNCORRECTED_SKILL_ID)).toBe(String(IDENTITY_LEVEL_CAP))
      expect(attackLevel(DEFENSE_SKILL_ID)).toBe(String(IDENTITY_LEVEL_CAP + DEFENSE_CORRECTION))
    },
    TEST_BUDGET_MS,
  )

  it(
    'reads 40 plus the correction at level 40',
    async () => {
      const slider = await mountAndSettle()

      fireEvent.keyDown(slider, { key: 'Home' })
      for (let step = 0; step < 3; step++) fireEvent.keyDown(slider, { key: 'PageUp' })
      for (let step = 0; step < 9; step++) fireEvent.keyDown(slider, { key: 'ArrowRight' })

      await waitFor(() => expect(screen.getByText('Lv. 40')).toBeDefined())
      expect(attackLevel(UNCORRECTED_SKILL_ID)).toBe('40')
      expect(attackLevel(DEFENSE_SKILL_ID)).toBe(String(40 + DEFENSE_CORRECTION))
    },
    TEST_BUDGET_MS,
  )

  it(
    'clamps a negative correction to 1 at level 1',
    async () => {
      const slider = await mountAndSettle()

      fireEvent.keyDown(slider, { key: 'Home' })

      await waitFor(() => expect(screen.getByText('Lv. 1')).toBeDefined())
      expect(attackLevel(UNCORRECTED_SKILL_ID)).toBe('1')
      expect(attackLevel(DEFENSE_SKILL_ID)).toBe('1')
    },
    TEST_BUDGET_MS,
  )
})

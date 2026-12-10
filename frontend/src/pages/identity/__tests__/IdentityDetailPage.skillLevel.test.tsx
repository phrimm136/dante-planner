import { describe, it, expect, beforeEach, vi } from 'vitest'
import { fireEvent, screen, waitFor } from '@testing-library/react'

import i18n from '@/lib/i18n'
import { getSkillFramePath, getSkillImagePath, getSkillImagePathFromIconID } from '@/shared/assets'
import { mountRoute } from '@/test-utils/mountRoute'
import { IdentityDataSchema, IdentityI18nSchema } from '../schemas/IdentitySchemas'
import IdentityDetailPage from '../IdentityDetailPage'

const LOAD_WAIT_MS = 5000
const TEST_BUDGET_MS = 20000

const IDENTITY_ID = '10199'
const DEFENSE_SKILL_ID = '1019904'
const DEFENSE_SKILL_TIER = 1
const UPTIE_4_ICON_ID = '1019904_4'

function guardLevel(level: number, attributeType: string, iconID?: string) {
  return {
    level,
    defType: 'GUARD',
    attributeType,
    atkType: 'NONE',
    ...(iconID === undefined ? {} : { iconID }),
    defaultValue: 5,
    targetNum: 1,
    skillLevelCorrection: 0,
    coins: [{ scale: 3, operator: 'ADD', grade: 1, color: 'GOLD', special: false }],
    coinString: 'C',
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
    [DEFENSE_SKILL_ID]: {
      skillTier: DEFENSE_SKILL_TIER,
      skillType: 'SKILL',
      importanceLevel: 0,
      mpUsage: 0,
      isArea: false,
      levels: [guardLevel(1, 'NEUTRAL'), guardLevel(4, 'AZURE', UPTIE_4_ICON_ID)],
    },
  },
  passives: {
    battlePassiveList: [[], [], [], []],
    supportPassiveList: [[], [], [], []],
    conditions: {},
  },
})

const I18N = IdentityI18nSchema.parse({
  name: 'Synthetic Identity',
  skills: { [DEFENSE_SKILL_ID]: { name: 'Synthetic Guard', descs: [] } },
  passives: {},
})

vi.mock(import('../hooks/useIdentityDetailData'), async (importOriginal) => ({
  ...(await importOriginal()),
  useIdentityDetailSpec: () => SPEC,
  useIdentityDetailI18n: () => I18N,
}))

vi.mock(import('@/shared/assets'), async (importOriginal) => ({
  ...(await importOriginal()),
  getSkillImagePath: (identityId: string, skillId: string) =>
    `/skill-image/${identityId}/${skillId}`,
  getSkillImagePathFromIconID: (iconID: string) => `/skill-icon/${iconID}`,
}))

function defenseCardImages(): string[] {
  const card = document.querySelector(`[data-skill-id="${DEFENSE_SKILL_ID}"]`)
  if (card === null) return []
  return [...card.querySelectorAll('img')].map((image) => image.getAttribute('src') ?? '')
}

beforeEach(async () => {
  await i18n.changeLanguage('EN')
})

describe('a defense skill whose attribute and icon change at uptie 4', () => {
  it(
    'shows the uptie-4 attribute and icon at uptie 4, and the base ones at uptie 1',
    async () => {
      const azureFrame = getSkillFramePath('AZURE', DEFENSE_SKILL_TIER)
      const neutralFrame = getSkillFramePath('NEUTRAL', DEFENSE_SKILL_TIER)
      const uptie4Icon = getSkillImagePathFromIconID(UPTIE_4_ICON_ID)
      const baseIcon = getSkillImagePath(IDENTITY_ID, DEFENSE_SKILL_ID)
      expect(new Set([azureFrame, neutralFrame]).size).toBe(2)
      expect(new Set([uptie4Icon, baseIcon]).size).toBe(2)

      mountRoute('/identity/$id', `/identity/${IDENTITY_ID}`, IdentityDetailPage)

      await waitFor(() => expect(defenseCardImages()).toContain(uptie4Icon), {
        timeout: LOAD_WAIT_MS,
      })
      expect(defenseCardImages()).toContain(azureFrame)
      expect(defenseCardImages()).not.toContain(neutralFrame)

      fireEvent.click(screen.getByRole('button', { name: /tier 1/i }))

      await waitFor(() => expect(defenseCardImages()).toContain(neutralFrame))
      expect(defenseCardImages()).not.toContain(azureFrame)
      expect(defenseCardImages()).not.toContain(uptie4Icon)
      expect(defenseCardImages()).toContain(baseIcon)
    },
    TEST_BUDGET_MS,
  )
})

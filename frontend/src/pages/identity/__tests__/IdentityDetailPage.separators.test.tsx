import { describe, it, expect, beforeEach, vi } from 'vitest'
import { waitFor } from '@testing-library/react'

import i18n from '@/lib/i18n'
import { mountRoute } from '@/test-utils/mountRoute'
import { IdentityDataSchema, IdentityI18nSchema } from '../schemas/IdentitySchemas'
import IdentityDetailPage from '../IdentityDetailPage'

const LOAD_WAIT_MS = 10000
const TEST_BUDGET_MS = 30000

const IDENTITY_ID = '10199'
const BATTLE_PASSIVE_ID = '1019901'
const SUPPORT_PASSIVE_ID = '1019921'
const SKILLS = [
  { id: '1019901', tier: 1, defType: 'ATTACK', atkType: 'SLASH', name: 'Synthetic Slash' },
  { id: '1019902', tier: 2, defType: 'ATTACK', atkType: 'PENETRATE', name: 'Synthetic Pierce' },
  { id: '1019903', tier: 3, defType: 'ATTACK', atkType: 'HIT', name: 'Synthetic Blunt' },
  { id: '1019904', tier: 1, defType: 'GUARD', atkType: 'NONE', name: 'Synthetic Guard' },
] as const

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
  skills: Object.fromEntries(
    SKILLS.map((skill) => [
      skill.id,
      {
        skillTier: skill.tier,
        skillType: 'SKILL',
        importanceLevel: 0,
        mpUsage: 0,
        isArea: false,
        levels: [
          {
            level: 1,
            defType: skill.defType,
            attributeType: 'AZURE',
            atkType: skill.atkType,
            defaultValue: 4,
            targetNum: 1,
            skillLevelCorrection: 0,
            coins: [{ scale: 3, operator: 'ADD', grade: 1, color: 'GOLD', special: false }],
            coinString: 'C',
          },
        ],
      },
    ]),
  ),
  passives: {
    battlePassiveList: [
      [BATTLE_PASSIVE_ID],
      [BATTLE_PASSIVE_ID],
      [BATTLE_PASSIVE_ID],
      [BATTLE_PASSIVE_ID],
    ],
    supportPassiveList: [[], [], [SUPPORT_PASSIVE_ID], [SUPPORT_PASSIVE_ID]],
    conditions: {},
  },
})

const I18N = IdentityI18nSchema.parse({
  name: 'Synthetic Identity',
  skills: Object.fromEntries(SKILLS.map((skill) => [skill.id, { name: skill.name, descs: [] }])),
  passives: {
    [BATTLE_PASSIVE_ID]: { name: 'Synthetic Battle Passive', desc: 'Gain 1 Power' },
    [SUPPORT_PASSIVE_ID]: { name: 'Synthetic Support Passive', desc: 'Heal 5 SP' },
  },
})

vi.mock(import('../hooks/useIdentityDetailData'), async (importOriginal) => ({
  ...(await importOriginal()),
  useIdentityDetailSpec: () => SPEC,
  useIdentityDetailI18n: () => I18N,
}))

beforeEach(async () => {
  await i18n.changeLanguage('EN')
})

function requireSlot(name: string): HTMLElement {
  const element = document.querySelector<HTMLElement>(`[data-slot="${name}"]`)
  if (element === null) throw new Error(`no ${name} slot rendered`)
  return element
}

describe('IdentityDetailPage separators', () => {
  it(
    'separates each pair of skills and puts no rule under a section title',
    async () => {
      mountRoute('/identity/$id', `/identity/${IDENTITY_ID}`, IdentityDetailPage)
      await waitFor(
        () =>
          expect(requireSlot('detail-sections').querySelector('[data-skill-id]')).not.toBeNull(),
        { timeout: LOAD_WAIT_MS },
      )

      const sections = requireSlot('detail-sections')
      expect(sections.querySelectorAll('[data-skill-id]')).toHaveLength(SKILLS.length)
      expect(sections.querySelectorAll('[data-slot="skill-separator"]')).toHaveLength(
        SKILLS.length - 1,
      )
      expect(sections.querySelector('.divide-y')).toBeNull()
      for (const title of sections.querySelectorAll('h2')) {
        expect(title.nextElementSibling?.getAttribute('data-slot')).not.toBe('separator')
      }
    },
    TEST_BUDGET_MS,
  )

  it(
    'draws the client name plates on the skills and passives',
    async () => {
      mountRoute('/identity/$id', `/identity/${IDENTITY_ID}`, IdentityDetailPage)
      const sections = await waitFor(
        () => {
          const found = requireSlot('detail-sections')
          expect(
            found.querySelector('[data-skill-id] [data-slot="name-plate"] span'),
          ).not.toBeNull()
          expect(
            found.querySelector('[data-slot="passive-box"] [data-slot="name-plate"] span'),
          ).not.toBeNull()
          return found
        },
        { timeout: LOAD_WAIT_MS },
      )

      const skillPlates = sections.querySelectorAll<HTMLElement>(
        '[data-skill-id] [data-slot="name-plate"]',
      )
      const passivePlates = sections.querySelectorAll<HTMLElement>(
        '[data-slot="passive-box"] [data-slot="name-plate"]',
      )
      expect(skillPlates.length).toBeGreaterThan(0)
      expect(passivePlates.length).toBeGreaterThan(0)
      for (const [plates, height, fontSize] of [
        [skillPlates, '1.5166rem', '0.9844rem'],
        [passivePlates, '1.5912rem', '0.875rem'],
      ] as const) {
        for (const plate of plates) {
          const body = plate.firstElementChild as HTMLElement
          expect(body.style.height).toBe(height)
          expect((body.querySelector('span') as HTMLElement).style.fontSize).toBe(fontSize)
          expect(plate.style.marginBottom).toBe('')
        }
      }
    },
    TEST_BUDGET_MS,
  )
})

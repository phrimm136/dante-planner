import { describe, it, expect, beforeEach, vi } from 'vitest'
import { waitFor } from '@testing-library/react'

import i18n from '@/lib/i18n'
import { mountRoute } from '@/test-utils/mountRoute'
import { EGODataSchema, EGOI18nSchema } from '../schemas/EGOSchemas'
import EGODetailPage from '../EGODetailPage'

const LOAD_WAIT_MS = 10000
const TEST_BUDGET_MS = 30000

const EGO_ID = '20199'
const PASSIVE_ID = '2019911'
const SKILLS = [
  { id: '2019911', skillType: 'EGO_AWAKEN', name: 'Synthetic Awakening' },
  { id: '2019921', skillType: 'EGO_EROSION', name: 'Synthetic Corrosion' },
] as const

const SPEC = EGODataSchema.parse({
  updatedDate: 20230101,
  egoType: 'TETH',
  battleKeywordList: [],
  season: 0,
  attributeResist: { CRIMSON: 1 },
  requirements: { CRIMSON: 1 },
  skills: Object.fromEntries(
    SKILLS.map((skill) => [
      skill.id,
      {
        skillTier: 3,
        skillType: skill.skillType,
        importanceLevel: 0,
        mpUsage: 10,
        isArea: false,
        levels: [
          {
            level: 1,
            defType: 'ATTACK',
            attributeType: 'CRIMSON',
            atkType: 'SLASH',
            defaultValue: 10,
            targetNum: 1,
            skillLevelCorrection: 0,
            coins: [{ scale: 5, operator: 'ADD', grade: 1, color: 'GOLD', special: false }],
            coinString: 'C',
          },
        ],
      },
    ]),
  ),
  passives: { passiveList: [[PASSIVE_ID], [PASSIVE_ID], [PASSIVE_ID], [PASSIVE_ID], [PASSIVE_ID]] },
  maxThreadspin: 5,
})

const I18N = EGOI18nSchema.parse({
  name: 'Synthetic EGO',
  skills: Object.fromEntries(SKILLS.map((skill) => [skill.id, { name: skill.name, descs: [] }])),
  passives: { [PASSIVE_ID]: { name: 'Synthetic Passive', desc: 'Gain 1 Power' } },
})

vi.mock(import('../hooks/useEGODetailData'), async (importOriginal) => ({
  ...(await importOriginal()),
  useEGODetailSpec: () => SPEC,
  useEGODetailI18n: () => I18N,
}))

beforeEach(async () => {
  await i18n.changeLanguage('EN')
})

function requireSlot(name: string): HTMLElement {
  const element = document.querySelector<HTMLElement>(`[data-slot="${name}"]`)
  if (element === null) throw new Error(`no ${name} slot rendered`)
  return element
}

describe('EGODetailPage separators', () => {
  it(
    'separates the awakening and corrosion skills and puts no rule under a section title',
    async () => {
      mountRoute('/ego/$id', `/ego/${EGO_ID}`, EGODetailPage)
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
      mountRoute('/ego/$id', `/ego/${EGO_ID}`, EGODetailPage)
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

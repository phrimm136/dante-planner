import { describe, it, expect, beforeEach, vi } from 'vitest'
import { screen, waitFor, within } from '@testing-library/react'

import i18n from '@/lib/i18n'
import { renderWithProviders } from '@/test-utils/renderWithProviders'
import { ENEMY_DETAIL } from '../../../hooks/useBattleDetailData'
import { BattlePhaseSchema } from '../../../schemas/BattleDetailSchemas'
import { BattleInfoPane, BattlePartLabel } from '../BattleInfoPane'

vi.mock(import('../../../hooks/useBattleDetailData'), async (importOriginal) => ({
  ...(await importOriginal()),
  useBattleDetailI18n: () => ({
    units: { '1000': { phases: { '1000': { parts: { '100002': { name: 'Pearl' } } } } } },
  }),
}))

const rawPart = (id: number, hp: { defaultStat: number; incrementByLevel: number }) => ({
  id,
  partType: 'HEAD',
  hp,
  passives: {},
  skillIds: [],
  passiveIds: [],
  ownerType: 'ABNORMALITY',
})

const phase = BattlePhaseSchema.parse({
  id: 1000,
  spriteId: '1000',
  ownerType: 'ABNORMALITY',
  hp: { defaultStat: 100, incrementByLevel: 5 },
  battleKeywordList: [],
  skills: {},
  passives: {},
  sanity: { hasSanity: false },
  parts: [
    rawPart(100001, { defaultStat: 50, incrementByLevel: 5 }),
    rawPart(100002, { defaultStat: 120, incrementByLevel: 10 }),
  ],
})
const parts = phase.parts ?? []
const pearl = parts.find((each) => each.id === 100002)
if (pearl === undefined) throw new Error('no part 100002')

beforeEach(async () => {
  await i18n.changeLanguage('EN')
})

describe('BattleInfoPane', () => {
  it('draws the status of a selected named part without its name as a title', async () => {
    const source = { config: ENEMY_DETAIL, id: '1000', unitId: '1000' }

    renderWithProviders(
      <>
        <div data-testid="selector-label">
          <BattlePartLabel {...source} phaseId="1000" part={pearl} />
        </div>
        <BattleInfoPane phase={phase} parts={parts} part={pearl} level={40} tier={1} />
      </>,
    )

    await waitFor(() => expect(screen.getByTestId('selector-label').textContent).toBe('Pearl'))
    const block = screen.getByTestId('battle-status-block')
    expect(within(block).getByText('520')).toBeDefined()
    expect(within(block).queryByText('Pearl')).toBeNull()
    expect(within(block).queryByText('Head')).toBeNull()
  })
})

import { beforeEach, describe, expect, it, vi } from 'vitest'
import { screen } from '@testing-library/react'

import i18n from '@/lib/i18n'
import { renderWithProviders } from '@/test-utils/renderWithProviders'
import { ENEMY_DETAIL } from '../../../hooks/useBattleDetailData'
import { BattleEntityI18nSchema, type BattlePhase } from '../../../schemas/BattleDetailSchemas'
import { BattlePassivesPane } from '../BattlePassivesPane'

const NO_TEXTS = BattleEntityI18nSchema.parse({ units: {} })

vi.mock(import('../../../hooks/useBattleDetailData'), async (importOriginal) => ({
  ...(await importOriginal()),
  useBattleDetailI18n: () => NO_TEXTS,
}))

const source = { config: ENEMY_DETAIL, id: '1000', unitId: '1000', phaseId: '1000' }

const phaseWithoutPassives: BattlePhase = {
  id: 1000,
  spriteId: '1000',
  hp: { defaultStat: 1, incrementByLevel: 0 },
  battleKeywordList: [],
  skills: {},
  passives: {},
  sanity: { hasSanity: false },
}

beforeEach(async () => {
  await i18n.changeLanguage('EN')
})

describe('BattlePassivesPane', () => {
  it('insets the empty passive line like the passive info line', async () => {
    renderWithProviders(
      <BattlePassivesPane
        source={source}
        phase={phaseWithoutPassives}
        parts={[]}
        part={undefined}
        tier={1}
        palette="enemy"
      />,
    )

    const placeholder = await screen.findByText('No passives')
    expect(placeholder.style.paddingLeft).toBe('0.5906rem')
    expect(placeholder.style.paddingRight).toBe('0.4375rem')
  })
})

import { beforeEach, describe, expect, it, vi } from 'vitest'
import { screen, waitFor } from '@testing-library/react'

import i18n from '@/lib/i18n'
import { renderWithProviders } from '@/test-utils/renderWithProviders'
import { ENEMY_DETAIL } from '../../../hooks/useBattleDetailData'
import { BattleEntityI18nSchema } from '../../../schemas/BattleDetailSchemas'
import { BattlePassiveCard } from '../BattlePassiveCard'

const PASSIVE_TEXTS = BattleEntityI18nSchema.parse({
  units: {
    '1000': {
      phases: {
        '1000': {
          passives: {
            '100001': {
              name: "Drawing the Moonlit River's Edge",
              desc: 'Use a strong attack pattern every 3 turns',
              flavor: "'... I'm tired of carrying this old blade.'",
            },
          },
        },
      },
    },
  },
})

vi.mock(import('../../../hooks/useBattleDetailData'), async (importOriginal) => ({
  ...(await importOriginal()),
  useBattleDetailI18n: () => PASSIVE_TEXTS,
}))

const source = { config: ENEMY_DETAIL, id: '1000', unitId: '1000', phaseId: '1000' }

beforeEach(async () => {
  await i18n.changeLanguage('EN')
})

describe('BattlePassiveCard', () => {
  it('sets the flavor of a passive at 33 units with 47 above and 35 below', async () => {
    renderWithProviders(
      <BattlePassiveCard
        source={source}
        passiveId="100001"
        isLocked={false}
        importanceLevel={0}
        palette="enemy"
      />,
    )
    const flavor = await screen.findByTestId('passive-flavor')
    expect(flavor.style.fontSize).toBe('0.7219rem')
    expect(flavor.style.marginTop).toBe('0.9224rem')
    expect(flavor.style.marginBottom).toBe('0.6599rem')
    expect(flavor.style.paddingLeft).toBe('0.5906rem')
    expect(flavor.style.paddingRight).toBe('0.4375rem')
    expect(flavor.classList).not.toContain('text-sm')
    expect(flavor.classList).not.toContain('pt-1')
  })

  it('draws the name of a passive on the passive plate', async () => {
    const { container } = renderWithProviders(
      <BattlePassiveCard
        source={source}
        passiveId="100001"
        isLocked={false}
        importanceLevel={0}
        palette="enemy"
      />,
    )
    const plate = await waitFor(() => {
      const found = container.querySelector<HTMLElement>('[data-slot="name-plate"] > div')
      if (found === null) throw new Error('no name plate')
      return found
    })
    expect(plate.style.height).toBe('1.5912rem')
    expect(plate.style.paddingLeft).toBe('0.6563rem')
    expect(plate.style.paddingRight).toBe('2.1875rem')
    expect(plate.querySelector('span')?.style.fontSize).toBe('0.875rem')
  })
})

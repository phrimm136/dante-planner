import { describe, it, expect, beforeEach, vi } from 'vitest'
import { fireEvent, screen } from '@testing-library/react'

import i18n from '@/lib/i18n'
import { getBattleListImagePath } from '@/shared/assets'
import { renderWithProviders } from '@/test-utils/renderWithProviders'
import type { BattleCase } from '../../lib/battleVocabulary'
import { BATTLE_GEOMETRY } from '../../lib/cardLayout'
import { BattleNameListSchema } from '../../schemas/BattleSpecSchemas'
import { BattleCard } from '../BattleCard'

const NAMES = BattleNameListSchema.parse({
  '1000': { name: 'Zilu', aliases: [] },
  '1001': {
    name: 'Muddled Heishou of the Corpse Palanquin',
    byCase: { story: 'Jia Mu' },
    aliases: [],
  },
  '1099': {
    name: '질투 죄종?',
    byCase: { refractionRailway: '굴절된 질투 죄종?', mirrorDungeon: '굴절된 질투 죄종?' },
    aliases: [],
  },
})

vi.mock(import('@/shared/entityCatalog'), async (importOriginal) => ({
  ...(await importOriginal()),
  useEntityListI18n: <TI18n,>() => NAMES as TI18n,
}))

vi.mock(import('../../hooks/useBattleCardNames'), async (importOriginal) => ({
  ...(await importOriginal()),
  useBattleEventTitle: () => () => undefined,
}))

beforeEach(async () => {
  await i18n.changeLanguage('EN')
})

function renderCard(
  id: string,
  {
    hover = true,
    mode = 'story' as BattleCase,
    identityTitle = undefined as string | undefined,
  } = {},
) {
  renderWithProviders(
    <BattleCard
      family="enemy"
      id={id}
      mode={mode}
      identityTitle={identityTitle}
      enableHoverHighlight={hover}
    />,
  )
}

function spriteImage(): HTMLImageElement {
  const img = screen.getByTestId('battle-card-sprite').querySelector('img')
  if (img === null) throw new Error('no sprite image')
  return img
}

describe('BattleCard', () => {
  it('declares a box whose longer side is 256 px', () => {
    const { widthPx, heightPx } = BATTLE_GEOMETRY.size
    expect(Math.max(widthPx, heightPx)).toBe(256)
    expect(BATTLE_GEOMETRY.mobileScale).toBeGreaterThan(0)
  })

  it('covers its box with the list image of its card', () => {
    renderCard('1000')

    expect(spriteImage().getAttribute('src')).toBe(getBattleListImagePath('enemy', '1000'))
    expect(spriteImage()).toHaveClass('h-full', 'w-full', 'object-cover')
    expect(spriteImage().getAttribute('style')).toBeNull()
    expect(screen.getByTestId('battle-card-sprite')).toHaveClass('overflow-hidden')
  })

  it('draws the name below the image, per mode where the mode names it differently', async () => {
    renderCard('1001', { mode: 'story' })

    const sprite = screen.getByTestId('battle-card-sprite')
    const name = screen.getByTestId('battle-card-name')
    expect(sprite.compareDocumentPosition(name) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
    expect(await screen.findByText('Jia Mu')).toBeInTheDocument()
  })

  it('draws the group name in a mode without its own name', async () => {
    renderCard('1001', { mode: 'refractionRailway' })

    expect(await screen.findByText('Muddled Heishou of the Corpse Palanquin')).toBeInTheDocument()
  })

  it.each([
    ['story', '질투 죄종? - W사 3등급 정리 요원'],
    ['refractionRailway', '굴절된 질투 죄종? - W사 3등급 정리 요원'],
    ['mirrorDungeon', '굴절된 질투 죄종? - W사 3등급 정리 요원'],
  ] as const)(
    'names an envy card by unit and copied identity on one line in %s',
    async (mode, text) => {
      renderCard('1099', { mode, identityTitle: 'W사 3등급\n정리 요원' })

      expect(await screen.findByText(text)).toBeInTheDocument()
    },
  )

  it('carries the abEvent hover highlight only when enabled', () => {
    renderCard('1000')
    expect(screen.getByTestId('battle-card-sprite')).toHaveClass('selectable')
  })

  it('omits the hover highlight by default', () => {
    renderCard('1000', { hover: false })
    expect(screen.getByTestId('battle-card-sprite')).not.toHaveClass('selectable')
  })

  it('shows the card id in place of a list image that fails to load', () => {
    renderCard('1000')

    fireEvent.error(spriteImage())

    expect(screen.getByTestId('battle-card-sprite')).toHaveTextContent('1000')
    expect(screen.getByTestId('battle-card-sprite').querySelector('img')).toBeNull()
  })
})

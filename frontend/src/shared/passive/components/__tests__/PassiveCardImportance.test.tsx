import { describe, expect, it, vi } from 'vitest'
import { render } from '@testing-library/react'

import importanceColorCode from '@static/data/color/importanceColorCode.json'
import { FontAdvanceTableSchema } from '@/shared/cardLayout'
import { NamePlate, type NamePlateImportance } from '@/shared/gameText'

import { EGOPassiveCard } from '../EGOPassiveCard'
import { IdentityPassiveCard } from '../IdentityPassiveCard'

const slots = {
  renderName: (importance: NamePlateImportance) => (
    <NamePlate kind="passive" name="Name" importance={importance} />
  ),
  descSlot: <span>Desc</span>,
  flavorSlot: null,
}

const NAME_TABLE = FontAdvanceTableSchema.parse({
  face: 'Test SDF',
  source: 'test.json',
  ascender: 0.9,
  descender: 0.3,
  capLine: 0.7,
  lineHeight: 1.4,
  normalSpacingOffset: 0,
  averageAdvance: 0.5,
  advances: {},
  inkTop: [],
  inkBottom: [],
  fallbacks: [],
})

vi.mock('@/shared/cardLayout', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/shared/cardLayout')>()),
  useFontAdvances: () => NAME_TABLE,
}))

const slot = (container: HTMLElement, name: string): HTMLElement | null =>
  container.querySelector<HTMLElement>(`[data-slot="${name}"]`)

describe('passive card importance', () => {
  it('tints only the name banner of an assistant level 3 passive in the player palette', () => {
    const { container } = render(
      <IdentityPassiveCard {...slots} isLocked={false} importanceLevel={3} palette="player" />,
    )
    const card = container.firstElementChild as HTMLElement
    const banner = slot(container, 'importance-banner')
    expect(slot(container, 'importance-decoration')?.dataset.importanceVariant).toBe('passive')
    expect(banner?.style.getPropertyValue('--name-body')).toBe(
      importanceColorCode.player['3'].passivePanel,
    )
    expect(banner?.style.getPropertyValue('--name-text')).toBe(
      importanceColorCode.player['3'].passiveName,
    )
    expect(banner?.textContent).toBe('Name')
    expect(card.style.backgroundColor).toBe('')
    expect(card.style.getPropertyValue('--name-body')).toBe('')
    expect(card.style.getPropertyValue('--name-text')).toBe('')
    expect(card.style.paddingBlock).toBe('0.875rem')
    expect(card.style.marginBlock).toBe('-0.875rem')
    expect([undefined, '']).toContain(card.style.paddingInline)
    expect([undefined, '']).toContain(card.style.marginInline)
  })

  it('uses the enemy palette for an enemy passive', () => {
    const { container } = render(
      <EGOPassiveCard {...slots} isLocked={false} importanceLevel={3} palette="enemy" />,
    )
    const banner = slot(container, 'importance-banner')
    expect(banner?.style.getPropertyValue('--name-body')).toBe(
      importanceColorCode.enemy['3'].passivePanel,
    )
    expect(banner?.style.getPropertyValue('--name-text')).toBe(
      importanceColorCode.enemy['3'].passiveName,
    )
  })

  it.each([
    ['identity', IdentityPassiveCard],
    ['E.G.O', EGOPassiveCard],
  ] as const)('draws a decorated %s passive content above its decoration', (_name, Card) => {
    const { container } = render(
      <Card {...slots} isLocked={false} importanceLevel={3} palette="player" />,
    )
    const card = container.firstElementChild as HTMLElement
    expect(card.classList).toContain('isolate')
    expect(slot(container, 'importance-decoration')?.classList).toContain('-z-10')
  })

  it.each([
    ['identity', IdentityPassiveCard],
    ['E.G.O', EGOPassiveCard],
  ] as const)('leaves a level 0 %s passive undecorated', (_name, Card) => {
    const { container } = render(
      <Card {...slots} isLocked={false} importanceLevel={0} palette="player" />,
    )
    expect(slot(container, 'importance-decoration')).toBeNull()
    expect(slot(container, 'importance-banner')).toBeNull()
    expect(container.querySelector('.isolate')).toBeNull()
  })
})

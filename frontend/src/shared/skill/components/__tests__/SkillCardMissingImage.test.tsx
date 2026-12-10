import { describe, expect, it } from 'vitest'
import { fireEvent, render, screen } from '@testing-library/react'

import { SkillEntrySchema } from '@/shared/gameData'
import { toSkillCardData } from '../../lib/skillLevel'
import { SkillCard } from '../SkillCard'

const entry = SkillEntrySchema.parse({
  skillTier: 3,
  skillType: 'SKILL',
  importanceLevel: 0,
  mpUsage: 0,
  isArea: false,
  levels: [
    {
      level: 1,
      defType: 'ATTACK',
      attributeType: 'AZURE',
      atkType: 'HIT',
      defaultValue: 12,
      targetNum: 1,
      skillLevelCorrection: 0,
      coins: [{ scale: 8, operator: 'ADD', grade: 1, color: 'GOLD', special: false }],
      coinString: 'C',
    },
  ],
})
const [level] = entry.levels
const IMAGE = '/images/battleSkill/absent.webp'

function renderCard(missingImage?: 'placeholder' | 'frame') {
  return render(
    <SkillCard
      skillId="133907"
      skillData={toSkillCardData(entry, level)}
      coins={level.coins}
      skillImagePath={IMAGE}
      skillTier={entry.skillTier}
      nameSlot={<span>Name</span>}
      descriptionSlot={<span>Desc</span>}
      unitLevel={60}
      importanceLevel={0}
      palette="enemy"
      {...(missingImage !== undefined && { missingImage })}
    />,
  )
}

function skillImage(container: HTMLElement): HTMLImageElement {
  const image = container.querySelector<HTMLImageElement>(`img[src="${IMAGE}"]`)
  if (image === null) throw new Error('no skill image')
  return image
}

describe('SkillCard with a skill image that fails to load', () => {
  it('shows the missing placeholder by default', () => {
    const { container } = renderCard()
    fireEvent.error(skillImage(container))

    expect(screen.getByText('Missing')).toBeInTheDocument()
  })

  it('keeps only the frame when asked to', () => {
    const { container } = renderCard('frame')
    fireEvent.error(skillImage(container))

    expect(container.querySelector(`img[src="${IMAGE}"]`)).toBeNull()
    expect(screen.queryByText('Missing')).toBeNull()
  })
})

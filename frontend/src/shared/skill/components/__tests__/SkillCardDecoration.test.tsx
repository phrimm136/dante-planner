import { use } from 'react'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest'
import { act, render } from '@testing-library/react'

import i18n from '@/lib/i18n'
import { getCoinSpritePath, getImportanceIconPath } from '@/shared/assets'
import { SkillEntrySchema, SkillIdSchema } from '@/shared/gameData'
import { toSkillCardData } from '../../lib/skillLevel'
import { IdentitySkillCard } from '../IdentitySkillCard'
import { SkillCard } from '../SkillCard'
import { SkillList } from '../SkillList'

function renderCard(importanceLevel: number, isLocked = false) {
  return render(
    <IdentitySkillCard
      identityId="1339"
      skillId={skillId}
      entry={entry}
      level={entry.levels[0]}
      renderName={() => <span>Name</span>}
      descriptionSlot={<span>Desc</span>}
      unitLevel={60}
      importanceLevel={importanceLevel}
      palette="enemy"
      isLocked={isLocked}
    />,
  )
}

function slot(container: HTMLElement, name: string): HTMLElement {
  const element = container.querySelector<HTMLElement>(`[data-slot="${name}"]`)
  if (element === null) throw new Error(`no ${name}`)
  return element
}

function card(container: HTMLElement): HTMLElement {
  const element = container.querySelector<HTMLElement>('[data-skill-id]')
  if (element === null) throw new Error('no card')
  return element
}

const globalsCss = readFileSync(
  resolve(import.meta.dirname, '../../../../styles/globals.css'),
  'utf8',
)

const entry = SkillEntrySchema.parse({
  skillTier: 3,
  skillType: 'SKILL',
  importanceLevel: 2,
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
      coins: [
        { scale: 8, operator: 'ADD', grade: 1, color: 'GREEN', special: false },
        { scale: 8, operator: 'ADD', grade: 1, color: 'GREEN', special: false },
      ],
      coinString: 'CC',
    },
  ],
})
const skillId = SkillIdSchema.parse('133907')

describe('skill core decoration', () => {
  it('passes the level coins and the importance level through the core', () => {
    const { container } = render(
      <IdentitySkillCard
        identityId="1339"
        skillId={skillId}
        entry={entry}
        level={entry.levels[0]}
        renderName={() => <span>Name</span>}
        descriptionSlot={<span>Desc</span>}
        unitLevel={60}
        importanceLevel={entry.importanceLevel}
        palette="enemy"
      />,
    )
    const green = getCoinSpritePath('GREEN')
    const coinSources = Array.from(container.querySelectorAll('img'))
      .map((img) => img.getAttribute('src'))
      .filter((src) => src === green)
    expect(coinSources).toEqual([green, green])

    expect(
      container.querySelector('[data-slot="importance-icon-image"]')?.getAttribute('src'),
    ).toBe(getImportanceIconPath('enemy', '2'))
    expect(container.querySelector('[data-slot="importance-glow"]')).not.toBeNull()
  })

  it('renders the undecorated layout at importance 0', () => {
    const { container } = render(
      <IdentitySkillCard
        identityId="1339"
        skillId={skillId}
        entry={entry}
        level={entry.levels[0]}
        renderName={() => <span>Name</span>}
        descriptionSlot={<span>Desc</span>}
        unitLevel={60}
        importanceLevel={0}
        palette="enemy"
      />,
    )
    expect(container.querySelector('[data-slot="importance-decoration"]')).toBeNull()
    expect(container.firstElementChild?.getAttribute('data-skill-id')).toBe('133907')
    expect(container.firstElementChild?.classList.contains('@container')).toBe(true)
  })

  it('places an identity skill triangle at the unlock position, 86 units in', () => {
    const { container } = renderCard(2)
    expect(
      slot(container, 'importance-decoration').style.getPropertyValue('--importance-icon-right'),
    ).toBe('1.8813rem')
  })
})

describe('skill card frame', () => {
  it('pads the card 15 units above a 270-unit relative upper block', () => {
    const { container } = renderCard(0)
    expect(card(container).style.paddingTop).toBe('0.3281rem')
    const upper = slot(container, 'skill-upper')
    expect(upper.style.height).toBe('5.9063rem')
    expect(upper.classList.contains('relative')).toBe(true)
  })

  it('places the coin row at (271.19, 14.3)', () => {
    const { container } = renderCard(0)
    const coins = slot(container, 'skill-coins')
    expect(coins.style.left).toBe('5.9323rem')
    expect(coins.style.top).toBe('0.3128rem')
    const row = coins.firstElementChild as HTMLElement
    expect(row.style.getPropertyValue('--coin-width')).toBe('1.4219rem')
    expect(row.style.getPropertyValue('--coin-gap')).toBe('-0.2188rem')
  })

  it('keeps the name area 100 units clear of the right edge', () => {
    const { container } = renderCard(0)
    const area = slot(container, 'skill-name-area')
    expect(area.style.left).toBe('5.985rem')
    expect(area.style.top).toBe('1.6764rem')
    expect(area.style.right).toBe('2.1875rem')
    expect(area.textContent).toBe('Name')
  })

  it('places the level icon and number', () => {
    const { container } = renderCard(0)
    const icon = slot(container, 'skill-level-icon')
    expect(icon.style.left).toBe('6.0747rem')
    expect(icon.style.top).toBe('3.2813rem')
    expect(icon.style.width).toBe('1.666rem')
    expect(icon.style.height).toBe('1.8878rem')
    const level = slot(container, 'skill-level')
    expect(level.style.left).toBe('7.9778rem')
    expect(level.style.top).toBe('4.2rem')
    expect(level.style.transform).toBe('translateY(-50%)')
    expect(level.style.fontSize).toBe('1.6406rem')
    expect(level.style.maxWidth).toBe('1.8327rem')
  })

  it('places the attack-weight label and count', () => {
    const { container } = renderCard(0)
    const label = slot(container, 'skill-target-label')
    expect(label.style.left).toBe('9.9663rem')
    expect(label.style.top).toBe('3.8084rem')
    expect(label.style.width).toBe('3.9602rem')
    expect(label.style.height).toBe('0.8313rem')
    expect(label.style.fontSize).toBe('0.7219rem')
    const count = slot(container, 'skill-target-count')
    expect(count.style.left).toBe('14.0845rem')
    expect(count.style.top).toBe('4.1956rem')
    expect(count.style.transform).toBe('translateY(-50%)')
  })

  it('insets the lower block 30 units on each side', () => {
    const { container } = renderCard(0)
    const lower = slot(container, 'skill-lower')
    expect(lower.style.paddingInline).toBe('0.6563rem')
    expect(lower.textContent).toBe('Desc')
  })

  it.each([
    [0, '0.3281rem'],
    [2, '0.9844rem'],
  ])('pads the card bottom at importance %i by %s', (level, paddingBottom) => {
    const { container } = renderCard(level)
    expect(card(container).style.paddingBottom).toBe(paddingBottom)
  })

  it('draws the lock at R 49 / B 83, 250 × 355, alpha .275, below the content', () => {
    const { container } = renderCard(0, true)
    const lock = slot(container, 'skill-lock')
    expect(lock.style.right).toBe('1.0719rem')
    expect(lock.style.bottom).toBe('1.8156rem')
    expect(lock.style.width).toBe('5.4688rem')
    expect(lock.style.height).toBe('7.7656rem')
    expect(lock.style.opacity).toBe('0.275')
    expect(lock.classList.contains('-z-10')).toBe(true)
    expect(lock.classList.contains('object-contain')).toBe(true)
  })

  it('draws the importance decoration below the card content in an isolated wrapper', () => {
    const { container } = renderCard(2)
    const wrapper = card(container).parentElement as HTMLElement
    expect(wrapper.classList.contains('isolate')).toBe(true)
    expect(slot(container, 'importance-decoration').classList.contains('-z-10')).toBe(true)
  })
})

const PENDING = new Promise<never>(() => undefined)

function SuspendedName(): never {
  return use(PENDING)
}

function renderCore(nameSlot: React.ReactNode, sanityCost?: number) {
  const [level] = entry.levels
  return render(
    <SkillCard
      skillId="133907"
      skillData={toSkillCardData(entry, level)}
      coins={level.coins}
      skillImagePath={undefined}
      skillTier={entry.skillTier}
      nameSlot={nameSlot}
      descriptionSlot={<span>Desc</span>}
      unitLevel={60}
      importanceLevel={0}
      palette="enemy"
      {...(sanityCost !== undefined && { sanityCost })}
    />,
  )
}

describe('skill card upper block slots', () => {
  it('draws the loading plate with the skill name plate geometry', () => {
    const { container } = renderCore(<SuspendedName />)
    const area = slot(container, 'skill-name-area')
    const body = area.firstElementChild?.firstElementChild?.firstElementChild as HTMLElement
    expect(body.style.height).toBe('1.5166rem')
    expect(body.style.fontSize).toBe('0.9844rem')
    expect(body.style.paddingLeft).toBe('0.4375rem')
    expect(body.style.paddingRight).toBe('1.0938rem')
    expect(body.style.paddingBottom).toBe('0.2188rem')
  })

  it('puts an E.G.O sanity cost under the attack-weight label', () => {
    const { container } = renderCore(<span>Name</span>, 12)
    const cost = slot(container, 'skill-sanity-cost')
    expect(cost.parentElement?.getAttribute('data-slot')).toBe('skill-upper')
    expect(cost.style.left).toBe('9.9663rem')
    expect(cost.style.top).toBe('4.6397rem')
    expect(cost.style.fontSize).toBe('0.7219rem')
    expect(cost.textContent).toContain('12')
  })

  it('draws no sanity cost without one', () => {
    const { container } = renderCore(<span>Name</span>)
    expect(container.querySelector('[data-slot="skill-sanity-cost"]')).toBeNull()
  })
})

describe('skill pane edges', () => {
  const skillPaneRules = globalsCss.match(/\.importance-skill-pane[^{]*\{[^}]*\}/g) ?? []
  let sheet: HTMLStyleElement
  beforeAll(() => {
    sheet = document.createElement('style')
    sheet.textContent = skillPaneRules.join('\n')
    document.head.append(sheet)
  })
  afterAll(() => sheet.remove())

  function renderPane(levels: readonly number[]) {
    const skills = levels.map((level, index) => ({
      id: SkillIdSchema.parse(`13390${String(index + 1)}`),
      level,
      isLocked: index === 1,
    }))
    const { container } = render(
      <SkillList
        skills={skills}
        renderSkill={({ level, isLocked }) => (
          <IdentitySkillCard
            identityId="1339"
            skillId={skillId}
            entry={entry}
            level={entry.levels[0]}
            renderName={() => <span>Name</span>}
            descriptionSlot={<span>Desc</span>}
            unitLevel={60}
            importanceLevel={level}
            palette="enemy"
            isLocked={isLocked}
          />
        )}
      />,
    )
    const pane = container.firstElementChild as HTMLElement
    const layouts = [...pane.querySelectorAll<HTMLElement>('[data-skill-id]')]
    return { pane, layouts, boxes: layouts.map((layout) => layout.parentElement as HTMLElement) }
  }

  const EDGE_PX = '5.2496px'

  const margins = (element: HTMLElement) => {
    const style = getComputedStyle(element)
    return [style.marginTop, style.marginBottom]
  }

  it('ships a first-child and a last-child rule for the skill pane', () => {
    expect(skillPaneRules).toHaveLength(2)
  })

  it('sets decorated edge skills 15 units inside the pane and leaves a decorated middle skill alone', () => {
    const { pane, boxes } = renderPane([2, 2, 2])
    expect(pane.classList).toContain('importance-skill-pane')
    expect(pane.style.getPropertyValue('--importance-pane-edge')).toBe('0.3281rem')
    const [first, middle, last] = boxes
    for (const box of boxes) {
      expect(box.hasAttribute('data-importance-box')).toBe(true)
      expect(box.style.cssText).toBe('')
    }
    expect(margins(first as HTMLElement)).toEqual([EDGE_PX, ''])
    expect(margins(middle as HTMLElement)).toEqual(['', ''])
    expect(margins(last as HTMLElement)).toEqual(['', EDGE_PX])
  })

  it('sets both ends of a lone decorated skill 15 units inside the pane', () => {
    const { boxes } = renderPane([2])
    expect(margins(boxes[0] as HTMLElement)).toEqual([EDGE_PX, EDGE_PX])
  })

  it('leaves an undecorated edge skill 15 units from each pane edge through its own padding', () => {
    const { pane, layouts } = renderPane([0, 0])
    for (const layout of layouts) {
      expect(layout.parentElement?.hasAttribute('data-importance-box')).toBe(false)
    }
    expect(margins(layouts[0] as HTMLElement)).toEqual(['', ''])
    expect(layouts[0]?.style.paddingTop).toBe('0.3281rem')
    expect(layouts.at(-1)?.style.paddingBottom).toBe('0.3281rem')
    expect(pane.style.paddingTop).toBe('')
    expect(pane.style.paddingBottom).toBe('')
  })
})

describe('attack-weight label Geo shift', () => {
  const startLanguage = i18n.language

  afterEach(async () => {
    await act(() => i18n.changeLanguage(startLanguage))
  })

  it.each([
    ['KR', 'translateY(0.07em)'],
    ['EN', 'translateY(-0.0952em)'],
    ['JP', 'translateY(0.0153em)'],
    ['CN', 'translateY(0em)'],
  ])('moves the %s label by its glyph-box offset', async (language, transform) => {
    await act(() => i18n.changeLanguage(language))
    const { container } = renderCard(0)
    expect(slot(container, 'skill-target-label').style.transform).toBe(transform)
  })
})

describe('skill card text rendering', () => {
  it('marks the card root as game text, decorated or not', () => {
    for (const level of [0, entry.importanceLevel]) {
      const { container, unmount } = renderCard(level)
      expect(card(container)).toHaveClass('game-text')
      unmount()
    }
  })

  it('draws game text at the advances the tables measure', () => {
    expect(globalsCss).toMatch(/\.game-text\s*\{\s*text-rendering:\s*geometricPrecision;\s*\}/)
  })
})

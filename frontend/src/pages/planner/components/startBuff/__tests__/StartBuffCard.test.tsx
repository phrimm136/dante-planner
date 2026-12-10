import { describe, it, expect, vi, afterEach } from 'vitest'
import userEvent from '@testing-library/user-event'
import { render, screen, fireEvent, within } from '@testing-library/react'
import type { ReactNode } from 'react'

import { FontAdvanceTableSchema } from '@/shared/cardLayout'
import { StartBuffDataListSchema, type EnhancementLevel } from '@/shared/gameText'
import { StartBuffCardLayoutSchema } from '../../../schemas/StartBuffCardSchemas'
import { startBuffSlotSize } from '../../../lib/startBuffCardLayout'
import { toStartBuffs, getBaseBuffs } from '../../../lib/startBuffs'
import { getStartBuffSpritePath } from '@/shared/assets'
import { StartBuffCard } from '../StartBuffCard'
import { SeededPlannerStore } from '../../../stores/__tests__/plannerStoreHarness'

const UNIFORM_TABLE = FontAdvanceTableSchema.parse({
  face: 'uniform',
  source: 'test',
  ascender: 0.8,
  descender: 0.2,
  capLine: 0.7,
  lineHeight: 1,
  normalSpacingOffset: 0,
  averageAdvance: 1,
  advances: {},
  inkTop: [],
  inkBottom: [],
  fallbacks: [],
})

const textTables = vi.hoisted(() => ({ pending: null as Promise<never> | null }))

vi.mock('@/shared/cardLayout', async (importOriginal) => {
  const { use } = await import('react')
  return {
    ...(await importOriginal<typeof import('@/shared/cardLayout')>()),
    useFontAdvances: () => {
      if (textTables.pending !== null) use(textTables.pending)
      return UNIFORM_TABLE
    },
  }
})

vi.mock('@/shared/assets', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/shared/assets')>()),
  getStartBuffSpritePath: (version: number, file: string) =>
    `/sprites/md${String(version)}/${file}`,
}))

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key, i18n: { language: 'KR' } }),
  initReactI18next: { type: '3rdParty', init: () => {} },
}))

function InSeason({ children }: { children: ReactNode }) {
  return <SeededPlannerStore mdVersion={7}>{children}</SeededPlannerStore>
}

const TEXT = {
  faces: { KR: 'uniform' },
  fontSize: 30,
  autoSize: null,
  characterSpacing: 0,
  wordSpacing: 0,
  lineSpacing: 0,
  hAlign: 'left',
  vAlign: 'top',
  color: '#e2d5d5',
  wordWrap: true,
} as const

function sprite(file: string) {
  return { file, slice: null, pixelsPerUnit: 100, preserveAspect: false }
}

function sliced(file: string) {
  return {
    file,
    slice: { left: 10, bottom: 10, right: 10, top: 10 },
    pixelsPerUnit: 100,
    preserveAspect: false,
  }
}

const CARD = StartBuffCardLayoutSchema.parse({
  prefab: 'TestCard',
  root: { w: 500, h: 600 },
  canvas: { x: 0, y: 0, w: 500, h: 600 },
  elements: [
    {
      role: 'pane',
      path: 'Pane',
      rect: { x: 0, y: 0, w: 500, h: 600 },
      shownWhen: 'always',
      image: sprite('pane.webp'),
    },
    {
      role: 'buffIcon',
      path: 'Icon',
      rect: { x: 20, y: 20, w: 100, h: 100 },
      shownWhen: 'always',
      image: {
        file: null,
        filePattern: 'icon-{baseId}.webp',
        slice: null,
        pixelsPerUnit: null,
        preserveAspect: false,
      },
    },
    {
      role: 'name',
      path: 'Name',
      rect: { x: 130, y: 40, w: 300, h: 50 },
      shownWhen: 'always',
      text: { ...TEXT, hAlign: 'center', vAlign: 'geometry' },
    },
    {
      role: 'costIcon',
      path: 'CostIcon',
      rect: { x: 380, y: 0, w: 40, h: 40 },
      shownWhen: 'always',
      image: sprite('cost-icon.webp'),
    },
    {
      role: 'cost',
      path: 'Cost',
      rect: { x: 420, y: 0, w: 80, h: 40 },
      shownWhen: 'always',
      text: TEXT,
    },
    {
      role: 'descViewport',
      path: 'Viewport',
      rect: { x: 20, y: 150, w: 450, h: 100 },
      shownWhen: 'always',
    },
    {
      role: 'desc',
      path: 'Viewport/Desc',
      rect: { x: 20, y: 150, w: 450, h: 200 },
      shownWhen: 'always',
      text: TEXT,
    },
    {
      role: 'descArrowBottom',
      path: 'ArrowBottom',
      rect: { x: 240, y: 260, w: 20, h: 20 },
      shownWhen: 'scrollable',
      image: sprite('arrow.webp'),
    },
    {
      role: 'levelButton',
      path: 'Level0',
      rect: { x: 20, y: 520, w: 200, h: 50 },
      shownWhen: 'always',
      buttonIndex: 0,
      image: sliced('level-button.webp'),
    },
    {
      role: 'levelIcon',
      path: 'Level0/Icon',
      rect: { x: 100, y: 530, w: 20, h: 20 },
      shownWhen: 'notFocused',
      buttonIndex: 0,
      image: sprite('level-icon.webp'),
    },
    {
      role: 'levelFocusedIcon',
      path: 'Level0/FocusedIcon',
      rect: { x: 90, y: 520, w: 50, h: 50 },
      shownWhen: 'focused',
      buttonIndex: 0,
      image: sprite('focused-1.webp'),
    },
    {
      role: 'levelButton',
      path: 'Level1',
      rect: { x: 260, y: 520, w: 200, h: 50 },
      shownWhen: 'always',
      buttonIndex: 1,
      image: sliced('level-button.webp'),
    },
    {
      role: 'levelIcon',
      path: 'Level1/Icon',
      rect: { x: 330, y: 530, w: 20, h: 20 },
      shownWhen: 'notFocused',
      buttonIndex: 1,
      image: sprite('level-icon.webp'),
    },
    {
      role: 'levelIcon',
      path: 'Level1/Icon (1)',
      rect: { x: 360, y: 530, w: 20, h: 20 },
      shownWhen: 'notFocused',
      buttonIndex: 1,
      image: sprite('level-icon.webp'),
    },
    {
      role: 'levelFocusedIcon',
      path: 'Level1/FocusedIcon',
      rect: { x: 330, y: 520, w: 50, h: 50 },
      shownWhen: 'focused',
      buttonIndex: 1,
      image: sprite('focused-2.webp'),
    },
    {
      role: 'cardSelected',
      path: 'Selected',
      rect: { x: 0, y: 0, w: 500, h: 600 },
      shownWhen: 'selected',
      image: sliced('selected.webp'),
    },
    {
      role: 'cardHover',
      path: 'Hover',
      rect: { x: 0, y: 0, w: 500, h: 600 },
      shownWhen: 'hover',
      image: sliced('hover.webp'),
    },
  ],
  description: { fontSize: 30, bullet: { prefix: '• ', advanceEm: 0.5 }, source: 'test' },
  cost: { color: '#ebcaa2', enhancedColor: '#f8c200', enhancedAboveLevel: 1, source: 'test' },
  levelIcons: { '1': 'focused-1.webp', '2': 'focused-2.webp', source: 'test' },
  levelButtons: { iconCounts: [1, 2], source: 'test' },
  states: { source: 'test' },
})

const NAMES = {
  title_109: '완전한 가능성',
  title_107: '짧은 버프',
  ThemePackListUp: '테마팩 목록 +{0}',
  StartGiftUp: '시작 기프트 수 +{0}',
  ShopGiftListUp: '상점 기프트 목록 +{0}',
  Protection: '보호 {0} 얻음',
}

function effect(type: keyof typeof NAMES) {
  return { type, value: 1, isTypoExist: false }
}

function spec(id: number, baseId: number, level: number, effects: ReturnType<typeof effect>[]) {
  return [
    String(id),
    {
      level,
      baseId,
      cost: 10 * level,
      localizeId: `title_${String(baseId)}`,
      effects,
      uiConfig: { iconSpriteId: `icon_${String(baseId)}` },
    },
  ]
}

const BUFFS = toStartBuffs(
  StartBuffDataListSchema.parse(
    Object.fromEntries([
      spec(107, 107, 1, [effect('ThemePackListUp')]),
      spec(109, 109, 1, [effect('ThemePackListUp'), effect('StartGiftUp')]),
      spec(209, 109, 2, [effect('ThemePackListUp'), effect('StartGiftUp')]),
      spec(309, 109, 3, [
        effect('ThemePackListUp'),
        effect('StartGiftUp'),
        effect('ShopGiftListUp'),
        effect('Protection'),
      ]),
    ]),
  ),
  NAMES,
)

function baseBuff(baseId: number) {
  const found = getBaseBuffs(BUFFS).find((candidate) => candidate.baseId === baseId)
  if (found === undefined) throw new Error(`the season has no base buff ${String(baseId)}`)
  return found
}

function layoutFiles(): Set<string> {
  const files = new Set<string>()
  for (const element of CARD.elements) {
    if (!('image' in element)) continue
    if (element.image.file !== null) files.add(element.image.file)
    if (element.image.filePattern !== undefined) {
      files.add(element.image.filePattern.replace('{baseId}', '109'))
    }
  }
  return files
}

function renderCard(
  overrides: Partial<Parameters<typeof StartBuffCard>[0]> & { baseId?: number } = {},
) {
  const { baseId = 109, ...rest } = overrides
  const props = {
    layout: CARD,
    slot: startBuffSlotSize(CARD.canvas),
    buff: baseBuff(baseId),
    allBuffs: BUFFS,
    i18n: NAMES,
    isSelected: false,
    onSelect: vi.fn(),
    enhancement: 0 as EnhancementLevel,
    onEnhancementChange: vi.fn(),
    ...rest,
  }
  return { props, ...render(<StartBuffCard {...props} />, { wrapper: InSeason }) }
}

function spriteSources(container: HTMLElement): string[] {
  return [
    ...Array.from(container.querySelectorAll('img')).map((img) => img.getAttribute('src') ?? ''),
    ...Array.from(container.querySelectorAll('[data-sprite]')).map(
      (node) => node.getAttribute('data-sprite') ?? '',
    ),
  ]
}

function spriteFiles(container: HTMLElement): string[] {
  const byPath = new Map(
    [...layoutFiles(), 'icon-107.webp'].map((file) => [getStartBuffSpritePath(7, file), file]),
  )
  return spriteSources(container).map((src) => byPath.get(src) ?? src)
}

afterEach(() => {
  textTables.pending = null
})

describe('StartBuffCard', () => {
  it('renders the card button alongside its two level buttons', () => {
    renderCard()

    expect(screen.getByRole('button', { name: '완전한 가능성' })).toBeInTheDocument()
    expect(screen.getAllByRole('button')).toHaveLength(3)
  })

  it('selects the buff when the card is clicked and releases it when selected', () => {
    const onSelect = vi.fn()
    const { rerender, props } = renderCard({ onSelect })

    fireEvent.click(screen.getByRole('button', { name: '완전한 가능성' }))
    rerender(<StartBuffCard {...props} isSelected />)
    fireEvent.click(screen.getByRole('button', { name: '완전한 가능성' }))

    expect(onSelect.mock.calls).toEqual([
      [109, true],
      [109, false],
    ])
  })

  it('toggles selection when the description itself is clicked', () => {
    const onSelect = vi.fn()
    renderCard({ onSelect })

    fireEvent.click(screen.getByTestId('start-buff-description'))

    expect(onSelect).toHaveBeenCalledWith(109, true)
  })

  it('sets and clears the enhancement from its level buttons', () => {
    const onEnhancementChange = vi.fn()
    const { rerender, props } = renderCard({ onEnhancementChange })

    fireEvent.click(screen.getByRole('button', { name: 'tierLabel.enhancement 2' }))
    rerender(<StartBuffCard {...props} enhancement={2} />)
    fireEvent.click(screen.getByRole('button', { name: 'tierLabel.enhancement 2' }))

    expect(onEnhancementChange.mock.calls).toEqual([
      [109, 2],
      [109, 0],
    ])
  })

  it('draws every sprite from the layout files of its season', () => {
    const { container } = renderCard({ isSelected: true, enhancement: 2 })
    const files = layoutFiles()

    expect(spriteFiles(container).every((file) => files.has(file))).toBe(true)
    expect(spriteFiles(container)).toContain('icon-109.webp')
  })

  it('shows the selected frame only while selected', () => {
    const { container: selected } = renderCard({ isSelected: true })
    const { container: unselected } = renderCard()

    expect(spriteFiles(selected)).toContain('selected.webp')
    expect(spriteFiles(unselected)).not.toContain('selected.webp')
  })

  it('shows the hover overlay while the pointer is over the card', () => {
    const { container } = renderCard()
    const root = container.firstElementChild as HTMLElement

    expect(spriteFiles(container)).not.toContain('hover.webp')
    fireEvent.mouseEnter(root)
    expect(spriteFiles(container)).toContain('hover.webp')
  })

  it.each([
    [0, 3, null],
    [1, 2, 'focused-1.webp'],
    [2, 1, 'focused-2.webp'],
  ] as const)(
    'at enhancement %i draws %i level icons and the focused icon %s',
    (enhancement, icons, focusedIcon) => {
      const { container } = renderCard({ enhancement })
      const files = spriteFiles(container)

      expect(files.filter((file) => file === 'level-icon.webp')).toHaveLength(icons)
      expect(files.filter((file) => file.startsWith('focused-'))).toEqual(
        focusedIcon === null ? [] : [focusedIcon],
      )
    },
  )

  it.each([
    [0, '#ebcaa2'],
    [1, '#f8c200'],
    [2, '#f8c200'],
  ] as const)('colours the cost at enhancement %i %s', (enhancement, color) => {
    renderCard({ enhancement })

    expect(screen.getByTestId('start-buff-cost-line')).toHaveStyle({ color })
  })

  it('draws the description lines the layout lays out', () => {
    renderCard({ enhancement: 2 })

    const lines = screen
      .getAllByTestId('start-buff-description-line')
      .map((line) => line.textContent)

    expect(lines).toEqual([
      '• 테마팩 목록 +1',
      '• 시작 기프트 수 +1',
      '• 상점 기프트 목록 +1',
      '• 보호 1 얻음',
    ])
  })

  it('shows the bottom arrow only when the description overflows', () => {
    const { container: long } = renderCard({ enhancement: 2 })
    const { container: short } = renderCard({ baseId: 107 })

    expect(spriteFiles(long)).toContain('arrow.webp')
    expect(spriteFiles(short)).not.toContain('arrow.webp')
  })

  it('names the enhanced buff with its suffix', () => {
    renderCard({ enhancement: 2 })

    const name = within(screen.getByTestId('start-buff-name'))
      .getAllByTestId('start-buff-name-line')
      .map((line) => line.textContent)
      .join(' ')

    expect(name).toBe('완전한 가능성++')
  })

  it('keeps keyboard focus on the level button it switches from + to ++', async () => {
    const user = userEvent.setup()
    let enhancement: EnhancementLevel = 1
    const { rerender, props } = renderCard({
      enhancement,
      onEnhancementChange: (_baseId: number, level: EnhancementLevel) => {
        enhancement = level
      },
    })

    screen.getByRole('button', { name: 'tierLabel.enhancement 1' }).focus()
    await user.tab()
    await user.keyboard('{Enter}')
    rerender(<StartBuffCard {...props} enhancement={enhancement} />)

    expect(enhancement).toBe(2)
    expect(document.activeElement).toBe(
      screen.getByRole('button', { name: 'tierLabel.enhancement 2' }),
    )
  })

  it('keeps the sprites drawn while the text tables load', () => {
    textTables.pending = new Promise<never>(() => {})
    const { container } = renderCard()

    expect(spriteFiles(container)).toEqual(expect.arrayContaining(['pane.webp', 'icon-109.webp']))
    expect(screen.queryByTestId('start-buff-name')).toBeNull()
    expect(screen.queryByTestId('start-buff-description')).toBeNull()
  })

  it('draws the bullet left-aligned in its advance box in the fallback face', () => {
    renderCard()

    const bullet = screen.getAllByTestId('start-buff-description-bullet')[0]

    expect(bullet?.style.textAlign).toBe('left')
    expect(bullet?.style.fontFamily).toBe('var(--font-pretendard)')
  })
})

describe('StartBuffCard name text rendering', () => {
  it('marks the name root as game text', () => {
    renderCard()

    expect(screen.getByTestId('start-buff-name')).toHaveClass('game-text')
    for (const line of screen.getAllByTestId('start-buff-name-line')) {
      expect(line).not.toHaveClass('game-text')
    }
  })
})

import { describe, it, expect, vi } from 'vitest'
import { render, screen, fireEvent } from '@/test-utils/renderWithProviders'

import { FontAdvanceTableSchema } from '@/shared/cardLayout'
import { getStartBuffSpritePath } from '@/shared/assets'
import { StartBuffMiniCardLayoutSchema } from '../../../schemas/StartBuffCardSchemas'
import { StartBuffMiniCard } from '../StartBuffMiniCard'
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

const MINI_CARD = StartBuffMiniCardLayoutSchema.parse({
  prefab: 'TestMiniCard',
  root: { w: 100, h: 100 },
  canvas: { x: 0, y: 0, w: 100, h: 100 },
  elements: [
    {
      role: 'base',
      path: '',
      rect: { x: 0, y: 0, w: 100, h: 100 },
      shownWhen: 'always',
      image: { file: 'base.webp', slice: null, pixelsPerUnit: 100, preserveAspect: false },
    },
    {
      role: 'buffIcon',
      path: 'Icon',
      rect: { x: 25, y: 10, w: 50, h: 50 },
      shownWhen: 'always',
      image: {
        file: null,
        filePattern: 'mini-icon-{baseId}.webp',
        slice: null,
        pixelsPerUnit: null,
        preserveAspect: false,
      },
    },
    {
      role: 'name',
      path: 'Name',
      rect: { x: 25, y: 60, w: 50, h: 40 },
      shownWhen: 'always',
      text: {
        faces: { KR: 'uniform' },
        fontSize: 10,
        autoSize: null,
        characterSpacing: 0,
        wordSpacing: 0,
        lineSpacing: 0,
        hAlign: 'center',
        vAlign: 'geometry',
        color: '#5bffde',
        wordWrap: true,
      },
    },
    {
      role: 'level',
      path: 'Level',
      rect: { x: 70, y: 10, w: 20, h: 10 },
      shownWhen: 'always',
      image: { file: null, slice: null, pixelsPerUnit: null, preserveAspect: true },
    },
    {
      role: 'hover',
      path: 'Hover',
      rect: { x: 0, y: 0, w: 100, h: 100 },
      shownWhen: 'hover',
      image: { file: 'hover.webp', slice: null, pixelsPerUnit: 100, preserveAspect: false },
    },
  ],
  levelIcons: { '1': 'level-1.webp', '2': 'level-2.webp', source: 'test' },
  states: { source: 'test' },
})

vi.mock('@/shared/cardLayout', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/shared/cardLayout')>()),
  useFontAdvances: () => UNIFORM_TABLE,
}))

vi.mock('../../../hooks/useStartBuffCardLayout', () => ({
  useStartBuffMiniCardLayout: () => MINI_CARD,
}))

vi.mock('@/shared/assets', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/shared/assets')>()),
  getStartBuffSpritePath: (version: number, file: string) =>
    `/sprites/md${String(version)}/${file}`,
}))

vi.mock('react-i18next', () => ({
  useTranslation: () => ({ t: (key: string) => key, i18n: { language: 'KR' } }),
  initReactI18next: { type: '3rdParty', init: () => {} },
}))

const PLUS2_ICON = 'level-2.webp'

async function renderMini(buffId: number, displayName: string) {
  const view = render(
    <SeededPlannerStore mdVersion={6}>
      <StartBuffMiniCard buffId={buffId} displayName={displayName} />
    </SeededPlannerStore>,
  )
  await screen.findByTestId('start-buff-mini-name')
  return view
}

function nameLines(): string[] {
  return screen.getAllByTestId('start-buff-mini-name-line').map((line) => line.textContent)
}

const LAYOUT_FILES = [
  'base.webp',
  'hover.webp',
  'level-1.webp',
  PLUS2_ICON,
  'mini-icon-101.webp',
  'mini-icon-105.webp',
]

function spriteFiles(container: HTMLElement): string[] {
  const byPath = new Map(LAYOUT_FILES.map((file) => [getStartBuffSpritePath(6, file), file]))
  return Array.from(container.querySelectorAll('img')).map((img) => {
    const src = img.getAttribute('src') ?? ''
    return byPath.get(src) ?? src
  })
}

describe('StartBuffMiniCard', () => {
  it('shows the ++ level icon and wraps a ++ name at its space', async () => {
    const { container } = await renderMini(305, '위성계 상점')

    expect(spriteFiles(container)).toContain(PLUS2_ICON)
    expect(nameLines()).toEqual(['위성계', '상점++'])
  })

  it('shows no level icon at level 0', async () => {
    const { container } = await renderMini(105, '위성계 상점')

    expect(spriteFiles(container).filter((file) => file.startsWith('level-'))).toEqual([])
  })

  it('wraps a base name at its space', async () => {
    await renderMini(101, '쌓여가는 별무리')

    expect(nameLines()).toEqual(['쌓여가는', '별무리'])
  })

  it('draws every sprite from the layout files', async () => {
    const { container } = await renderMini(305, '위성계 상점')

    expect(spriteFiles(container).every((file) => LAYOUT_FILES.includes(file))).toBe(true)
    expect(spriteFiles(container)).toEqual(
      expect.arrayContaining(['base.webp', 'mini-icon-105.webp']),
    )
  })

  it('shows the hover overlay while the pointer is over the card', async () => {
    const { container } = await renderMini(105, '위성계 상점')
    const root = container.querySelector('[data-testid="start-buff-mini-name"]')?.parentElement

    expect(spriteFiles(container)).not.toContain('hover.webp')
    if (root) fireEvent.mouseEnter(root)
    expect(spriteFiles(container)).toContain('hover.webp')
  })
})

describe('StartBuffMiniCard name text rendering', () => {
  it('marks the name root, not its lines, as game text', async () => {
    await renderMini(101, '쌓여가는 별무리')
    const lines = screen.getAllByTestId('start-buff-mini-name-line')

    for (const line of lines) expect(line).not.toHaveClass('game-text')
    expect(lines[0]?.parentElement).toHaveClass('game-text')
    expect(lines[0]?.parentElement).toBe(screen.getByTestId('start-buff-mini-name'))
  })
})

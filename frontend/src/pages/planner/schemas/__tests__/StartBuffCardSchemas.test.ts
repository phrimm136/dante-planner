import { describe, expect, it } from 'vitest'
import type { z } from 'zod'

import { StartBuffCardLayoutSchema, StartBuffMiniCardLayoutSchema } from '../StartBuffCardSchemas'

const CARDS = import.meta.glob<unknown>('@static/data/MD*/startBuffCard.json', {
  eager: true,
  import: 'default',
})
const MINI_CARDS = import.meta.glob<unknown>('@static/data/MD*/startBuffMiniCard.json', {
  eager: true,
  import: 'default',
})

const RECT = { x: 0, y: 0, w: 100, h: 50 }

const TEXT = {
  faces: { KR: 'face' },
  fontSize: 30,
  autoSize: null,
  characterSpacing: 0,
  wordSpacing: 0,
  lineSpacing: 0,
  hAlign: 'left',
  vAlign: 'top',
  color: '#ffffff',
  wordWrap: true,
} as const

const CARD = {
  prefab: 'TestCard',
  root: { w: 100, h: 100 },
  canvas: { x: 0, y: 0, w: 100, h: 100 },
  elements: [
    {
      role: 'pane',
      path: 'Pane',
      rect: RECT,
      shownWhen: 'always',
      image: {
        file: 'pane.webp',
        slice: { left: 10, bottom: 10, right: 10, top: 10 },
        pixelsPerUnit: 100,
        preserveAspect: false,
      },
    },
    { role: 'descViewport', path: 'Viewport', rect: { ...RECT, y: 10 }, shownWhen: 'always' },
    { role: 'desc', path: 'Viewport/Desc', rect: RECT, shownWhen: 'always', text: TEXT },
  ],
  description: { fontSize: 30, bullet: { prefix: '• ', advanceEm: 0.5 }, source: 'test' },
  cost: { color: '#000000', enhancedColor: '#ffffff', enhancedAboveLevel: 1, source: 'test' },
  levelIcons: { '1': 'level-1.webp', '2': 'level-2.webp', source: 'test' },
  levelButtons: { iconCounts: [1, 2], source: 'test' },
  states: { source: 'test' },
}

function failures(files: Record<string, unknown>, schema: z.ZodType): string[] {
  return Object.entries(files).flatMap(([file, data]) => {
    const result = schema.safeParse(data)
    return result.success ? [] : [`${file}: ${result.error.message}`]
  })
}

function messages(data: unknown): string[] {
  const result = StartBuffCardLayoutSchema.safeParse(data)
  return result.success ? [] : result.error.issues.map((issue) => issue.message)
}

describe('real layout files', () => {
  it.each([
    ['startBuffCard', CARDS, StartBuffCardLayoutSchema],
    ['startBuffMiniCard', MINI_CARDS, StartBuffMiniCardLayoutSchema],
  ] as const)('parses every MD*/%s.json', (_, files, schema) => {
    expect(Object.keys(files).length).toBeGreaterThan(0)
    expect(failures(files, schema)).toEqual([])
  })
})

describe('StartBuffCardLayoutSchema', () => {
  it('refuses a layout without a desc text', () => {
    const raw = { ...CARD, elements: CARD.elements.filter((e) => e.role !== 'desc') }

    expect(messages(raw)).toContain('TestCard has no desc text')
  })

  it('refuses a layout without a description viewport', () => {
    const raw = { ...CARD, elements: CARD.elements.filter((e) => e.role !== 'descViewport') }

    expect(messages(raw)).toContain('TestCard has no description viewport')
  })

  it('refuses a sliced sprite without pixelsPerUnit', () => {
    const raw = {
      ...CARD,
      elements: CARD.elements.map((e) =>
        'image' in e ? { ...e, image: { ...e.image, pixelsPerUnit: null } } : e,
      ),
    }

    const result = StartBuffCardLayoutSchema.safeParse(raw)

    expect(result.success).toBe(false)
    expect(result.error?.issues.map((issue) => issue.path)).toEqual([['elements', 0, 'image']])
  })

  it('carries the desc text and the description viewport', () => {
    const layout = StartBuffCardLayoutSchema.parse(CARD)

    expect(layout.desc).toEqual(CARD.elements[2])
    expect(layout.viewport).toEqual({ ...RECT, y: 10 })
  })
})

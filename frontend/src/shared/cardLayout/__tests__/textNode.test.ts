import { describe, expect, it } from 'vitest'

import { createAdvanceMeasure, FontAdvanceTableSchema } from '../fontAdvances'
import { fitNodeLine, fitNodeText, type TextNodeSpec } from '../textNode'

const TABLE = FontAdvanceTableSchema.parse({
  face: 'Test SDF',
  source: 'test.json',
  ascender: 0.9,
  descender: 0.3,
  capLine: 0.7,
  lineHeight: 1.4,
  normalSpacingOffset: 0,
  averageAdvance: 0.5,
  advances: { '97': 0.5, '98': 0.5, '32': 1 },
  inkTop: [0, 500, 700],
  inkBottom: [0, -200, 0],
  fallbacks: [
    {
      face: 'Tall SDF',
      ascender: 1.2,
      descender: 0.4,
      capLine: 0.9,
      lineHeight: 1.6,
      normalSpacingOffset: 0,
      codePoints: ['汚'.codePointAt(0) ?? 0],
      inkTop: [800],
      inkBottom: [-100],
    },
  ],
})

describe('fitNodeText', () => {
  it('measures the text with the node tracking', () => {
    const node: TextNodeSpec = {
      maxSize: 10,
      minSize: 5,
      letterSpacingEm: -0.5,
      wordSpacingEm: 0,
      lineSpacingEm: 0,
    }

    expect(fitNodeText('aaaa', TABLE, node, { width: 10, height: 100 })).toEqual({
      fontSize: 10,
      lines: ['aaaa'],
    })
  })

  it('stands a line in the box by the metrics of the face that draws it', () => {
    const node: TextNodeSpec = {
      maxSize: 10,
      minSize: 5,
      letterSpacingEm: 0,
      wordSpacingEm: 0,
      lineSpacingEm: 0,
    }
    const box = { width: 1000, height: 14 }

    expect(fitNodeText('ab', TABLE, node, box).fontSize).toBe(10)
    const fallback = fitNodeText('汚', TABLE, node, box).fontSize
    expect(fallback).toBeLessThan(10)
    expect(fallback * (1.2 + 0.4)).toBeLessThanOrEqual(14)
  })
})

describe('fitNodeLine', () => {
  const TAG: TextNodeSpec = {
    maxSize: 40,
    minSize: 18,
    letterSpacingEm: -0.02,
    wordSpacingEm: -0.05,
    lineSpacingEm: 0,
  }

  it('keeps the top of the band when the line fits', () => {
    expect(fitNodeLine('ab', TABLE, TAG, 525)).toBe(40)
  })

  it('steps down to the first size whose line fits the width', () => {
    const text = 'ab ab ab ab ab ab ab ab'
    const size = fitNodeLine(text, TABLE, TAG, 525)
    const measure = createAdvanceMeasure(TABLE, TAG)

    expect(size).toBeLessThan(40)
    expect(measure(text, size)).toBeLessThanOrEqual(525)
    expect(measure(text, size + 0.05)).toBeGreaterThan(525)
  })
})

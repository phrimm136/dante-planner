import { describe, it, expect, beforeEach, vi } from 'vitest'

import i18n from '@/lib/i18n'
import { EnemySpecListSchema } from '../../schemas/EnemySchemas'
import {
  cantoLabel,
  chapterLabel,
  collectEnemyFacetKeys,
  luxcavationLabel,
  railwayLineLabel,
  romanNumeral,
  type Translate,
} from '../enemy/enemyFacetOptions'

const translate: Translate = (key, options) => i18n.t(key, { ns: 'database', ...options })

const RAILWAY_LINES = { '1': 'Line 1', '1001': 'Line 1' }
const CHAPTERS = {
  'walpurgis:3': 'The 3rd Walpurgis Night',
  'aprilFools:dream2': "A Midspring Night's Dream 2",
}
const LUXCAVATIONS = { 'thread:1': 'Thread Luxcavation (Wrath)' }

beforeEach(async () => {
  await i18n.changeLanguage('EN')
})

describe('enemy facet labels', () => {
  it('labels a rerun line with the rerun template around its line name', () => {
    expect(railwayLineLabel(1001, RAILWAY_LINES, translate)).toBe('Line 1 BokGak')
  })

  it('labels a regular line by its line name', () => {
    expect(railwayLineLabel(1, RAILWAY_LINES, translate)).toBe('Line 1')
  })

  it('formats cantos in the game numbering, intervallos, and the tutorial as the prologue', () => {
    expect(chapterLabel('canto:4', CHAPTERS, translate)).toBe('Canto IV')
    expect(chapterLabel('canto:10', CHAPTERS, translate)).toBe('Canto X')
    expect(chapterLabel('intervallo:5.5', CHAPTERS, translate)).toBe('Intervallo 5.5')
    expect(chapterLabel('tutorial', CHAPTERS, translate)).toBe('Prologue')
  })

  it('reads walpurgis and april fools titles from the facet names', () => {
    expect(chapterLabel('walpurgis:3', CHAPTERS, translate)).toBe('The 3rd Walpurgis Night')
    expect(chapterLabel('aprilFools:dream2', CHAPTERS, translate)).toBe(
      "A Midspring Night's Dream 2",
    )
  })

  it('labels EXP luxcavation from its template and thread dungeons by their facet name', () => {
    expect(luxcavationLabel('exp', LUXCAVATIONS, translate)).toBe('EXP Luxcavation')
    expect(luxcavationLabel('thread:1', LUXCAVATIONS, translate)).toBe('Thread Luxcavation (Wrath)')
    expect(luxcavationLabel('thread:1', { 'thread:1': '끈 채광(분노)' }, translate)).toBe(
      '끈 채광(분노)',
    )
  })
})

function rawSpec(fields: Record<string, unknown>) {
  return {
    cases: ['story'],
    chapters: [],
    themePacks: [],
    events: [],
    hidden: false,
    railwayLines: [],
    luxcavations: [],
    spriteId: 'sprite',
    sprite: { file: 'sprite.webp' },
    sortKey: { story: [1] },
    ...fields,
  }
}

describe('enemy facet keys', () => {
  const keys = collectEnemyFacetKeys(
    Object.values(
      EnemySpecListSchema.parse({
        '1000': rawSpec({
          chapters: ['aprilFools:dream3', 'canto:10', 'walpurgis:10', 'intervallo:9.5'],
          railwayLines: [1002, 6],
          luxcavations: ['thread:7', 'exp'],
        }),
        '1001': rawSpec({
          chapters: ['walpurgis:2', 'canto:2', 'tutorial', 'aprilFools:dream2', 'intervallo:3.5'],
          railwayLines: [1001, 10, 2],
          luxcavations: ['thread:2', 'thread:10'],
        }),
        '1002': rawSpec({ chapters: ['canto:3', 'canto:2'], railwayLines: [2] }),
      }),
    ),
  )

  it('orders the tutorial, then cantos and intervallos by number, then walpurgis, then april fools', () => {
    expect(keys.chapters).toEqual([
      'tutorial',
      'canto:2',
      'canto:3',
      'intervallo:3.5',
      'intervallo:9.5',
      'canto:10',
      'walpurgis:2',
      'walpurgis:10',
      'aprilFools:dream2',
      'aprilFools:dream3',
    ])
  })

  it('orders the lines numerically with the reruns last', () => {
    expect(keys.railwayLines).toEqual([2, 6, 10, 1001, 1002])
  })

  it('orders EXP luxcavation before the thread dungeons', () => {
    expect(keys.luxcavations).toEqual(['exp', 'thread:2', 'thread:7', 'thread:10'])
  })
})

describe('canto labels per language', () => {
  it('reads the game term: KR 0장 and N장, JP 0章 and N章, EN Prologue and Canto N', async () => {
    await i18n.changeLanguage('KR')
    await vi.waitFor(() => expect(cantoLabel(4, translate)).toBe('4장'))
    expect(cantoLabel(0, translate)).toBe('0장')
    await i18n.changeLanguage('JP')
    await vi.waitFor(() => expect(cantoLabel(4, translate)).toBe('4章'))
    expect(cantoLabel(0, translate)).toBe('0章')
    await i18n.changeLanguage('EN')
    expect(cantoLabel(0, translate)).toBe('Prologue')
    expect(romanNumeral(9)).toBe('IX')
  })
})

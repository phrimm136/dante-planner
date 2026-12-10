import { describe, it, expect, vi, beforeEach } from 'vitest'
import { render, screen } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'

import { createAdvanceMeasure, fitText, FontAdvanceTableSchema } from '@/shared/cardLayout'
import { asEGOId } from '@/test-utils/fixtures'
import { EGO_NAME_CQW, EGO_NAME_TRACKING, egoNameFitSpec } from '../../lib/cardLayout'
import { EGOName } from '../EGOName'

const KR_TABLE = FontAdvanceTableSchema.parse({
  face: 'KOTRA_BOLD SDF',
  source: 'KOTRA_BOLD SDF.json',
  ascender: 0.927734,
  descender: 0.390625,
  capLine: 0.745098,
  lineHeight: 1.451172,
  normalSpacingOffset: 0.0,
  averageAdvance: 0.967628,
  advances: {
    '32': 0.283088,
    '44': 0.34375,
    '45': 0.4375,
    '49': 0.458946,
    '50': 0.640625,
    '57': 0.68076,
    '63': 0.546875,
    '70': 0.554841,
    '83': 0.607537,
    '91': 0.344669,
    '93': 0.344669,
    '97': 0.601716,
    '99': 0.559436,
    '100': 0.633885,
    '105': 0.333027,
    '108': 0.341912,
    '117': 0.601716,
    '44032': 0.986213,
    '44040': 0.986213,
    '44172': 0.986213,
    '44201': 0.986213,
    '44305': 1.045956,
    '45208': 0.986213,
    '45212': 0.986213,
    '45244': 0.986213,
    '45320': 0.986213,
    '45576': 0.986213,
    '45716': 0.986213,
    '46972': 0.986213,
    '47336': 0.976716,
    '47476': 0.986213,
    '47484': 0.986213,
    '47560': 0.986213,
    '47581': 1.000919,
    '47924': 0.976716,
    '48120': 0.986213,
    '48512': 0.976716,
    '48736': 0.986213,
    '49324': 0.986213,
    '49332': 0.986213,
    '49828': 0.986213,
    '49884': 0.986213,
    '49885': 0.986213,
    '50506': 0.986213,
    '50689': 0.970588,
    '50724': 0.986213,
    '50948': 0.986213,
    '51008': 0.986213,
    '51021': 0.986213,
    '51032': 0.986213,
    '51068': 0.986213,
    '51089': 0.986213,
    '51200': 0.986213,
    '51593': 0.986213,
    '51648': 0.986213,
    '51652': 0.986213,
    '52860': 0.986213,
    '53664': 0.986213,
    '54028': 0.986213,
    '54792': 0.986213,
  },
  inkTop: [
    0, 97, 424, 739, 763, 771, 744, 717, 721, 844, 844, 518, 518, 760, 762, 758, 497, 821, 835, 821,
    823, 823, 822, 826, 823, 822, 827, 827, 822, 802, 801, 832, 821, 823, 803, 822, 812, 822, 822,
    832, 806, 821, 823, 824, 819, 812, 826, 857, 855, 821, 828, 823, 822, 822, 821, 825, 824, 805,
    822, 867,
  ],
  inkBottom: [
    0, -194, 260, -46, -46, -57, -72, -54, -77, -160, -160, -62, -76, -76, -60, -64, -67, -146,
    -146, -146, -146, -176, -146, -146, -146, -146, -146, -146, -146, -146, -82, -146, -146, -176,
    -146, -146, -146, -146, -146, -146, -82, -146, -146, -156, -174, -83, -146, -146, -146, -146,
    -146, -146, -146, -146, -146, -146, -146, -82, -146, -146,
  ],
  fallbacks: [
    {
      face: 'NotoSansCJKkr-Black SDF',
      ascender: 1.16,
      descender: 0.32,
      capLine: 0.733333,
      lineHeight: 1.48,
      normalSpacingOffset: 0.0,
      codePoints: [23425, 27578, 27738, 27875, 28122, 34502, 34637, 34880],
      inkTop: [856, 856, 853, 848, 853, 854, 858, 855],
      inkBottom: [-94, -97, -96, -83, -95, -78, -95, -51],
    },
    {
      face: 'Corporate-Logo-Bold-ver2 SDF',
      ascender: 0.88,
      descender: 0.12,
      capLine: 0.705882,
      lineHeight: 1.5,
      normalSpacingOffset: 0.0,
      codePoints: [20316, 21566],
      inkTop: [851, 821],
      inkBottom: [-95, -94],
    },
  ],
})

vi.mock('@/shared/cardLayout', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/shared/cardLayout')>()),
  useFontAdvances: () => KR_TABLE,
}))

vi.mock('../../hooks/useEGOListData', () => ({
  useEGOListI18n: vi.fn(),
}))

import { useEGOListI18n } from '../../hooks/useEGOListData'

const EGO_20101 = asEGOId('20101')
const EGO_UNNAMED = asEGOId('21299')

const SPEC = egoNameFitSpec(KR_TABLE)
const measure = createAdvanceMeasure(KR_TABLE, EGO_NAME_TRACKING)

/**
 * The size a name is drawn at, in cqw of the card root.
 *
 * jsdom drops a `cqw` length, so the size the card prints is unreadable from the DOM;
 * the card prints what `fitText` returns for this spec.
 */
function fittedCqw(name: string): number {
  return fitText(name, SPEC, measure).fontSize
}

function renderName(id = EGO_20101) {
  return render(
    <QueryClientProvider client={new QueryClient()}>
      <EGOName id={id} />
    </QueryClientProvider>,
  )
}

function lines(): HTMLElement[] {
  return screen.getAllByTestId('ego-name-line')
}

function lineTexts(): (string | null)[] {
  return lines().map((line) => line.textContent)
}

function nameStyle(): CSSStyleDeclaration {
  const [first] = lines()
  if (first === undefined) throw new Error('EGOName rendered no lines')
  return first.style
}

describe('EGOName', () => {
  beforeEach(() => {
    vi.mocked(useEGOListI18n).mockReturnValue({ [EGO_20101]: 'Fluid Sac' })
  })

  it('renders the name from i18n data', () => {
    renderName()

    expect(screen.getByText('Fluid Sac')).toBeInTheDocument()
  })

  it('falls back to the id when the name is missing', () => {
    renderName(EGO_UNNAMED)

    expect(screen.getByText('21299')).toBeInTheDocument()
  })

  it('keeps the top of the band for a name that fits', () => {
    expect(fittedCqw('가')).toBeCloseTo(SPEC.max, 6)
  })

  it('falls to the floor of the band for a name that never fits', () => {
    expect(fittedCqw('가'.repeat(120))).toBeCloseTo(SPEC.min, 6)
  })

  it('carries the game’s underlay, spacing and line pitch', () => {
    renderName()
    const style = nameStyle()

    expect(style.textShadow).not.toBe('')
    expect(style.letterSpacing).toBe(`${String(EGO_NAME_CQW.letterSpacingEm)}em`)
    expect(style.wordSpacing).toBe(`${String(EGO_NAME_CQW.wordSpacingEm)}em`)
    expect(style.lineHeight).toBe('0')
    expect(style.marginTop).toBe('0em')
  })

  it('sets a one-line name in the geometry face and drops it by its ink centre', () => {
    vi.mocked(useEGOListI18n).mockReturnValue({ [EGO_20101]: '가' })

    renderName()
    const style = nameStyle()

    expect(style.fontFamily).toContain(' Geo')
    expect(style.position).toBe('relative')
    expect(Number.parseFloat(style.top)).toBeCloseTo((0.821 - 0.146) / 2, 6)
    expect(style.top.endsWith('em')).toBe(true)
    expect(screen.getByTestId('ego-name').style.transform).toBe('')
  })

  it('pitches a two-line name and drops both lines by the centre of their ink union', () => {
    vi.mocked(useEGOListI18n).mockReturnValue({ [EGO_20101]: '눈부시지 않은 영광' })

    renderName()
    const [first, second] = lines().map((line) => line.style)

    expect(Number.parseFloat(first?.marginTop ?? '')).toBe(0)
    expect(Number.parseFloat(second?.marginTop ?? '')).toBeCloseTo(1.251172, 6)
    for (const style of [first, second]) {
      expect(Number.parseFloat(style?.top ?? '')).toBeCloseTo((0.827 - 0.176) / 2, 6)
    }
  })

  it('forbids the browser re-breaking the lines it was given', () => {
    renderName()

    expect(nameStyle().whiteSpace).toBe('nowrap')
  })

  it('renders each wrapped line as its own element', () => {
    vi.mocked(useEGOListI18n).mockReturnValue({ [EGO_20101]: '눈부시지 않은 영광' })

    renderName()

    expect(lineTexts()).toEqual(['눈부시지', '않은 영광'])
  })
})

/**
 * The nine names the game's own screenshots were taken of, measured against the recorded
 * Korean advance table rather than the browser's canvas: the lines they break into, which
 * are the game's, and the size they are drawn at, in cqw of the card root, which is our
 * model's output rather than a measurement of the game.
 */
const NAME_FIXTURES: readonly (readonly [string, string, readonly string[], number])[] = [
  ['20310', '난 가위를 낼게, 너는?', ['난 가위를', '낼게, 너는?'], EGO_NAME_CQW.maxSize],
  ['20609', '영작오 [宁作吾]', ['영작오 [宁作', '吾]'], 8.1563],
  ['21008', '오혈읍루 [汚血泣淚]', ['오혈읍루 [汚血', '泣淚]'], 7.5414],
  ['20809', '즉저살 [蝍蛆殺]', ['즉저살 [蝍蛆殺]'], 7.6415],
  ['20507', '갈망-미르칼라', ['갈망-', '미르칼라'], EGO_NAME_CQW.maxSize],
  ['21101', '토 파토스 마토스', ['토 파토스', '마토스'], EGO_NAME_CQW.maxSize],
  ['21001', '지식나무의 가지', ['지식나무의', '가지'], EGO_NAME_CQW.maxSize],
  ['20502', '나사빠진 일격', ['나사빠진', '일격'], EGO_NAME_CQW.maxSize],
  ['21209', '눈부시지 않은 영광', ['눈부시지', '않은 영광'], EGO_NAME_CQW.maxSize],
]

describe('EGO names on a card', () => {
  it.each(NAME_FIXTURES)(
    'breaks and sizes %s against the recorded face',
    (egoId, name, expectedLines, expectedCqw) => {
      const id = asEGOId(egoId)
      vi.mocked(useEGOListI18n).mockReturnValue({ [id]: name })

      renderName(id)

      expect(lineTexts()).toEqual([...expectedLines])
      expect(fittedCqw(name)).toBeCloseTo(expectedCqw, 4)
    },
  )
})

describe('EGOName text rendering', () => {
  it('marks its root as game text', () => {
    vi.mocked(useEGOListI18n).mockReturnValue({ [EGO_20101]: 'Fluid Sac' })
    renderName()

    expect(screen.getByTestId('ego-name')).toHaveClass('game-text')
  })
})

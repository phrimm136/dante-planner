import { describe, it, expect } from 'vitest'

import {
  createAdvanceMeasure,
  fitText,
  FontAdvanceTableSchema,
  geometryCentreEm,
} from '@/shared/cardLayout'
import {
  EGO_CARD_LAYERS,
  EGO_NAME_CQW,
  EGO_NAME_RECT,
  EGO_NAME_TRACKING,
  egoNameFitSpec,
} from '../cardLayout'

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
    '63': 0.546875,
    '91': 0.344669,
    '93': 0.344669,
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
    0, 97, 424, 744, 844, 844, 821, 835, 821, 823, 823, 822, 826, 823, 822, 827, 827, 822, 802, 801,
    832, 821, 823, 803, 822, 812, 822, 822, 832, 806, 821, 823, 824, 819, 812, 826, 857, 855, 821,
    828, 823, 822, 822, 821, 825, 824, 805, 822, 867,
  ],
  inkBottom: [
    0, -194, 260, -72, -160, -160, -146, -146, -146, -146, -176, -146, -146, -146, -146, -146, -146,
    -146, -146, -82, -146, -146, -176, -146, -146, -146, -146, -146, -146, -82, -146, -146, -156,
    -174, -83, -146, -146, -146, -146, -146, -146, -146, -146, -146, -146, -146, -82, -146, -146,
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

const JP_TABLE = FontAdvanceTableSchema.parse({
  face: 'Corporate-Logo-Bold-ver2 SDF',
  source: 'Corporate-Logo-Bold-ver2 SDF.json',
  ascender: 0.88,
  descender: 0.12,
  capLine: 0.705882,
  lineHeight: 1.5,
  normalSpacingOffset: 0.0,
  averageAdvance: 0.989324,
  advances: {
    '45': 0.382812,
    '12289': 0.75,
    '12356': 0.82307,
    '12377': 0.772978,
    '12381': 0.816176,
    '12385': 0.765165,
    '12387': 0.702206,
    '12392': 0.746783,
    '12395': 0.767004,
    '12397': 0.796875,
    '12398': 0.829963,
    '12399': 0.789982,
    '12434': 0.756893,
    '12459': 0.770221,
    '12461': 0.765165,
    '12464': 0.73989,
    '12469': 0.79182,
    '12481': 0.751838,
    '12487': 0.761029,
    '12511': 0.729779,
    '12519': 0.663143,
    '12521': 0.772059,
    '12523': 0.787224,
    '12524': 0.767004,
    '12531': 0.763787,
    '12539': 0.75,
    '19979': 1.0,
    '20449': 1.0,
    '20986': 1.0,
    '21517': 1.0,
    '21696': 1.0,
    '24746': 1.0,
    '24859': 1.0,
    '24974': 1.0,
    '26395': 1.0,
    '26609': 1.0,
    '27671': 1.0,
    '28167': 1.0,
    '30707': 1.0,
    '31169': 1.0,
    '31840': 1.0,
    '32005': 1.0,
    '38651': 1.0,
    '39000': 1.0,
    '40180': 1.0,
    '65311': 0.75,
  },
  inkTop: [
    312, 200, 705, 749, 728, 735, 557, 725, 709, 742, 706, 730, 731, 742, 746, 860, 743, 711, 860,
    703, 579, 712, 720, 720, 701, 429, 782, 853, 842, 862, 855, 822, 857, 855, 854, 861, 861, 854,
    791, 853, 871, 857, 823, 820, 857, 720,
  ],
  inkBottom: [
    187, -66, -61, -92, -89, -81, -60, -76, -63, -104, -67, -86, -86, -105, -92, -108, -88, -91,
    -81, -76, -52, -81, -78, -73, -69, 228, -92, -94, -95, -95, -99, -81, -98, -95, -82, -95, -115,
    -95, -95, -95, -94, -95, -95, -97, -96, -52,
  ],
  fallbacks: [],
})

describe('egoNameFitSpec', () => {
  it('carries the name band in cqw of the card root', () => {
    const spec = egoNameFitSpec(KR_TABLE)

    expect(spec.max).toBeCloseTo(8.571, 4)
    expect(spec.min).toBeCloseTo(7.143, 4)
    expect(spec.step).toBeCloseTo(0.0143, 5)
  })

  it('carries the name box height, in cqw, as well as its width', () => {
    expect(egoNameFitSpec(KR_TABLE).height).toBeCloseTo(22.8892, 3)
  })

  it('measures against the name box, not the whole card', () => {
    expect(egoNameFitSpec(KR_TABLE).width).toBeCloseTo(51.429, 4)
  })

  it('keeps the band ordered', () => {
    const spec = egoNameFitSpec(KR_TABLE)

    expect(spec.max).toBeGreaterThan(spec.min)
    expect(EGO_NAME_CQW.letterSpacingEm).toBe(-0.02)
    expect(EGO_NAME_CQW.wordSpacingEm).toBe(-0.05)
  })
})

describe('EGO_CARD_LAYERS', () => {
  it('places the portrait window inside the card and the frame outside it', () => {
    expect(EGO_CARD_LAYERS.portraitWindow.rect).toEqual({
      left: 0.857,
      top: 0.667,
      width: 98.286,
      height: 98.667,
    })
    expect(EGO_CARD_LAYERS.frame.rect.left).toBeLessThan(0)
    expect(EGO_CARD_LAYERS.hoverRing.rect.left).toBeLessThan(EGO_CARD_LAYERS.frame.rect.left)
  })

  it('centres the sinner icon ring and its face on the card', () => {
    const ring = EGO_CARD_LAYERS.iconRing.rect
    const face = EGO_CARD_LAYERS.face.rect

    expect(ring.left + ring.width / 2).toBeCloseTo(50, 2)
    expect(face.left + face.width / 2).toBeCloseTo(50, 2)
    expect(ring.top).toBe(0)
  })

  it('centres the name box on the card', () => {
    const name = EGO_NAME_RECT

    expect(name.left + name.width / 2).toBeCloseTo(50, 2)
  })

  it('hangs the name plate over both edges', () => {
    const plate = EGO_CARD_LAYERS.namePlate.rect

    expect(plate.left).toBeLessThan(0)
    expect(plate.left + plate.width).toBeGreaterThan(100)
  })
})

const egoMeasure = createAdvanceMeasure(KR_TABLE, EGO_NAME_TRACKING)

function egoLines(name: string): string[] {
  return fitText(name, egoNameFitSpec(KR_TABLE), egoMeasure).lines
}

describe('the name block’s line metrics', () => {
  it('carries the node’s own line spacing, untouched by the face', () => {
    expect(egoNameFitSpec(KR_TABLE).lineSpacingEm).toBe(EGO_NAME_CQW.lineSpacing)
  })

  it('reads a line’s metrics off the faces that draw it', () => {
    const spec = egoNameFitSpec(KR_TABLE)

    expect(spec.metricsOf('눈부시지').ascender).toBeCloseTo(KR_TABLE.ascender, 6)
    expect(spec.metricsOf('泣淚]').ascender).toBeCloseTo(1.16, 6)
  })
})

describe('fitText over the game’s EGO names', () => {
  it.each([
    ['20310', '난 가위를 낼게, 너는?', ['난 가위를', '낼게, 너는?']],
    ['20507', '갈망-미르칼라', ['갈망-', '미르칼라']],
    ['21008', '오혈읍루 [汚血泣淚]', ['오혈읍루 [汚血', '泣淚]']],
    ['20809', '즉저살 [蝍蛆殺]', ['즉저살 [蝍蛆殺]']],
    ['20609', '영작오 [宁作吾]', ['영작오 [宁作', '吾]']],
    ['21101', '토 파토스 마토스', ['토 파토스', '마토스']],
    ['21001', '지식나무의 가지', ['지식나무의', '가지']],
    ['20502', '나사빠진 일격', ['나사빠진', '일격']],
    ['21209', '눈부시지 않은 영광', ['눈부시지', '않은 영광']],
  ])('breaks %s as the game does', (_id, name, expected) => {
    expect(egoLines(name)).toEqual(expected)
  })

  it('stops at the first size a hanja name’s two lines fit, never shrinking to one', () => {
    const spec = egoNameFitSpec(KR_TABLE)
    const fitted = fitText('영작오 [宁作吾]', spec, egoMeasure)

    expect(fitted.lines).toHaveLength(2)
    expect(fitted.fontSize).toBeCloseTo(8.1563, 4)
    expect(fitted.fontSize).toBeLessThan(spec.max)
  })
})

const jpMeasure = createAdvanceMeasure(JP_TABLE, EGO_NAME_TRACKING)

function egoJapaneseLines(name: string): string[] {
  return fitText(name, egoNameFitSpec(JP_TABLE), jpMeasure).lines
}

describe('fitText over the game’s Japanese EGO names', () => {
  it.each([
    ['20301', 'ラ・サングレ・デ・サンチョ', ['ラ・サングレ・', 'デ・サンチョ']],
    ['20309', '愛と憎悪の名の下に', ['愛と憎悪の名', 'の下に']],
    ['20310', '私はチョキを出すね、そっちは？', ['私はチョキを出', 'すね、そっちは？']],
    ['20307', '渇望-ミルカラ', ['渇望-ミルカラ']],
    ['11006', '紅籠', ['紅籠']],
    ['20103', '願いの石', ['願いの石']],
    ['20306', '電気哀鳴', ['電気哀鳴']],
    ['20204', '電信柱', ['電信柱']],
  ])('breaks %s as the game does', (_id, name, expected) => {
    expect(egoJapaneseLines(name)).toEqual(expected)
  })

  it('never opens a line on a middle dot or an ideographic comma', () => {
    for (const name of ['ラ・サングレ・デ・サンチョ', '私はチョキを出すね、そっちは？']) {
      for (const line of egoJapaneseLines(name).slice(1)) {
        expect(['・', '、']).not.toContain(line[0])
      }
    }
  })

  it('draws every one of these names at the top of the band', () => {
    const spec = egoNameFitSpec(JP_TABLE)

    expect(fitText('愛と憎悪の名の下に', spec, jpMeasure).fontSize).toBe(spec.max)
  })

  it('centres a Japanese line on its own face’s ink, not the Korean one', () => {
    expect(geometryCentreEm(JP_TABLE, '渇望-ミルカラ')).toBeCloseTo((0.854 - 0.105) / 2, 6)
    expect(geometryCentreEm(KR_TABLE, '갈망-미르칼라')).toBeCloseTo((0.835 - 0.176) / 2, 6)
  })
})

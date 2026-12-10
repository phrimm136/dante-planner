import { describe, it, expect } from 'vitest'

import { FontAdvanceTableSchema } from '@/shared/cardLayout'
import { StartBuffDataListSchema, colorRuns } from '@/shared/gameText'
import {
  StartBuffCardLayoutSchema,
  type StartBuffCardLayout,
  type TextElement,
} from '../../schemas/StartBuffCardSchemas'
import {
  costColor,
  fitElementText,
  fitSpace,
  layoutDescription,
  rectStyle,
  startBuffSlotSize,
  type TextRun,
} from '../startBuffCardLayout'
import { buffDescriptionText } from '../../components/startBuff/formatBuffDescription'
import capture from './__fixtures__/md7-plus2-capture-lines.json'

const CARD = StartBuffCardLayoutSchema.parse({
  prefab: '[Script]StartBuffCardUIWithLevel_MD7',
  root: { w: 415, h: 500 },
  canvas: {
    x: -20.162501454353333,
    y: -26.167475700378418,
    w: 472.6610014438629,
    h: 569.1430053710938,
  },
  elements: [
    {
      role: 'pane',
      path: '[CanvasGroup]Front/[Button]Panel/[Image]Panel',
      rect: { x: -9.307600021362305, y: -26.167475700378418, w: 450, h: 569.1430053710938 },
      shownWhen: 'always',
      image: {
        file: 'MainUI_MirrorDungeon7_2_0.webp',
        slice: null,
        pixelsPerUnit: 100,
        preserveAspect: true,
      },
    },
    {
      role: 'cost',
      path: '[CanvasGroup]Front/[Button]Panel/[Text]Cost',
      rect: {
        x: 371.4080047607422,
        y: -4.289957046508789,
        w: 67.63800048828125,
        h: 45.5620002746582,
      },
      shownWhen: 'always',
      text: {
        faces: { KR: 'ExcelsiorSans SDF', EN: 'ExcelsiorSans SDF', JP: 'ExcelsiorSans SDF' },
        fontSize: 36,
        autoSize: [18, 50],
        characterSpacing: 0,
        wordSpacing: 0,
        lineSpacing: 0,
        hAlign: 'left',
        vAlign: 'geometry',
        color: '#ebcaa2',
        wordWrap: true,
      },
    },
    {
      role: 'descViewport',
      path: '[CanvasGroup]Front/[Button]Panel/[ScrollView]Desc/Viewport',
      rect: {
        x: 28.292000651359558,
        y: 174.34601151943207,
        w: 370.49799942970276,
        h: 263.3800048828125,
      },
      shownWhen: 'always',
    },
    {
      role: 'desc',
      path: '[CanvasGroup]Front/[Button]Panel/[ScrollView]Desc/Viewport/[Text]Desc',
      rect: {
        x: 28.29231001442531,
        y: 174.34601151943207,
        w: 369.60899943113327,
        h: 191.47999572753906,
      },
      shownWhen: 'always',
      text: {
        faces: { KR: 'SCDream5 SDF', EN: 'Pretendard-Regular SDF', JP: 'HigashiOme-Gothic-C-1' },
        fontSize: 30,
        autoSize: [28, 30],
        characterSpacing: -3,
        wordSpacing: -5,
        lineSpacing: -10,
        hAlign: 'left',
        vAlign: 'top',
        color: '#e2d5d5',
        wordWrap: true,
      },
    },
  ],
  description: { fontSize: 30, bullet: { prefix: '• ', advanceEm: 0.51 }, source: 'capture' },
  cost: { color: '#ebcaa2', enhancedColor: '#f8c200', enhancedAboveLevel: 1, source: 'capture' },
  levelIcons: { '1': 'level-1.webp', '2': 'level-2.webp', source: 'capture' },
  levelButtons: { iconCounts: [1, 2], source: 'capture' },
  states: { source: 'capture' },
})

const KR_DESCRIPTION = FontAdvanceTableSchema.parse({
  face: 'SCDream5 SDF',
  source: 'SCDream5 SDF.json',
  ascender: 0.9,
  descender: 0.251,
  capLine: 0.78,
  lineHeight: 1.194,
  normalSpacingOffset: 0,
  averageAdvance: 0.942353,
  advances: {
    '32': 0.290938,
    '37': 0.886875,
    '40': 0.349062,
    '41': 0.35,
    '43': 0.585938,
    '44': 0.308125,
    '47': 0.475,
    '48': 0.615938,
    '49': 0.615938,
    '50': 0.615938,
    '51': 0.615938,
    '52': 0.615938,
    '53': 0.615938,
    '54': 0.615938,
    '55': 0.615938,
    '57': 0.615938,
    '58': 0.308125,
    '126': 0.581875,
    '183': 0.4,
    '44032': 0.96,
    '44033': 0.96,
    '44048': 0.96,
    '44050': 0.96,
    '44053': 0.96,
    '44060': 0.96,
    '44201': 0.96,
    '44208': 0.96,
    '44228': 0.96,
    '44256': 0.96,
    '44284': 0.96,
    '44552': 0.96,
    '44553': 0.96,
    '44592': 0.96,
    '45208': 0.96,
    '45230': 0.96,
    '45458': 0.96,
    '45716': 0.96,
    '45796': 0.96,
    '45800': 0.96,
    '45817': 0.96,
    '45824': 0.96,
    '45843': 0.96,
    '46020': 0.96,
    '46041': 0.96,
    '46104': 0.96,
    '46160': 0.96,
    '46300': 0.96,
    '46301': 0.96,
    '46304': 0.96,
    '46321': 0.96,
    '46972': 0.96,
    '47049': 0.96,
    '47112': 0.96,
    '47141': 0.96,
    '47196': 0.96,
    '47197': 0.96,
    '47308': 0.96,
    '47456': 0.96,
    '47532': 0.96,
    '47560': 0.96,
    '47564': 0.96,
    '47588': 0.96,
    '47732': 0.96,
    '47784': 0.96,
    '47785': 0.96,
    '47924': 0.96,
    '48152': 0.96,
    '48296': 0.96,
    '48324': 0.96,
    '48372': 0.96,
    '48708': 0.96,
    '48731': 0.96,
    '49345': 0.96,
    '49352': 0.96,
    '49436': 0.96,
    '49440': 0.96,
    '49457': 0.96,
    '49549': 0.96,
    '49688': 0.96,
    '49828': 0.96,
    '49849': 0.96,
    '49884': 0.96,
    '50500': 0.96,
    '50612': 0.96,
    '50619': 0.96,
    '50630': 0.96,
    '50640': 0.96,
    '50668': 0.96,
    '50689': 0.96,
    '50857': 0.96,
    '50868': 0.96,
    '50892': 0.96,
    '50948': 0.96,
    '50976': 0.96,
    '51004': 0.96,
    '51008': 0.96,
    '51012': 0.96,
    '51020': 0.96,
    '51032': 0.96,
    '51060': 0.96,
    '51064': 0.96,
    '51068': 0.96,
    '51077': 0.96,
    '51080': 0.96,
    '51089': 0.96,
    '51092': 0.96,
    '51109': 0.96,
    '51204': 0.96,
    '51216': 0.96,
    '51473': 0.96,
    '51613': 0.96,
    '52572': 0.96,
    '52636': 0.96,
    '52789': 0.96,
    '52840': 0.96,
    '52852': 0.96,
    '53076': 0.96,
    '53364': 0.96,
    '53372': 0.96,
    '53412': 0.96,
    '53469': 0.96,
    '53580': 0.96,
    '53804': 0.96,
    '53944': 0.96,
    '54032': 0.96,
    '54057': 0.96,
    '54532': 0.96,
    '54588': 0.96,
    '54616': 0.96,
    '54620': 0.96,
    '54633': 0.96,
    '54644': 0.96,
    '54788': 0.96,
    '54840': 0.96,
    '54868': 0.96,
    '54869': 0.96,
    '54924': 0.96,
    '54925': 0.96,
    '54943': 0.96,
  },
  inkTop: [
    0, 798, 896, 896, 616, 133, 878, 798, 785, 798, 798, 785, 785, 798, 785, 798, 561, 452, 492,
    848, 848, 848, 848, 848, 848, 848, 848, 848, 832, 848, 837, 837, 848, 848, 848, 842, 842, 848,
    848, 848, 848, 848, 832, 837, 848, 837, 832, 837, 837, 837, 848, 848, 848, 848, 832, 837, 832,
    837, 848, 848, 848, 848, 848, 832, 837, 837, 848, 848, 848, 832, 848, 848, 848, 848, 848, 848,
    848, 842, 842, 837, 842, 848, 848, 848, 854, 854, 848, 848, 854, 849, 849, 848, 848, 848, 842,
    849, 849, 849, 848, 848, 854, 854, 854, 854, 848, 848, 848, 848, 848, 837, 837, 874, 880, 880,
    874, 848, 832, 837, 837, 848, 848, 848, 837, 832, 848, 848, 832, 848, 874, 874, 874, 874, 874,
    880, 874, 874, 874, 874, 874,
  ],
  inkBottom: [
    0, -12, -119, -119, 116, -128, -103, -12, 1, 1, -12, 1, -12, -12, 1, -12, 1, 281, 358, -59, -74,
    -68, -72, -80, -59, -74, -68, -59, -19, -59, -68, -68, -59, -59, -68, -68, -63, -59, -63, -80,
    -59, -69, -19, -85, -59, -74, -19, -74, -63, -85, -59, -80, -59, -74, -19, -74, -19, -68, -59,
    -59, -63, -59, -63, -19, -74, -74, -63, -68, -68, -19, -59, -68, -80, -59, -59, -63, -80, -74,
    -74, -19, -85, -59, -59, -59, -68, -72, -59, -59, -80, -85, -63, -60, -60, -69, -19, -63, -68,
    -68, -59, -59, -63, -68, -68, -69, -74, -63, -80, -63, -68, -85, -85, -59, -68, -85, -68, -59,
    -19, -68, -68, -59, -74, -59, -74, -19, -63, -74, -19, -59, -59, -63, -68, -59, -63, -19, -59,
    -74, -59, -74, -69,
  ],
  fallbacks: [],
})

const KR_COST = FontAdvanceTableSchema.parse({
  face: 'ExcelsiorSans SDF',
  source: 'ExcelsiorSans SDF.json',
  ascender: 0.759766,
  descender: -0.240234,
  capLine: 0.6875,
  lineHeight: 0.719727,
  normalSpacingOffset: 0,
  averageAdvance: 0.364519,
  advances: {
    '48': 0.394043,
    '49': 0.26416,
    '50': 0.39502,
    '51': 0.39502,
    '52': 0.395996,
    '53': 0.394043,
    '54': 0.394043,
    '55': 0.339844,
    '56': 0.39502,
    '57': 0.394043,
  },
  inkTop: [694, 694, 694, 694, 694, 694, 694, 694, 694, 694],
  inkBottom: [0, 0, 0, 0, 0, 0, 0, 0, 0, 0],
  fallbacks: [],
})

const CAPTURED_TEXTS: Record<string, string> = {
  '300':
    '• 시작 <color=#dd0000>코스트</color> <color=#f8c200>+250</color>\n• <color=#dd0000>테마팩</color> 목록 +1\n• <color=#dd0000>상점 기프트</color> 목록 +1\n• <color=#dd0000>상점 일반 새로고침</color> <color=#f8c200>2회</color> 무료',
  '301':
    '• 층 이동 시, 보유 <color=#dd0000>코스트</color> <color=#f8c200>30%</color> 증가 (최대 <color=#f8c200>150</color>)\n• <color=#dd0000>기프트 판매 비용</color> <color=#f8c200>100%</color> 증가 (상점별 1회)',
  '302':
    '• <color=#dd0000>테마팩</color> 목록 +1\n• <color=#dd0000>테마팩 새로고침</color> 횟수 <color=#f8c200>+4</color>\n• 기록 없는 테마팩 선택 시, 모든 <color=#dd0000>인격 레벨</color> +3 (최대 9)\n• <color=#f8c200>테마팩 도감의 테마팩이 45개 이상 해금되어 있으면, 합 위력 증가 2 얻음</color>',
  '303':
    '• 시작 <color=#dd0000>코스트</color> <color=#f8c200>+700</color>\n• 시작 <color=#dd0000>기프트</color> 수 +1\n• <color=#f8c200>전투 보상 카드에서 별빛 선택 시, 코스트 +150</color>',
  '304':
    '• <color=#dd0000>상점 기프트</color> 목록 +1\n• 전투 보상 <color=#dd0000>코스트</color> <color=#f8c200>+40%</color>\n• 상점에서 <color=#dd0000>높은 등급 기프트 등장 확률 상승</color>\n• <color=#f8c200>상점 입장 시, 보유한 기프트 등급 합계만큼 코스트 획득 (최대 150)</color>',
  '305':
    '• <color=#dd0000>상점 키워드 새로고침</color> <color=#f8c200>2회</color> 무료\n• 1층 입장 시, 무작위 1등급 <color=#dd0000>기프트</color> <color=#f8c200>3개</color> 획득\n• <color=#f8c200>강화 상점 등장 확률 +25%</color>',
  '306':
    '• 1층 입장 시, <color=#dd0000>인격 레벨</color> +3\n• <color=#f8c200>6층 입장 시, 인격 레벨 +3</color>\n• 층 클리어 시, <color=#dd0000>인격 레벨</color> +1 (최대 <color=#f8c200>9</color>)',
  '307':
    '• <color=#dd0000>속도 최댓값</color> <color=#f8c200>+3</color>\n• <color=#dd0000>합 위력 증가</color> <color=#f8c200>2</color> 얻음\n• <color=#dd0000>피해량 증가</color> <color=#f8c200>2</color> 얻음\n• <color=#dd0000>보호</color> <color=#f8c200>2</color> 얻음',
  '308':
    '• 상점 입장 시, <color=#dd0000>합성 · 판매용 기프트</color> 1개 획득\n<color=#f8c200>· 5층 이하 : 2~3등급\n· 6층 이상 : 3~4등급</color>\n• 3<color=#f8c200>/5/7층</color> 입장 시, <color=#f8c200>선택한 키워드</color>의 무작위 <color=#f8c200>4등급</color> <color=#dd0000>기프트</color> 1개 획득\n• 합성 시, 합성 결과(3등급 이상)보다 <color=#f8c200>한 단계</color> 낮은 무작위 <color=#dd0000>기프트</color> 획득 (상점별 1회)',
  '309':
    '• <color=#dd0000>테마팩</color> 목록 +1\n• 시작 <color=#dd0000>기프트</color> 수 +1\n• 입장 시, 선택한 키워드의 무작위 3등급 <color=#dd0000>기프트</color> 중 <color=#f8c200>3개 선택</color>하여 획득 (해당 등급 없을 시, 낮은 등급 출현)\n• 입장 시, <color=#dd0000>어두운 잔영, <color=#f8c200>아스라한 잔영, 빛나는 잔영</color></color> 각각 1개 획득',
}

function textOf(layout: StartBuffCardLayout, role: TextElement['role']): TextElement {
  const found = layout.elements.find(
    (element): element is TextElement => element.role === role && 'text' in element,
  )
  if (found === undefined) throw new Error(`${layout.prefab} has no ${role} text`)
  return found
}

const CAPTURE_LINES = capture.lines as Record<string, string[]>
const CUT_BY_VIEWPORT = ['308', '309']

function descriptionOf(id: string) {
  const text = CAPTURED_TEXTS[id]
  if (text === undefined) throw new Error(`no captured text for buff ${id}`)
  return layoutDescription(colorRuns(text), CARD, KR_DESCRIPTION)
}

function lineTexts(lines: TextRun[][]): string[] {
  return lines.map((line) => line.map((run) => run.text).join(''))
}

function cqwValue(length: unknown): number {
  return Number.parseFloat(String(length))
}

describe('layoutDescription against the in-game MD7 ++ capture', () => {
  it.each(Object.keys(CAPTURE_LINES))('lays out buff %s as the game does', (id) => {
    const expected = CAPTURE_LINES[id] ?? []
    const lines = lineTexts(descriptionOf(id).lines)
    const compared = CUT_BY_VIEWPORT.includes(id) ? lines.slice(0, expected.length) : lines

    expect(compared).toEqual(expected)
  })

  it('starts the line after the last captured 308 line below the viewport', () => {
    const description = descriptionOf('308')
    const lines = lineTexts(description.lines)
    const lastVisible = lines.indexOf('• 합성 시, 합성 결과(3등급')
    const desc = CARD.desc
    const viewport = CARD.viewport
    const inkTop = (index: number) =>
      desc.rect.y -
      viewport.y +
      (description.baselines[index] ?? 0) -
      KR_DESCRIPTION.capLine * description.fontSize

    expect(lastVisible).toBe(7)
    expect(inkTop(lastVisible)).toBeLessThan(viewport.h)
    expect(inkTop(lastVisible + 1)).toBeGreaterThan(viewport.h)
    expect(description.overflows).toBe(true)
  })

  it('keeps the localized line break after the 308 gift line', () => {
    const lines = lineTexts(descriptionOf('308').lines)

    expect(lines[lines.indexOf('기프트 1개 획득') + 1]).toBe('· 5층 이하 : 2~3등급')
  })

  it('keeps the colour runs of the localized text', () => {
    const line = descriptionOf('308').lines[2] ?? []

    expect(line).toEqual([{ text: '· 5층 이하 : 2~3등급', color: '#f8c200' }])
  })

  it.each(Object.keys(CAPTURE_LINES))('draws buff %s at the captured font size', (id) => {
    expect(descriptionOf(id).fontSize).toBe(capture.descriptionFontSizeUnits)
  })
})

describe('description text model', () => {
  const [buff] = Object.values(
    StartBuffDataListSchema.parse({
      '309': {
        level: 3,
        baseId: 109,
        cost: 30,
        localizeId: 'buff_title_109',
        effects: [{ type: 'ThemePackListUp', value: 1, isTypoExist: false }],
        uiConfig: { iconSpriteId: 'icon_109' },
      },
    }),
  )
  const names = { ThemePackListUp: '<color=#dd0000>테마팩</color> 목록 +{0}' }

  it('prefixes a single effect once', () => {
    if (buff === undefined) throw new Error('the spec has no buff')
    const text = buffDescriptionText(buff.effects, names, CARD.description.bullet.prefix)

    expect(text).toBe('• <color=#dd0000>테마팩</color> 목록 +1')
    expect(text.split('•')).toHaveLength(2)
  })

  it('lays out no lines for an empty effect list', () => {
    const text = buffDescriptionText([], names, CARD.description.bullet.prefix)

    expect(layoutDescription(colorRuns(text), CARD, KR_DESCRIPTION).lines).toEqual([])
  })
})

describe('cost', () => {
  it.each([
    [1, '#ebcaa2'],
    [2, '#f8c200'],
    [3, '#f8c200'],
  ])('colours a level %i cost %s', (level, color) => {
    expect(costColor(CARD, level)).toBe(color)
  })

  it('draws 30 and 180 at the same size, 50 units', () => {
    const cost = textOf(CARD, 'cost')

    expect(fitElementText('30', cost, KR_COST)).toEqual({ fontSize: 50, lines: ['30'] })
    expect(fitElementText('180', cost, KR_COST)).toEqual({ fontSize: 50, lines: ['180'] })
  })
})

describe('geometry', () => {
  function pane(layout: StartBuffCardLayout) {
    const found = layout.elements.find((element) => element.role === 'pane')
    if (found === undefined) throw new Error('no pane')
    return found
  }

  it('places the pane at its layout rect relative to the canvas', () => {
    const space = fitSpace(CARD.canvas, startBuffSlotSize(CARD.canvas))
    const rect = pane(CARD).rect
    const style = rectStyle(rect, space)
    const unit = 100 / CARD.canvas.w

    expect(cqwValue(style.left)).toBeCloseTo((rect.x - CARD.canvas.x) * unit, 3)
    expect(cqwValue(style.width)).toBeCloseTo(rect.w * unit, 3)
    expect(cqwValue(style.top)).toBeCloseTo(space.topCqw + (rect.y - CARD.canvas.y) * unit, 3)
  })
})

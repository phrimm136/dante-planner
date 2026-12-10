import { describe, it, expect, vi } from 'vitest'
import { render, screen } from '@testing-library/react'

import { FontAdvanceTableSchema } from '@/shared/cardLayout'
import { identityNameLines, nameLinePitch } from '../../lib/cardLayout'
import { IdentityName } from '../IdentityName'
import { asIdentityId } from '@/test-utils/fixtures'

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
    '45': 0.4375,
    '48': 0.675858,
    '49': 0.458946,
    '57': 0.68076,
    '66': 0.63174,
    '78': 0.729473,
    '80': 0.61826,
    '82': 0.681679,
    '84': 0.693321,
    '97': 0.601716,
    '98': 0.641544,
    '101': 0.628064,
    '104': 0.599571,
    '105': 0.333027,
    '108': 0.341912,
    '109': 0.928615,
    '110': 0.594669,
    '111': 0.678615,
    '114': 0.454963,
    '116': 0.484375,
    '117': 0.601716,
    '118': 0.653186,
  },
  inkTop: [
    0, 424, 753, 739, 771, 736, 727, 727, 727, 727, 518, 770, 521, 763, 762, 758, 503, 503, 521,
    519, 664, 497, 511,
  ],
  inkBottom: [
    0, 260, -69, -46, -57, -54, -53, -53, -54, -53, -62, -66, -75, -60, -60, -64, -54, -54, -72,
    -66, -74, -67, -52,
  ],
  fallbacks: [],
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
    '46': 0.351103,
    '58': 0.351103,
    '69': 0.630055,
    '71': 0.732996,
    '79': 0.785846,
    '12394': 0.802849,
    '12488': 0.721048,
    '12508': 0.765165,
    '12511': 0.729779,
    '12525': 0.789062,
    '12540': 0.560202,
    '21427': 1.0,
    '21696': 1.0,
    '24764': 1.0,
    '31899': 1.0,
  },
  inkTop: [167, 532, 705, 718, 718, 742, 746, 860, 703, 691, 375, 861, 855, 855, 855],
  inkBottom: [-54, -54, -40, -54, -54, -100, -92, -84, -76, -41, 218, -101, -99, -95, -95],
  fallbacks: [],
})

const language = { current: 'KR' }

vi.mock('react-i18next', async (importOriginal) => ({
  ...(await importOriginal<typeof import('react-i18next')>()),
  useTranslation: () => ({ t: (key: string) => key, i18n: { language: language.current } }),
}))

vi.mock('@/shared/cardLayout', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/shared/cardLayout')>()),
  useFontAdvances: () => (language.current === 'JP' ? JP_TABLE : KR_TABLE),
}))

vi.mock('../../hooks/useIdentityListData', () => ({
  useIdentityListI18n: () => ({
    '10101': 'The Blue - Reverberation',
    '10201': 'Plain Name',
    '10110': 'ロボトミーE.G.O::\n厳粛な哀悼',
  }),
}))

describe('IdentityName', () => {
  it('falls back to the id when the language pack has no name', () => {
    language.current = 'KR'
    render(<IdentityName id={asIdentityId('10999')} />)

    expect(screen.getByText('10999')).toBeInTheDocument()
  })

  it('draws the name in the language display face at that language’s line pitch', () => {
    language.current = 'KR'
    const { container } = render(<IdentityName id={asIdentityId('10201')} />)
    const name = container.querySelector('.text-identity-name') as HTMLElement

    expect(name.style.fontFamily).toBe('var(--font-kotra)')
    expect(Number(name.style.lineHeight)).toBeCloseTo(nameLinePitch(KR_TABLE, 'KR'), 6)
  })

  it('draws one span per line the advance table breaks the name into', () => {
    language.current = 'JP'
    const { container } = render(<IdentityName id={asIdentityId('10110')} />)
    const lines = [...container.querySelectorAll('[data-testid="identity-name-line"]')]

    expect(lines.map((line) => line.textContent)).toEqual(
      identityNameLines('ロボトミーE.G.O::\n厳粛な哀悼', JP_TABLE),
    )
    expect(lines.map((line) => line.textContent)).toEqual(['ロボトミーE.G.O::', '厳粛な哀悼'])
  })

  it('leaves no line for the browser to wrap', () => {
    language.current = 'JP'
    const { container } = render(<IdentityName id={asIdentityId('10110')} />)

    for (const line of container.querySelectorAll('[data-testid="identity-name-line"]')) {
      expect((line as HTMLElement).style.whiteSpace).toBe('nowrap')
    }
  })

  it('breaks a Latin name where the advance table breaks it, not where the browser would', () => {
    language.current = 'KR'
    const { container } = render(<IdentityName id={asIdentityId('10101')} />)
    const lines = [...container.querySelectorAll('[data-testid="identity-name-line"]')]

    expect(lines.map((line) => line.textContent)).toEqual(
      identityNameLines('The Blue - Reverberation', KR_TABLE),
    )
  })
})

describe('IdentityName text rendering', () => {
  it('marks its root as game text', () => {
    language.current = 'KR'
    const { container } = render(<IdentityName id={asIdentityId('10201')} />)

    expect(container.firstElementChild).toHaveClass('game-text')
  })
})

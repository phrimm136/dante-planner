import { describe, it, expect, beforeEach, vi } from 'vitest'
import { waitFor } from '@testing-library/react'

import i18n from '@/lib/i18n'
import { renderWithProviders } from '@/test-utils/renderWithProviders'
import { EngagementRowSchema, type BuffGrant } from '../../../schemas/BattleDetailSchemas'
import { BattleStageEffects } from '../BattleStageEffects'

const keywordText = (name: string) => ({ name, desc: '', iconId: null, buffType: 'Neutral' })

vi.mock(import('@/shared/gameText'), async (importOriginal) => ({
  ...(await importOriginal()),
  useBattleKeywords: () => ({
    data: {
      FragmentOfHope: keywordText('Fragment of Hope'),
      UnfinishedDream: keywordText('Unfinished Dream'),
    },
  }),
}))

function stageGrant(keywordId: string, derivable: boolean): BuffGrant {
  return {
    buffId: 1,
    keywordId,
    target: 'enemy',
    stack: 1,
    derivable,
    source: { kind: 'stageScript', class: 'StageScript_Test' },
  }
}

beforeEach(async () => {
  await i18n.changeLanguage('EN')
})

describe('BattleStageEffects', () => {
  it('shows only the grant no spawned unit explains', async () => {
    const row = EngagementRowSchema.parse({
      stage: 'storybattle-test.json#1',
      case: 'story',
      label: [],
      level: 30,
      unit: 1000,
      wave: 1,
      spawn: '',
      hidden: false,
      stageScripts: [],
      mapName: 'Map',
      rowParts: [],
      facts: {
        generatedParts: [],
        phaseUnits: [],
        summons: [],
        buffGrants: [stageGrant('FragmentOfHope', true), stageGrant('UnfinishedDream', false)],
      },
      coUnits: [],
    })
    const { container } = renderWithProviders(<BattleStageEffects row={row} startBuffs={[]} />)

    await waitFor(() =>
      expect(container.querySelector('[data-testid="battle-stage-effects"]')).not.toBeNull(),
    )
    expect(
      [...container.querySelectorAll('[data-keyword-id]')].map((card) =>
        card.getAttribute('data-keyword-id'),
      ),
    ).toEqual(['UnfinishedDream'])
  })
})

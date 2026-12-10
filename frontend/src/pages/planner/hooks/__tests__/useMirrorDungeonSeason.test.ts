import { describe, it, expect } from 'vitest'
import { PLANNER_CONFIG } from '@/lib/constants'
import { validateData } from '@/lib/validation'
import { createTestQueryClient } from '@/test-utils/queryClient'
import { mirrorDungeonSeasonSchema } from '../../schemas/MirrorDungeonSchemas'
import { mirrorDungeonQueryOptions } from '../useMirrorDungeonSeason'

describe('mirrorDungeonQueryOptions', () => {
  it.each([...PLANNER_CONFIG.mdAvailableVersions])(
    'loads the season file of MD%i as that season',
    async (version) => {
      const season = await createTestQueryClient().fetchQuery(mirrorDungeonQueryOptions(version))

      expect(season.version).toBe(version)
    },
  )

  it('rejects a season file whose version is not the requested one', () => {
    const md6Season = { version: 6, identityMaxLevel: 55, nameLocalizeId: 'season_6' }

    expect(() =>
      validateData(md6Season, mirrorDungeonSeasonSchema(7), 'mirrorDungeon/md7'),
    ).toThrow('[mirrorDungeon/md7] Validation failed')
  })
})

import { describe, expect, it } from 'vitest'

import { EnemyIdSchema } from '@/shared/gameData'

import {
  BattleNameEntrySchema,
  BattleSpriteSchema,
  SpritePlacementSchema,
} from '../BattleSpecSchemas'
import { EnemyNameListSchema, EnemySpecListSchema } from '../EnemySchemas'

const PLACED_SPRITE = {
  file: '8041_BrassBullAppearance.webp',
  feetY: 992.97,
  ppu: 240,
  width: 1946,
  height: 1120,
  anchorX: 973.74,
  massBox: [232, 137, 1611, 934],
  centroid: [909.57, 501.28],
  drawnBox: [10, 10, 1890, 1111],
  anchorY: -112.23,
}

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

describe('battle spec entries', () => {
  it('reads the sprite measures of a placed sprite', () => {
    const specs = EnemySpecListSchema.parse({ '8041': rawSpec({ sprite: PLACED_SPRITE }) })
    expect(specs[EnemyIdSchema.parse('8041')]?.sprite).toEqual(PLACED_SPRITE)
  })

  it('reads the copied identity of an envy-sin card, and none on another card', () => {
    const specs = EnemySpecListSchema.parse({
      '1099': rawSpec({ personalityId: 10302 }),
      '8041': rawSpec({}),
    })
    expect(specs[EnemyIdSchema.parse('1099')]?.personalityId).toBe(10302)
    expect(specs[EnemyIdSchema.parse('8041')]?.personalityId).toBeUndefined()
  })

  it('rejects a placed sprite without its measures', () => {
    const { massBox: _massBox, ...unmeasured } = PLACED_SPRITE
    expect(SpritePlacementSchema.safeParse(unmeasured).success).toBe(false)
    expect(BattleSpriteSchema.safeParse(unmeasured).success).toBe(false)
  })

  it('reads a sprite that ships only its file', () => {
    expect(BattleSpriteSchema.parse({ file: '9999.webp' })).toEqual({ file: '9999.webp' })
  })
})

describe('battle name entries', () => {
  it('reads every other unit name of a card as an alias', () => {
    const names = EnemyNameListSchema.parse({
      '8395': { name: '이발사', aliases: ['???', '굴절된 이발사'] },
    })
    expect(names['8395']?.aliases).toEqual(['???', '굴절된 이발사'])
  })

  it('requires the alias list', () => {
    expect(BattleNameEntrySchema.safeParse({ name: '이발사' }).success).toBe(false)
    expect(BattleNameEntrySchema.parse({ name: '이발사', aliases: [] }).aliases).toEqual([])
  })
})

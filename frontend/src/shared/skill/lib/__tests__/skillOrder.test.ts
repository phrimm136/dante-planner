import { describe, it, expect } from 'vitest'

import { SkillMapSchema } from '@/shared/gameData'
import { orderEgoSkills, orderIdentitySkills } from '../skillOrder'

function entryOf(skillType: string, skillTier: number, defType: string) {
  return {
    skillTier,
    skillType,
    importanceLevel: 0,
    mpUsage: 0,
    isArea: false,
    levels: [
      {
        level: 1,
        defType,
        attributeType: 'AMBER',
        atkType: 'PENETRATE',
        defaultValue: 3,
        targetNum: 1,
        skillLevelCorrection: 0,
        coins: [],
        coinString: '',
      },
    ],
  }
}

describe('orderIdentitySkills', () => {
  it('orders attack before defense, then by tier, then by id', () => {
    const skills = SkillMapSchema.parse({
      '1031008': entryOf('SKILL', 3, 'GUARD'),
      '1031004': entryOf('SKILL', 3, 'COUNTER'),
      '1031007': entryOf('SKILL', 3, 'ATTACK'),
      '1031003': entryOf('SKILL', 3, 'ATTACK'),
      '1031006': entryOf('SKILL', 2, 'ATTACK'),
      '1031002': entryOf('SKILL', 2, 'ATTACK'),
      '1031005': entryOf('SKILL', 1, 'ATTACK'),
      '1031001': entryOf('SKILL', 1, 'ATTACK'),
    })
    expect(orderIdentitySkills(skills).map((skill) => skill.id)).toEqual([
      '1031001',
      '1031005',
      '1031002',
      '1031006',
      '1031003',
      '1031007',
      '1031004',
      '1031008',
    ])
  })
})

describe('orderEgoSkills', () => {
  it('orders awaken before erosion', () => {
    const skills = SkillMapSchema.parse({
      '2010211': entryOf('EGO_EROSION', 1, 'ATTACK'),
      '2010221': entryOf('EGO_AWAKEN', 1, 'ATTACK'),
    })
    expect(orderEgoSkills(skills).map((skill) => skill.id)).toEqual(['2010221', '2010211'])
  })

  it('orders by id within a skill type and puts other types last', () => {
    const skills = SkillMapSchema.parse({
      '2010299': entryOf('SKILL', 1, 'ATTACK'),
      '2010231': entryOf('EGO_EROSION', 1, 'ATTACK'),
      '2010212': entryOf('EGO_AWAKEN', 1, 'ATTACK'),
      '2010211': entryOf('EGO_AWAKEN', 1, 'ATTACK'),
    })
    expect(orderEgoSkills(skills).map((skill) => skill.id)).toEqual([
      '2010211',
      '2010212',
      '2010231',
      '2010299',
    ])
  })
})

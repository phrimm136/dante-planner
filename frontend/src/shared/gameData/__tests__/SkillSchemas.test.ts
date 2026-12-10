import { describe, it, expect } from 'vitest'

import { SkillEntrySchema, skillMapWithRetiredKeys } from '../schemas/SkillSchemas'

const IdentitySkills = skillMapWithRetiredKeys(['skill1', 'skill2', 'skill3', 'skillDef'])

const skill = {
  skillTier: 1,
  skillType: 'SKILL',
  importanceLevel: 0,
  mpUsage: 0,
  isArea: false,
  levels: [
    {
      level: 1,
      defType: 'ATTACK',
      attributeType: 'AMBER',
      atkType: 'PENETRATE',
      defaultValue: 3,
      targetNum: 1,
      skillLevelCorrection: 3,
      coins: [{ scale: 3, operator: 'ADD', grade: 1, color: 'GOLD', special: false }],
      coinString: 'C',
    },
  ],
}

const skills = {
  '1031001': skill,
  '1031005': skill,
  skill1: [{ id: '1031001' }],
  skillDef: [],
}

describe('skillMapWithRetiredKeys', () => {
  it('drops the retired keys and keeps every skill entry', () => {
    expect(Object.keys(IdentitySkills.parse(skills)).sort()).toEqual(['1031001', '1031005'])
  })

  it('accepts a record without the retired keys', () => {
    const { skill1: _1, skillDef: _4, ...map } = skills
    expect(IdentitySkills.safeParse(map).success).toBe(true)
  })

  it('rejects a key that is not a skill id', () => {
    expect(IdentitySkills.safeParse({ ...skills, skill4: skill }).success).toBe(false)
  })
})

describe('SkillEntrySchema', () => {
  it('accepts the minimal entry the cases below vary', () => {
    expect(SkillEntrySchema.safeParse(skill).success).toBe(true)
  })

  it('rejects an entry without levels', () => {
    expect(SkillEntrySchema.safeParse({ ...skill, levels: [] }).success).toBe(false)
  })

  it('rejects a linked part type outside AB_PART_TYPE', () => {
    expect(SkillEntrySchema.safeParse({ ...skill, linkedPartTypes: ['BODY'] }).success).toBe(true)
    expect(SkillEntrySchema.safeParse({ ...skill, linkedPartTypes: ['WING'] }).success).toBe(false)
  })

  it('rejects an unknown field', () => {
    expect(SkillEntrySchema.safeParse({ ...skill, slot: 1 }).success).toBe(false)
  })
})

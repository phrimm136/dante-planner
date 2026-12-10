import { describe, it, expect } from 'vitest'

import { SkillEntrySchema } from '@/shared/gameData'
import { selectSkillLevel, toSkillCardData } from '../skillLevel'

function levelOf(level: number, operator = 'ADD') {
  return {
    level,
    defType: 'ATTACK',
    attributeType: 'AMBER',
    atkType: 'PENETRATE',
    defaultValue: 3,
    targetNum: 1,
    skillLevelCorrection: 3,
    coins: [{ scale: 12, operator, grade: 1, color: 'GOLD', special: false }],
    coinString: 'C',
  }
}

function entryOf(levels: ReturnType<typeof levelOf>[], mpUsage = 0) {
  return SkillEntrySchema.parse({
    skillTier: 1,
    skillType: 'SKILL',
    importanceLevel: 0,
    mpUsage,
    isArea: false,
    levels,
  })
}

const sparse = entryOf([levelOf(1), levelOf(3), levelOf(4), levelOf(5)])
const fromThree = entryOf([levelOf(3), levelOf(4)])

describe('selectSkillLevel', () => {
  it('takes the greatest defined level not above the tier', () => {
    expect(selectSkillLevel(sparse.levels, 2)).toEqual({ level: sparse.levels[0], isLocked: false })
    expect(selectSkillLevel(sparse.levels, 4)).toEqual({ level: sparse.levels[2], isLocked: false })
    expect(selectSkillLevel(sparse.levels, 5)).toEqual({ level: sparse.levels[3], isLocked: false })
  })

  it('takes the exact level when the tier defines one', () => {
    expect(selectSkillLevel(fromThree.levels, 3).level.level).toBe(3)
    expect(selectSkillLevel(fromThree.levels, 4).level.level).toBe(4)
  })

  it('shows the lowest defined level, locked, when no level is at or below the tier', () => {
    expect(selectSkillLevel(fromThree.levels, 1)).toEqual({
      level: fromThree.levels[0],
      isLocked: true,
    })
    expect(selectSkillLevel(fromThree.levels, 2)).toEqual({
      level: fromThree.levels[0],
      isLocked: true,
    })
  })
})

describe('toSkillCardData', () => {
  it('reads the entry fields and the level values', () => {
    const entry = entryOf([levelOf(1)], 20)
    expect(toSkillCardData(entry, entry.levels[0])).toEqual({
      attributeType: 'AMBER',
      atkType: 'PENETRATE',
      defaultValue: 3,
      scale: 12,
      skillLevelCorrection: 3,
      targetNum: 1,
      mpUsage: 20,
    })
  })

  it('negates the coin power of a subtracting coin', () => {
    const entry = entryOf([levelOf(1, 'SUB')])
    expect(toSkillCardData(entry, entry.levels[0]).scale).toBe(-12)
  })
})

import { describe, it, expect } from 'vitest'

import assistant400041 from '@static/data/assistant/400041.json'
import assistant400041EN from '@static/i18n/EN/assistant/400041.json'
import assistant400041KR from '@static/i18n/KR/assistant/400041.json'
import {
  AssistantDataSchema,
  BattleEntityI18nSchema,
  BattlePhaseSchema,
  EngagementRowSchema,
  type BattleKit,
  type BattlePhase,
  type EngagementRow,
} from '../../schemas/BattleDetailSchemas'
import {
  activePhase,
  defaultFormKey,
  formsLocked,
  rowFormKeys,
  selectedFormKey,
} from '../battleForms'
import type { BattleForm } from '../battleVocabulary'

function phaseOf(id: number, file: string): BattlePhase {
  return BattlePhaseSchema.parse({
    id,
    spriteId: String(id),
    sprite: { file },
    hp: { defaultStat: 100, incrementByLevel: 5 },
    battleKeywordList: [],
    skills: {},
    passives: {},
    sanity: { hasSanity: false },
  })
}

function rowOf(forms?: BattleForm[]): EngagementRow {
  return EngagementRowSchema.parse({
    stage: 'storybattle-test.json#1',
    case: 'story',
    label: [],
    level: 30,
    unit: 400041,
    wave: 1,
    spawn: '',
    hidden: false,
    stageScripts: [],
    mapName: 'Map',
    rowParts: [],
    facts: { generatedParts: [], phaseUnits: [], summons: [], buffGrants: [] },
    coUnits: [],
    ...(forms === undefined ? {} : { forms }),
  })
}

const basePhase = phaseOf(400041, 'base.webp')
const formPhases = {
  base: phaseOf(400041, 'form-base.webp'),
  shoes: phaseOf(400041, 'form-shoes.webp'),
  cape: phaseOf(400041, 'form-cape.webp'),
}
const kit: BattleKit = {
  phases: [basePhase],
  forms: (['base', 'shoes', 'cape'] as const).map((key) => ({
    key,
    giftIds: [],
    phase: formPhases[key],
  })),
}

describe('row forms', () => {
  it.each([['base'], ['shoes'], ['cape']] as const)('locks a row of %s alone on it', (form) => {
    const row = rowOf([form])
    expect(rowFormKeys(row)).toEqual([form])
    expect(formsLocked(row)).toBe(true)
    expect(defaultFormKey(row)).toBe(form)
  })

  it.each([[['base', 'shoes', 'cape']], [['base', 'shoes']], [['shoes', 'cape']]] as const)(
    'enables the forms %j a row can be fought in',
    (forms) => {
      const row = rowOf([...forms])
      expect(rowFormKeys(row)).toEqual(forms)
      expect(formsLocked(row)).toBe(false)
      expect(defaultFormKey(row)).toBe(forms[0])
    },
  )

  it('holds a row with no form data on the first phase of its kit', () => {
    const row = rowOf()
    const plain: BattleKit = { phases: [basePhase] }
    expect(rowFormKeys(row)).toEqual([])
    expect(defaultFormKey(row)).toBeUndefined()
    expect(activePhase(plain, row, 0, undefined)).toBe(basePhase)
  })
})

describe('form phases', () => {
  const optional = rowOf(['base', 'shoes', 'cape'])

  it.each([['base'], ['shoes'], ['cape']] as const)(
    'activates the form phase of the selected form %s',
    (form) => {
      expect(activePhase(kit, optional, 0, form)).toBe(formPhases[form])
    },
  )

  it('falls back to the row default when the selected form is not allowed', () => {
    const fixed = rowOf(['shoes'])
    expect(selectedFormKey(fixed, 'cape')).toBe('shoes')
    expect(activePhase(kit, fixed, 0, 'cape')).toBe(formPhases.shoes)
  })
})

describe('shipped form names', () => {
  const forms = AssistantDataSchema.parse(assistant400041).units['400041']?.forms ?? []

  it.each([
    ['KR', assistant400041KR],
    ['EN', assistant400041EN],
  ])('names in %s every form the 400041 kit ships', (_, raw) => {
    const formNames =
      BattleEntityI18nSchema.parse(raw).units['400041']?.phases?.['400041']?.formNames
    expect(forms.length).toBeGreaterThan(0)
    expect(forms.filter((form) => (formNames?.[form.key] ?? '') === '')).toEqual([])
  })
})

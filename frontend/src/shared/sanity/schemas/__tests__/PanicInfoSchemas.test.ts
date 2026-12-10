import { existsSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'

import panicInfoCN from '@static/i18n/CN/panicInfo.json'
import panicInfoEN from '@static/i18n/EN/panicInfo.json'
import panicInfoJP from '@static/i18n/JP/panicInfo.json'
import panicInfoKR from '@static/i18n/KR/panicInfo.json'
import { PanicInfoEntrySchema, PanicInfoSchema } from '../PanicInfoSchemas'

const entry = { name: 'Tremor', lowMoraleDesc: '', panicDesc: 'Does not act.', iconId: 9999 }

describe('PanicInfoEntrySchema', () => {
  it('accepts an entry with a flavor line', () => {
    expect(PanicInfoEntrySchema.parse({ ...entry, flavor: 'My hands shake...' }).flavor).toBe(
      'My hands shake...',
    )
  })

  it('accepts an entry without a flavor line', () => {
    expect(PanicInfoEntrySchema.parse(entry).flavor).toBeUndefined()
  })

  it('reads the icon id', () => {
    expect(PanicInfoEntrySchema.parse(entry).iconId).toBe(9999)
  })

  it('rejects an entry without an icon id', () => {
    const { iconId: _iconId, ...withoutIcon } = entry
    expect(PanicInfoEntrySchema.safeParse(withoutIcon).success).toBe(false)
  })

  it('rejects an unknown key', () => {
    expect(PanicInfoEntrySchema.safeParse({ ...entry, flavour: 'x' }).success).toBe(false)
  })
})

const PANIC_ICON_DIR = resolve(import.meta.dirname, '../../../../../../static/images/icon/sanity')

describe('panic icon ids', () => {
  it.each([
    ['KR', panicInfoKR],
    ['EN', panicInfoEN],
    ['JP', panicInfoJP],
    ['CN', panicInfoCN],
  ])('names a shipped panic icon for every %s entry', (_, raw) => {
    const iconIds = Object.values(PanicInfoSchema.parse(raw)).map((one) => one.iconId)
    expect(iconIds.length).toBeGreaterThan(0)
    expect(
      iconIds.filter((iconId) => !existsSync(resolve(PANIC_ICON_DIR, `${String(iconId)}.webp`))),
    ).toEqual([])
  })
})

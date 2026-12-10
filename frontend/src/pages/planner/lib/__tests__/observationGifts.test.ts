import { describe, it, expect } from 'vitest'
import { maxObservableGifts } from '../observationGifts'

describe('maxObservableGifts', () => {
  it('allows as many gifts as the largest priced count', () => {
    const costs = [1, 2, 3, 4].map((egogiftCount) => ({ egogiftCount, starlightCost: 70 }))

    expect(maxObservableGifts(costs)).toBe(4)
  })
})

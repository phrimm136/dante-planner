import { describe, expect, it } from 'vitest'

import { Duration, Instant } from '../time'

const ORIGIN = Instant.ofMonotonicMs(0)

describe('Instant and Duration', () => {
  it('plus then since returns the same Duration', () => {
    const start = Instant.ofMonotonicMs(1234.5)
    const wait = Duration.ofMs(678.25)

    expect(start.plus(wait).since(start).toMs()).toBe(wait.toMs())
  })

  it('orders instants inclusively', () => {
    const at = Instant.ofMonotonicMs(500)

    expect(at.isAtOrAfter(Instant.ofMonotonicMs(500))).toBe(true)
    expect(at.isAtOrAfter(Instant.ofMonotonicMs(500.001))).toBe(false)
    expect(at.since(ORIGIN).toMs()).toBe(500)
  })

  it('scales, bounds and compares durations', () => {
    const second = Duration.ofMs(1000)

    expect(second.times(2.5).toMs()).toBe(2500)
    expect(second.max(Duration.ZERO).toMs()).toBe(1000)
    expect(second.min(Duration.ZERO).toMs()).toBe(0)
    expect(second.isAtLeast(Duration.ofMs(1000))).toBe(true)
    expect(Duration.ZERO.isAtLeast(second)).toBe(false)
  })

  it('equality sees the value', () => {
    expect(Duration.ofMs(1)).not.toEqual(Duration.ofMs(2))
    expect(Duration.ofMs(1)).toEqual(Duration.ofMs(1))
    expect(Instant.ofMonotonicMs(1)).not.toEqual(Instant.ofMonotonicMs(2))
    expect(Instant.ofMonotonicMs(1)).toEqual(Instant.ofMonotonicMs(1))
  })

  it('a Duration is not assignable where an Instant is expected', () => {
    const accept = (instant: Instant) => instant.since(ORIGIN).toMs()

    // @ts-expect-error a Duration is not an Instant
    expect(() => accept(Duration.ofMs(1))).toThrow(TypeError)
  })
})

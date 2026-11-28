export class Duration {
  private readonly ms: number

  private constructor(ms: number) {
    this.ms = ms
  }

  static ofMs(ms: number): Duration {
    return new Duration(ms)
  }

  static readonly ZERO: Duration = Duration.ofMs(0)

  times(factor: number): Duration {
    return new Duration(this.ms * factor)
  }

  max(other: Duration): Duration {
    return this.ms >= other.ms ? this : other
  }

  min(other: Duration): Duration {
    return this.ms <= other.ms ? this : other
  }

  isAtLeast(other: Duration): boolean {
    return this.ms >= other.ms
  }

  toMs(): number {
    return this.ms
  }
}

export class Instant {
  private readonly ms: number

  private constructor(ms: number) {
    this.ms = ms
  }

  static ofMonotonicMs(ms: number): Instant {
    return new Instant(ms)
  }

  plus(wait: Duration): Instant {
    return new Instant(this.ms + wait.toMs())
  }

  since(earlier: Instant): Duration {
    return Duration.ofMs(this.ms - earlier.ms)
  }

  isAtOrAfter(other: Instant): boolean {
    return this.ms >= other.ms
  }
}

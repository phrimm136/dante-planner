import { describe, expect, it } from 'vitest'

import { mailbox, scan } from '../async'

async function collect<T>(items: AsyncIterable<T>): Promise<readonly T[]> {
  const seen: T[] = []
  for await (const item of items) seen.push(item)
  return seen
}

async function* fromList<T>(items: readonly T[]): AsyncGenerator<T, void, void> {
  yield* items
}

describe('scan', () => {
  it('yields the fold of every event in order', async () => {
    const folds = scan(
      fromList(['a', 'b', 'c']),
      (state: string, event: string) => state + event,
      '>',
    )

    expect(await collect(folds)).toEqual(['>a', '>ab', '>abc'])
  })

  it('yields nothing for no events', async () => {
    expect(await collect(scan(fromList<number>([]), (s: number, e: number) => s + e, 0))).toEqual(
      [],
    )
  })
})

describe('mailbox', () => {
  it('delivers in send order and ends on close', async () => {
    const box = mailbox<number>()
    const received = collect(box.events)

    box.send(1)
    box.send(2)
    await Promise.resolve()
    box.send(3)
    box.close()

    expect(await received).toEqual([1, 2, 3])
  })

  it('drops mail sent after close', async () => {
    const box = mailbox<string>()
    box.send('kept')
    box.close()
    box.send('dropped')

    expect(await collect(box.events)).toEqual(['kept'])
  })

  it('wakes a reader that is already waiting', async () => {
    const box = mailbox<string>()
    const iterator = box.events[Symbol.asyncIterator]()
    const next = iterator.next()

    box.send('late')

    expect(await next).toEqual({ done: false, value: 'late' })
    box.close()
    expect(await iterator.next()).toEqual({ done: true, value: undefined })
  })
})

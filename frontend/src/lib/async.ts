export async function* scan<S, E>(
  events: AsyncIterable<E>,
  step: (state: S, event: E) => S,
  initial: S,
): AsyncGenerator<S, void, void> {
  let state = initial
  for await (const event of events) {
    state = step(state, event)
    yield state
  }
}

export interface Mailbox<E> {
  readonly send: (event: E) => void
  readonly close: () => void
  readonly events: AsyncIterable<E>
}

export function mailbox<E>(): Mailbox<E> {
  const queue: { readonly event: E }[] = []
  let open = true
  let wake: () => void = () => {}

  const send = (event: E) => {
    if (!open) return
    queue.push({ event })
    wake()
  }

  const close = () => {
    open = false
    wake()
  }

  async function* drain(): AsyncGenerator<E, void, void> {
    for (;;) {
      const next = queue.shift()
      if (next !== undefined) {
        yield next.event
      } else if (!open) {
        return
      } else {
        await new Promise<void>((resolve) => {
          wake = resolve
        })
      }
    }
  }

  return { send, close, events: drain() }
}

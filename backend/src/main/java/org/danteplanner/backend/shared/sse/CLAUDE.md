# SSE

- Emitters live in a per-key registry: extend `AbstractSseService<K>` (ConcurrentHashMap keyed by user/planner ID, one entry per connection; the device id on an entry is a log label and never a key). Never build a parallel emitter list or a flat broadcast collection.
- An emitter's lifetime and the wait a drained client is told come from `StreamSpread`, drawn per connection — never a fixed timeout, and never a per-endpoint one: streams that open together must not end together.
- Cross-node fan-out is Redis pub/sub via `SsePublisher`/`SseRedisSubscriber`. Never add an in-process-only broadcast path — it silently drops clients connected to other nodes.
- Emitter disconnect/timeout is expected churn: the exception goes to `log.debug`, never Sentry. The registry writes the one INFO line a stream gets when it ends (cause and age); do not add another.

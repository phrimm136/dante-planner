# 582 the-server-spreads-reconnects-and-bounds-an-accounts-streams
epic: none · pr: none

## Decisions
- @sse @shutdown — A stream the server closes at shutdown is first told how long to wait before it reconnects, a value drawn per connection from zero to thirty seconds, and the first event of every connection declares a wait of zero. Every stream of a pod ends in the same instant at a deploy, and clients that wait about a second each arrive at the next pod together. The client keeps a declared wait as the floor of every later wait, so a wait declared at a drain would slow every later reconnect of that tab unless the next connection clears it. Thirty seconds is the client's own longest backoff, so the drain adds no wait a client did not already have.
  REJECTED: spreading at the client alone, with a wider jitter on every reconnect — a lone reconnect after a network drop would wait as long as a drained one, and the server is the only side that knows a close is one of many.
  REJECTED: closing a pod's streams a few at a time over the drain window — the pod then holds streams, and shutdown, for the whole window.
  INVARIANT: each drained stream reads its own drawn wait before its stream ends — the shutdown drain's tests.
  INVARIANT: the first frame of every connection declares a zero wait — the user and comment stream services' tests of the first frame; the client's test that a zero declaration clears an earlier floor.
  INVARIANT: the closing thread does not write to streams itself while the heartbeat worker accepts work, and returns only after every drained stream has been written to and completed — the shutdown drain's tests with a held and a refusing worker; the worker configuration's test that it still runs a task after the close event reached it.
  NON-GOAL: bounding the drain by a timeout of its own — each write is bounded by the connector's write timeout, and cutting the drain short would end streams without their wait.
- @sse @lifetime — An emitter's lifetime is drawn per connection from forty-five to seventy-five minutes. With one fixed lifetime, streams that opened together after a deploy expired together an hour later and again every hour after.
  REJECTED: no lifetime at all — the lifetime is what bounds how long a stream opened under a session that was since revoked keeps receiving that account's events.
  INVARIANT: the lifetime and the drain wait come from one source that tests replace, and both stay inside their ranges — the spread's tests.
- @sse @capacity — A pod refuses the user stream that would be an account's eleventh on it, with the refusal and retry interval the comment stream gives a full planner; the count is the pod's own registry. A client that shares its stream holds one per browser, and the most seen for one account was five, from tabs of a bundle that opened one each; what the bound stops is a client that opens streams without end, each of which costs a heartbeat every ten seconds.
  REJECTED: a count kept in Redis across pods — it needs an expiry and a refresh to forget the streams of a pod that died, and what the bound protects, a pod's memory and heartbeat queue, is per pod.
  REJECTED: closing the account's oldest stream to admit the new one — a live client that is closed reconnects and evicts another, so one client over the bound keeps every client of the account reconnecting.
  INVARIANT: an account never holds more than the bound on one pod, under concurrent arrivals too — the user stream service's tests, with twenty arrivals at once.
  INVARIANT: the refusal names what was full without naming the user to the client — the capacity exception's sealed scope; the handler's tests.
  NON-GOAL: a bound across pods — an account's ceiling is the bound times the pods.
- @sse @observability — The registry writes one line when a stream enters it and one when that stream ends, the second with the stream's kind, key, device, cause and age, and the cause is a closed set with one value per path that removes a stream; a stream that never enters the registry, refused at the bound or arriving during shutdown, writes neither. Only the opening of a stream was logged, so a stream that reopened every two minutes could not be told from a client that left from a write that failed.
  REJECTED: a counter per cause alone — it shows that a cause is frequent and not which account's stream it ended or how old that stream was.
  INVARIANT: every opening line has one ending line and a stream outside the registry has neither — the stream end tests for a serving and a closing registry.
  INVARIANT: a stream that ends is logged once, whichever paths notice — removal claims the registry entry, and a path that finds it gone logs nothing; the stream end tests.
- @sse @shutdown @fan-out — The SSE subscription is a lifecycle bean that stops before any bean is
  destroyed: it stops listening to Redis, then waits, with no bound of its own, until every
  fan-out handler already running has returned, before JPA and the pools close; the pod's grace
  period is the only outer bound. The handlers run on a thread-per-message executor the
  application owns, and closing it waits for every task. The listener container's own executor
  tracked no threads and `stop()` only unsubscribed, so a handler inside a settings read when the
  context began closing was still there when the EntityManagerFactory closed (seen in production
  as `Session/EntityManager is closed` on a terminating pod). The subscription is also stopped
  when its bean is destroyed, so a context whose refresh fails after the probe subscribed still
  waits; a refresh that fails during singleton creation runs no lifecycle stop. A subscribe
  attempt queued before the stop does not resubscribe, and one already running finishes before
  listening stops. Pausing the context stops only the listener container, and the probe
  subscribes again after a restart; an explicit stop ends the subscription for good, and a later
  start fails instead of leaving fan-out dead. The order at shutdown is drain, stop fan-out,
  close JPA: after the drain a late handler finds no stream on this pod. The wait runs first
  among the lifecycle stops, before the web server's graceful phase, while the server still
  answers. A message that reaches the listener after the handlers' executor closed (the
  unsubscribe was not confirmed within the container's wait) is dropped with a debug line before
  it can reach Lettuce, which logs any exception from a pub/sub listener at ERROR; a rejection
  while the executor is open still fails loudly.
  REJECTED: a bounded wait — a settings read is several round trips (begin, statements, commit,
  connection reset), each bounded only by the socket timeout, so no single figure is its worst case,
  and JPA closing under a handler that outlived the figure is the failure this prevents.
  REJECTED: `@Transactional(timeout = …)` on the settings read — it bounds statements, not the
  commit or the connection reset.
  REJECTED: catching the exception in the handler — the handler would still run against closed
  persistence, and the error is the only sign of it.
  REJECTED: a "closing" flag checked inside the handler — it races the close it checks for.
  INVARIANT: persistence is not closed while a fan-out handler is inside a repository call, on a
  normal close and on a refresh that fails after a message was delivered — `SseFanOutShutdownIT`.
  INVARIANT: a stopped subscription neither attempts nor completes a resubscribe; pause and
  restart keep it; a stopped subscription refuses `start()` — `SseSubscriptionTest`.
  INVARIANT: a message dispatched after the handlers closed is dropped without an exception, and
  one rejected while they are open is not — `SseFanOutDispatchTest`.
  NON-GOAL: a handler that outlives the grace period — the pod is killed, and JPA never closes
  under it.
## Takeaway
- takeaway: when many clients are released at once, the side that releases them is the one that can tell them apart from a lone failure, so it is the side that should spread them.

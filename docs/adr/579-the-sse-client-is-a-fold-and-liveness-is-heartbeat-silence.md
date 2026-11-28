# 579 the-sse-client-is-a-fold-and-liveness-is-heartbeat-silence
epic: none · pr: none

## Decisions
- @sse @client — A client stream is reconnected when it has received nothing for longer than its silence limit, counted from the last byte or from the start of a connection that has not answered, measured on a monotonic clock, and never because a fixed time has passed since it opened. The server writes a heartbeat on every stream, so silence is the one signal that separates a dead stream from a quiet one. The reconnect that ran 13 minutes after every open was written for a transport that could not read a refused reconnect's status and was timed against the access token's lifetime; the transport reads the status now, the auth filter refreshes an expired access token on the subscribe request like on any other, and the server does not end a stream when a token expires. Its cost was synchrony: every tab that reconnected at a deploy reconnected again together 13 minutes later, and an account with tens of tabs was rate limited each time.
  REJECTED: keeping the timed reconnect with jitter — spreading tens of tabs under the subscribe limit needs a jitter near a minute, and the timer would still have no purpose of its own.
  REJECTED: a wall clock for the silence limit — a clock correction would end a live stream or keep a dead one.
  INVARIANT: each silence limit is at least twice the heartbeat interval of its stream — the heartbeat parity tests on both sides of one shared data file.
  INVARIANT: a stream that is not halted always has a time at which it will be woken, a connection that never answers included — the machine's property tests.
  INVARIANT: two connections of one stream are separated by a wait of at least half the base delay — the machine's property tests.
  NON-GOAL: re-authenticating a long-lived stream on a timer — a stream opened under a session that is revoked elsewhere keeps receiving until it next reconnects, bounded by the server's emitter timeout; closing it is the server's act at revocation, not the client's on a clock.
- @sse @client — The stream engine is a pure transition function over sum types, two pure projections of its state (the connection that must exist, the time to be woken), and a shell that folds a mailbox of events and makes the real connection and the one timer match the projections. Connecting, aborting and arming a timer are not effects a transition returns: they would restate what the state already says, and the engine this replaces kept those facts in four timers and several flags shared by every callback, where a callback running inside another could change them mid-transition. A transition returns only what happens once and leaves no trace in the state. Consumer handlers run outside the fold, each on its own, so one that throws does not end the stream.
  REJECTED: a statechart library — its actor queue, invoked actors and delayed transitions replace the mailbox, the fold and the reconcile, about a hundred lines here, and its states and events are keys of a configuration object, which gives up the compiler-checked exhaustive match every transition is written as.
  REJECTED: a store of connection state beside the engine — nothing outside the engine read it.
  INVARIANT: a halted stream stays halted until its runner is stopped — the machine's property tests.
  INVARIANT: connection ids of one runner only grow, and mail from a connection that is no longer held is dropped — the machine's property tests and the shell's tests.

## Takeaway
- takeaway: a timer that exists to dodge an error the code can now read is a second clock for every client to fall into step with; once the error is readable, the timer is only the synchrony.

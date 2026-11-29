# 580 the-user-stream-states-its-account
epic: none · pr: none

## Decisions
- @sse @identity — The first event of a user's event stream names the account the stream was opened for, by the account's username suffix; the comment stream's first event stays empty. A stream is authenticated by the cookie its request carried, and a client that shares one stream among several tabs cannot see that cookie: a tab knows only the account its cached login names, which is stale after a logout or a login made in another tab, and a stream that reconnects opens under whatever cookie the browser then holds. Three client-side rules for telling whose stream is running were each defeated by a sequence of logins and stale tabs, the last one handing one person's notifications to another on a shared computer; the server is the only party that knows, at the moment it accepts the stream. The suffix is unique over all users and never written after the account is created, and the client already holds it.
  REJECTED: the numeric user id — the login response does not carry it, and the suffix identifies the account as well.
  REJECTED: the client asking who it is logged in as right after it opens the stream — two requests can carry two cookies, and the stream's own first event cannot disagree with the stream.
  INVARIANT: the account in the first event is the account of the principal the stream was registered for — the user stream service's test and the subscribe endpoint's integration test.
  INVARIANT: the first event of each stream serializes to the shape held in one data file kept beside the other stream contracts — SseConnectedPayloadParityTest.
  NON-GOAL: ending a stream when its session is revoked — the first event says whose stream it is, not that it is still entitled to run.

## Takeaway
- takeaway: a fact that only one party knows is carried by that party's message; a rule that lets the other parties infer it is a guess that holds until the state changes behind them.

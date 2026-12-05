# 602 redis-credentials-have-one-owner-and-need-no-borrowed-thread
epic: none · pr: none

## Decisions
- @redis @auth @threads — Every Redis connection the application opens gets its credentials from
  one place, `BoundedRedisConnections`, as an immediate `StaticCredentialsProvider`: on the Spring
  Data factory through `redisCredentialsProviderFactory`, and on raw Lettuce URIs (the role probe,
  the marker batcher) through `redisUri(configuration, timeout)`. Lettuce resolves any provider
  that is not immediate with `thenComposeAsync` and no executor during `HELLO`/`AUTH`, which is
  the ForkJoin common pool, and `RedisURI.withPassword`, the form Spring Data uses by default,
  installs such a provider. A pool whose workers are all busy then never sends the handshake, and
  the connect or reconnect fails at the initialization timeout as "Unable to connect to Redis".
  It failed the two test classes that start Redis with a password while lock waiters held the
  pool, and production sets a password, so every production connect depended on a pool the
  application does not own.
  REJECTED: keeping the common pool free by rule alone — the test rule cannot see a library that
  hands work to the pool on its own, and nothing guards the pool in production.
  REJECTED: a longer initialization timeout — it waits for the same starved pool.
  INVARIANT: an authenticated connect, a reconnect after the server drops the connection, and the
  role probe's connections complete while every common-pool worker is parked —
  `RedisHandshakeCommonPoolIT`, the one file `no-common-pool-in-tests` ignores. It runs
  `@Isolated`: parking the pool is a JVM-wide effect, the case 171 did not rule out when it
  rejected `@Isolated` for log assertions.
  INVARIANT: no main class but `BoundedRedisConnections` puts credentials on a Redis connection —
  ast-grep `redis-credentials-live-in-one-class`.
  NON-GOAL: password rotation without a restart — the provider is built from configuration read
  at startup, as before.

## Takeaway
- takeaway: a library's default executor is a dependency; where the library offers a path that
  needs no executor, take it at the one place that configures the connection.

# Backend Tests

## Which tier

Tier follows where the asserted truth lives, not which layer the class sits in.

- **Unit** (`@ExtendWith(MockitoExtension.class)`, no Docker) — the truth is this codebase's own logic: validators, mappers, key formats, policies, service logic that does not depend on a dependency's guarantee.
- **Integration** (MySQL/Redis Testcontainers, `@ActiveProfiles("it")`, `@Tag("containerized")`) — the truth is a dependency's guarantee: SQL and dialect behavior, constraints, transactions, `AFTER_COMMIT` effects, replication, FULLTEXT, Redis atomicity, and every controller.

Repositories belong to the second tier without exception. A repository test against an embedded database asserts against a database this project does not ship; `DataIntegrityViolationException` message text alone differs between H2 and MySQL.

No `@WebMvcTest`, `@MockitoBean`, `@MockitoSpyBean`, or `@DataJpaTest` anywhere; the mock-bean rule (`architecture/TestMockBeanConventionTest`) enforces all but the first and last. Each distinct mock set mints its own application context, and the context cache is what keeps this suite's wall clock down.

Run: default `test` task is both tiers (Docker required); `-PexcludeTags=containerized` is the Docker-free tier.

## What a test may assume about data

Every integration class shares one database. A test owns the rows it creates and nothing
else — see **Parallelism** for which classes run beside it.

- **Fixtures carry a unique identity.** `TestDataFactory` sub-addresses every email it issues, so two classes asking for `owner@example.com` get different rows. Anything built by hand needs the same treatment.
- **Never truncate in the shared database.** `deleteAll()` there removes rows a concurrent neighbour is mid-assertion on. `@ResourceLock` does not make it safe: a lock excludes only the classes that declare it.
- **Assert about your rows, never about the table.** `repository.count()`, `findAll()`, and `$.content.length()` are claims about every test's data. Narrow to the id the test created.
- **When the subject is a per-context singleton** — a write buffer, a cache, a scheduler — extend
  `ExclusiveDatabaseSupport` as well. The point there is not the data but the context: its lock
  keeps every other class using that bean from running beside this one. A bean's state that can
  change is a field marked `@MutableState` (`MutableStateDeclarationTest` refuses an unmarked one),
  so the candidates are found by searching for the annotation; `AbstractSseService`'s emitter
  registry is one.
- **When the subject genuinely is a whole table or index** — title search, keyword facets, a global rebuild procedure — extend `ExclusiveDatabaseSupport`. Its classes run one at a time on a database of their own, which holds whatever the earlier ones left: truncate what you count at the start of your setup (`emptyPlannerTables` empties the planner tables in raw SQL, whatever shape an earlier class left a planner in), or narrow to your rows. They serialize, so reach for a narrowed assertion first.

## No test-managed transactions

No test class or test method carries Spring's or Jakarta's `@Transactional` (Spring's test listener
honors both), and nothing uses `TestTransaction`;
`TestIsolationConventionTest` enforces it. Rows a test commits are owned through unique fixtures,
not rolled back. Where the boundary is itself the subject — a constraint violation that surfaces at
flush, a lazy graph, a rollback — open it inside the test with a `TransactionTemplate` (or
`setRollbackOnly` on its status).

Three costs of a test-managed transaction, all silent:

- `@TransactionalEventListener(AFTER_COMMIT)` never fires, so a rolled-back controller test exercises a path production never takes.
- InnoDB flushes its FULLTEXT index cache at commit, so `MATCH ... AGAINST` cannot see the test's own rows and a `q=` search returns nothing.
- Spring's test transaction context lives in an `InheritableThreadLocal`, and JUnit's executor runs classes on a ForkJoin pool. It leaks into another test two ways. A thread blocked in `ForkJoinTask.join()` runs another task while waiting, on the same thread. A thread blocked in a `ForkJoinPool.managedBlock`-aware wait (`CompletableFuture.get`, which Lettuce's sync API uses) makes the pool start a compensation worker, and that new thread inherits the context. Either way the next test on that thread fails with `Cannot start new transaction without ending existing transaction`. A `TransactionTemplate` binds through plain `ThreadLocal`s, so neither path carries it.

## Parallelism

The suite runs in one JVM, twelve classes at a time and in random order; the methods of one class
run on one thread (`junit-platform.properties`, `maxParallelForks = 1`). So every class runs beside
others against the same database, Redis and application context, and the ownership rules above are
what keeps the suite passing. Breaking one costs a debugging session in somebody else's class.

- **Never annotate a class with `@Execution`.** The mode propagates to its methods, and concurrent methods share the class's `@BeforeEach` fixtures.
- **Never add a second `@BeforeEach`.** JUnit does not order siblings, so a cleanup method can run after the setup it was meant to precede. Put cleanup as the first statements of the one existing setup method.

## Mechanics

- The `it` profile runs Flyway + `ddl-auto=validate` against the real migrated schema — the authoritative schema guard; never weaken it to `create-drop`.
- A class registering its own datasource must register `spring.flyway.url/user/password` too, not just `spring.datasource.*`, or Flyway connects to the prod-pinned datasource and fails.
- A class carrying `@Tag("containerized")` ends in `IT`; everything else ends in `Test`. The suffix
  is what the tier rules select on, so a misnamed class silently escapes them.
- Naming: `subject_WhenCondition_Expectation`, one style with no exceptions; enforced by `architecture/TestNamingConventionTest`. The method name is the only name: no `@DisplayName` on a test class or method, enforced by `architecture/TestDisplayNameConventionTest`.
- Assertions are AssertJ only: no test depends on `org.junit.jupiter.api.Assertions` or `org.hamcrest.MatcherAssert` (Hamcrest matchers as MockMvc arguments stay), enforced by the assertion-library rule (`architecture/TestAssertionLibraryConventionTest`).
- Time-dependent JWT tests inject a fixed `Clock` — never 1 ms expiries (see `JwtTokenServiceTest`).
- Deterministic ordering by setting `created_at` — never `Thread.sleep()`. An entity is immutable and has no `setCreatedAt(...)`; its `created_at` comes from the command's clock or from auditing at insert. An integration test backdates a saved row with a native `UPDATE ... SET created_at = ? WHERE id = ?`.
- Tests do not wait on the wall clock: inject a `Clock` or assert the resulting state. A wait that only guards against a hang goes through `support/Hang` (one 30 s bound, an `AssertionError` on expiry); when a real bound is unavoidable, derive it from the alternative it rules out and name it. Enforced by `no-wall-clock-wait-in-tests` (ast-grep); existing sites are frozen in its `ignores`, and that list only shrinks (`astGrepStaleIgnores`). The scheduling slack added to a contract bound and the roomy wait bound come from `support/RealClockBounds`, enforced by `real-clock-bounds-live-in-one-class`. Elapsed time is measured only through `support/Elapsed`, started before the action it measures, whose `isWithin` adds the scheduling slack to the contract bound, enforced by `no-raw-clock-in-tests` with the same shrink-only `ignores`.
- A test never calls `System.gc()` or `Runtime.gc()`: the fork runs many classes in one JVM, and fifty stop-the-world collections in one test once paused the others past their wait bounds. A test that needs a collection calls `support/Garbage.collect()`, which collects only until a weak reference is cleared, and the fork runs explicit collections concurrently (`-XX:+ExplicitGCInvokesConcurrent`); ast-grep rule `explicit-gc-lives-in-one-class`.
- In `test`-profile contexts every Redis role is unavailable, so rate-limited requests take the skip path and fail-closed (`AUTH`) policies answer unavailable; a test of metering or of the OAuth callbacks belongs in an `it` context.
- Build reusable entities with `TestDataFactory`.
- Only `support/` builds a `User`, a `StoredPlanner`, a planner row entity (`Planner.created`, `PlannerContent`, `PlannerPublication`, `PlannerModeration`) or an `UpsertPlannerRequest` by hand; everything else goes through `TestDataFactory`, `PlannerRows` and `UpsertRequests`, enforced by the fixture rule (`architecture/TestFixtureConventionTest`).
- A failing test is retried once in a fresh fork, and the build fails even when the retry passes. A failed execution followed by a passing one in the `build/test-results` XML (in CI, the `backend-test-reports` artifact, because the PR gate runs `check -q` and prints no per-test lines) means the test passes without the rest of the suite: it is nondeterministic, or it depends on order or suite size. Before filing it as flaky, rerun the full suite (for a CI failure, re-run the CI job): class order comes from the random orderer's seed (the test task prints `JUnit random order seed: <n>`, also under `-q`; `-PtestSeed=<n>` replays that class and method order, and the retry fork reuses the run's seed), so a lone rerun of the class tells nothing, and a failure that comes back at full size depends on order or suite size. Never raise `maxRetries`.
- A lock race waits through `support/LockWaits.waiting` (or `secondWaitsForFirst`, built on it): it tags the waiter thread's statements and counts a `LOCK WAIT` only for that tag, in an `information_schema.innodb_trx` snapshot taken during the poll itself. `innodb_trx` is a cache InnoDB refreshes at most every 0.1 s, and `performance_schema` is off, so a bare count (`LockWaits.await`) can see another class's waiter or a finished transaction's stale row on a pooled connection reused by the next waiter; that let a waiter read before the holder committed.
- A waiter that blocks (a row lock, a socket, a latch) runs on its own thread, never on the ForkJoin common
  pool: the pool has one worker fewer than the cores, so on CI's four cores the fourth blocked waiter never
  starts, and every other test that hands work to the common pool stalls with it. `support/OwnThread` runs a
  task on a daemon platform thread of its own (`LockWaits.waiting` starts its waiters there), and ast-grep
  `no-common-pool-in-tests` refuses each `CompletableFuture` `…Async` method and
  `delayedExecutor` called without an executor, `defaultExecutor()`, `commonPool()`, `parallelStream()`,
  `.parallel()`, a stream built on `StreamSupport` with a literal `true`, `Arrays.parallelSort`, `parallelSetAll`
  and `parallelPrefix`, `new SubmissionPublisher()` without arguments, and a `ConcurrentHashMap` bulk operation
  (`forEach…`, `search…`, `reduceKeys…`, `reduceValues…`, `reduceEntries…`, `reduceTo…`) whose first argument is an integer literal and whose second is a lambda
  or a method reference. It cannot see a parallel flag or a threshold passed as a variable, a bulk operation
  whose function is a variable, `ForkJoinTask.fork()` or `invoke()` called outside a pool, or a library that
  hands work to the pool on its own (Lettuce's password handshake did, ADR 602). Its one ignored file is
  `RedisHandshakeCommonPoolIT`, which parks every pool worker on purpose to prove a Redis connect does not need
  them. Pin a new race test to CI's cores with `taskset -c 0-3` before pushing; the pool has one worker on two
  cores and is still the default executor there, so fewer cores starve it sooner, not later.
- `support/ProofScope` fakes an active transaction around a unit test body so proofs can be made. It never wraps a real repository or JDBC call: the fake leaks the resources those calls bind into later tests. A test that touches the database takes its proofs inside a real READ COMMITTED transaction.
- Gradle does not capture application stdout in this project's test output — localize a failing integration test by assertion-based bisection, not log statements.
- Rule fixtures live under `org.danteplanner.fixture.<rule>`, outside `org.danteplanner.backend`: inside it a stereotyped fixture is component-scanned into every Spring test context, and the convention tests that analyze the whole package report a deliberately violating fixture as a violation.

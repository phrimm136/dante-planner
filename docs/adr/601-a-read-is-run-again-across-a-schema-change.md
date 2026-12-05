# 601 a-read-is-run-again-across-a-schema-change
epic: none · pr: none

## Decisions
- @deploy @migration @retry — A read-only transaction boundary (a read-only method entered with no
  transaction active) that fails with MySQL 1412 `ER_TABLE_DEF_CHANGED` is run once more as a
  fresh transaction, by `SchemaChangeRetryAspect`. Flyway runs at application start, so during a
  rolling deploy a new pod alters tables while old pods serve; a REPEATABLE READ snapshot taken
  before the DDL fails when it next touches the altered table, and every read-only method uses
  that isolation by default. The error is transient by definition and the attempt wrote nothing.
  The aspect sits inside the scheduler-lock advice and outside the freshness guard and the
  transaction interceptor, so the retry takes a new connection and snapshot and chooses its read
  source again. A write, a read-only method joined to an outer transaction, and every other
  error are never retried; a second 1412 surfaces unchanged.
  REJECTED: running migrations as a step separate from the rollout — it changes the deploy
  pipeline for one error seen once (one comment-tree read during a deploy), and the DDL instant still
  fails an open snapshot, so the retry would be needed anyway.
  REJECTED: accepting the error — the client sees a 500 and the server logs an unexpected ERROR,
  which pages. The retry absorbs both: the absorbed attempt leaves only the driver-error
  logger's two WARN lines, and only a second 1412 reaches the exception handler's ERROR.
  REJECTED: retrying writes too — a write transaction may have raised markers or queued effects
  outside the database.
  INVARIANT: a read-only boundary that hits 1412 answers on its second attempt; a second 1412, a
  write, a joined read and any other failure are not retried — `SchemaChangeRetryIT`.
  INVARIANT: the scheduler lock is taken outside the retry, so a retried scheduled read is not
  refused by its own lock — `ShedLockConfig`'s advice order; `SchemaChangeRetryIT`'s scheduled
  read, against the real Redis lock provider.
  INVARIANT: an answered retry logs no ERROR — `SchemaChangeRetryIT` asserts the driver-error
  logger emits only WARN for it.
  NON-GOAL: a class-level `@Transactional(readOnly = true)` — none exists, and the pointcut would
  not see one.

## Takeaway
- takeaway: an error the database labels "retry" is retried at the boundary that owns the
  snapshot, once, and only where a second run cannot repeat an effect.

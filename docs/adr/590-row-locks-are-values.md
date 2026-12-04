# 590 row-locks-are-values
epic: none · pr: none

## Decisions
- @locks @proof — A row lock is taken through one entry point per aggregate and comes back as a
  value: `HeldAccount` for a shared lock on a `users` row, `OwnedAccount` for an exclusive one,
  `LockedPlanner` for the exclusive lock on a planner's `planner_content` row. Code outside the
  entry points holds the value and writes no locking query. Before this each service called a
  lock query at the place it remembered to, and a path that forgot one (the recommended-listing
  change) raced the paths that did not. The planner lock sites and the publish path's account
  hold are on the entry points; the role change, the account lifecycle, the purge, the
  per-planner filter rebuild and the settings row still call their own locking queries, each in
  a file the rule's ignore list names, and no write asks for a proof yet.
  REJECTED: a lock call per service method, by convention — the convention is what failed.
  REJECTED: one lock mode for accounts — exclusive everywhere serializes a user's own requests
  and every insert that references the user; shared everywhere cannot arbitrate a decision made
  by counting rows.
  A lock fragment is a non-interface class in a repository package that implements `AccountLocks`
  or `PlannerLocks`.
  INVARIANT: a locking query (`FOR UPDATE`, `FOR SHARE`, `LOCK IN SHARE MODE`, `@Lock`, a
  pessimistic `LockModeType`) lives in a lock fragment or in a file the rule's shrink-only ignore
  list names — ast-grep `row-locks-live-in-lock-fragments`.
  INVARIANT: a lock fragment runs its statement only under `LockOrder`, and only the fragments
  make a proof; a proof is never a field, never crosses a controller, and is never returned by a
  transactional method, bare or inside another type — `LockProofRuleTest`, `ParsedTypeRuleTest`.
  NON-GOAL: the last-administrator guard — it reads a count over the administrators at
  SERIALIZABLE (001), which no single row lock expresses.
- @locks @order — Locks are taken in one order: accounts first, ascending by user id, then
  planners, ascending by id in the byte order MySQL sorts the `BINARY(16)` key by (a planner
  already locked may be asked for again). A transaction never raises a shared account lock to an exclusive one. `LockOrder` holds what a transaction has locked and
  refuses a request out of order by throwing (the repository proxy hands the refusal on as an
  `InvalidDataAccessApiUsageException`), so a mis-ordered path fails in
  its first test instead of deadlocking under load.
  REJECTED: relying on InnoDB's deadlock detection — it turns an ordering mistake into a rare
  rolled-back request in production.
  REJECTED: a guard that reorders or waits — the order is a property of the code, and a path that
  needs another order is a path to change.
  INVARIANT: an account requested after a planner, an account id not above the last one locked,
  an exclusive request for an account held shared, and a planner id below the last one locked are
  refused; a nested transaction keeps its
  own order — `LockOrderTest`.
- @locks @facts — The account proofs carry the role and the restriction instants read by the
  locking statement itself, as a scalar projection and not as the `User` entity: an entity loaded
  earlier in the persistence context would hand back what it read before the lock was granted.
  INVARIANT: a ban committed before the lock is granted is in the proof although the entity was
  loaded before it — `AccountLocksIT`.

## Takeaway
- takeaway: a lock that is a call can be forgotten and a lock that is a value has to be asked for;
  the order then needs one place that knows it.

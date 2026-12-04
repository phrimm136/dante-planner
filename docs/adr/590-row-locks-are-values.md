# 590 row-locks-are-values
epic: none · pr: none

## Decisions
- @locks @proof — A row lock is taken through one entry point per aggregate and comes back as a
  value: `HeldAccount` for a shared lock on a `users` row, `OwnedAccount` for an exclusive one,
  `LockedPlanner` for the exclusive lock on a planner's `planner_content` row. A write command
  states who acts and what it changes; code outside the entry points holds the value and never
  writes a locking query. The three cover every row lock the write paths take: acting as a user
  (a publish, a moderator's action) holds the account, changing an account or the set of what it
  owns (a role change, a deactivation, a create counted against a cap) owns it, and changing a
  planner locks it. Before this each service called a lock query at the place it remembered to,
  and a path that forgot one (the recommended-listing change) raced the paths that did not.
  REJECTED: a lock call per service method, by convention — the convention is what failed.
  REJECTED: one lock mode for accounts — exclusive everywhere serializes a user's own requests
  and every insert that references the user; shared everywhere cannot arbitrate a decision made
  by counting rows.
  INVARIANT: a locking query (`FOR UPDATE`, `FOR SHARE`, `@Lock`) lives in a lock fragment or in
  a file the rule's shrink-only ignore list names — ast-grep `row-locks-live-in-lock-fragments`.
  INVARIANT: a proof is made only by its entry point, is never a field, and never crosses a
  controller or the return of a public transactional method — `LockProofRuleTest`.
  NON-GOAL: the last-administrator guard — it reads a count over the administrators at
  SERIALIZABLE (001), which no single row lock expresses.
- @locks @order — Locks are taken in one order: accounts first, ascending by user id, then
  planners. A transaction never raises a shared account lock to an exclusive one; the command's
  kind decides the mode before the first lock. `LockOrder` holds what a transaction has locked and
  refuses a request out of order with an `IllegalStateException`, so a mis-ordered path fails in
  its first test instead of deadlocking under load.
  REJECTED: relying on InnoDB's deadlock detection — it turns an ordering mistake into a rare
  rolled-back request in production.
  REJECTED: a guard that reorders or waits — the order is a property of the code, and a path that
  needs another order is a path to change.
  INVARIANT: an account requested after a planner, an account id not above the last one locked,
  and an exclusive request for an account held shared are refused; a nested transaction keeps its
  own order — `LockOrderTest`.
- @locks @facts — The account proofs carry the role and the restriction instants read by the
  locking statement itself, as a scalar projection and not as the `User` entity: an entity loaded
  earlier in the persistence context would hand back what it read before the lock was granted.
  INVARIANT: a ban committed before the lock is granted is in the proof although the entity was
  loaded before it — `AccountLocksIT`.

## Takeaway
- takeaway: a lock that is a call can be forgotten and a lock that is a value has to be asked for;
  the order then needs one place that knows it.

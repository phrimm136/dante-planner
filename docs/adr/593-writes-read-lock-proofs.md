# 593 writes-read-lock-proofs
epic: none · pr: none · supersedes: 590 @locks @proof, 001 @users @role-change @pessimistic-lock, 575 @restriction, 186 @moderation @restriction @coverage

## Decisions
- @locks @proof — A write to a row a lock guards takes the proof of that lock as a parameter and
  its query reads the proof: an account write takes `OwnedAccount` (or the proof of the life it
  acts on, below), a write to one planner's aggregate rows takes `LockedPlanner`, and a write
  to every planner of one owner (deactivation, reactivation, the purge) takes `LockedPlanners`,
  the proof that all of that owner's planners are locked, typed by the account life the lock was
  taken under. The proof is the one for the rows the statement writes, and the statement selects
  those rows by it. 590 left the locks as values
  no write asked for, so the order (lock, then read, then write) held only because each call site
  called things in that order. Every locking query now lives in a lock fragment; the rule's ignore
  list is empty. Repositories extend `Repository<T, ID>`, not `JpaRepository`, so no inherited
  `save` or `delete` goes around the parameter.
  REJECTED: a proof parameter the query does not read, or reads outside its selection — it
  compiles with a proof for another row. The user-moderation writes did this: they wrote the
  target's row holding only the actor's proof, read through a predicate that filtered nothing.
  REJECTED: an allowlist of writes still to convert — it existed while the conversion ran and is
  deleted; a list that may hold entries is a second rule.
  INVARIANT: every write method of a gated repository selects its rows by an equality on a
  proof's key, or carries `@UnlockedByDecision` with a reason; a proof compared with `<>`, a
  proof read only outside the selection, a write to a planner aggregate table without a planner
  proof, and a marker with a blank reason or on an aggregate table all fail —
  `GatedRepositoryRuleTest`. The rule reads the proof's key accessor, not the column it is
  compared with. A hand-written fragment has no query text: there the method's body passes its
  proof's key into a statement parameter, an entity's constructor, factory, builder or setter,
  or compares it with another value and throws on the branch where the two are unequal; a key
  read only into a log call, a null check or an assertion that compares nothing fails.
  INVARIANT: a statement that names a lock clause outside a lock fragment fails at run time in
  tests — `LockClauseCheck`; ast-grep `row-locks-live-in-lock-fragments` holds it in source.
  NON-GOAL: gating reads — a count taken before the account lock compiles; the creation limit is
  held by `PlannerCapRaceIT`, not by a type.
- @locks @liveness — A proof is readable only while the transaction that took its lock is live;
  its accessors refuse after that transaction's completion begins. 590 could not tell a proof
  returned from `TransactionTemplate.execute` from a live one.
  INVARIANT: a proof read after its transaction completed throws — `LockProofLivenessTest`.
- @locks @isolation — `LockOrder` refuses a lock in a transaction that is not READ COMMITTED or
  SERIALIZABLE. At REPEATABLE READ a read after the lock wait sees the snapshot taken before the
  wait, so the lock would guard a decision made on stale rows. The settings row takes no lock:
  its writers declare READ COMMITTED and arbitrate by the row count of a conditional write.
  REJECTED: re-reading with a locking read at REPEATABLE READ — every read after the lock would
  have to be a locking read, by convention.
  INVARIANT: a lock asked for at another isolation level is refused — `LockOrderTest`; the
  settings writers' isolation — `WriteIsolationDeclarationTest`.
- @locks @lives — An account proof names the life of the account it was taken in:
  `HeldAccount` and `OwnedAccount` for an active account, `DeactivatedAccount` for reactivation,
  `PurgeableAccount` for the purge. A write that acts on one life cannot be handed the proof of
  another.
  REJECTED: one exclusive proof with the life checked by each write — the check is the branch a
  write forgets.
- @locks @derived — A decision made from a locked account is a value derived from its proof:
  `UnrestrictedMember` (not banned, not timed out) and `StaffMember` (unrestricted and of a
  rank). A restricted route's write takes `UnrestrictedMember`, derived right after the account
  lock and before any other decision of the request, so a restricted member is answered with the
  restriction and not with a conflict or a validation refusal. A staff action's audit row, and
  a write that stores the actor, take `StaffMember`. Every staff action, role change included, derives its
  `StaffMember` through one admission (`StaffAdmission.admit`, `ModerationPolicy.requireActor`)
  that refuses in the route's order: banned, timed out, rank below the action, inactive or
  missing (403). Before this the ban was read before the lock on some paths and never under it
  for staff, so a ban committed after the route check did not stop the action.
  INVARIANT: a ban or timeout committed before the lock is granted refuses the member's write and
  the staff member's action, in both commit orders — `RestrictionRaceIT`,
  `RestrictedModeratorAuthorityIT`.
  INVARIANT: a restricted member's publish with a stale version, an invalid body or an id over
  the limit answers the restriction — `RestrictionEnforcementIT`.
- @moderation @restriction @coverage — Every write handler declares exactly one of `@Restricted`,
  `@RestrictionExempt(reason)` or `@RestrictedByState`, and an architecture rule fails the build
  when a handler declares none or more than one; a check placed by hand was missing from several
  handlers with nothing to detect the absence. `@RestrictionExempt` targets methods only. The
  declaration no longer runs a check: the service of a `@Restricted` handler derives
  `UnrestrictedMember` under the account lock, the service of a `@RestrictedByState` handler
  decides from the aggregate's state (078), and the shared hook judges the commit (@restriction
  below). The port shared declared for the hook to call the check is gone; shared still depends
  on no module, and the derivation is published by moderation.
  REJECTED: keeping hand-placed checks with no declaration — an absent check is invisible.
  REJECTED: deriving restriction from the freshness scopes a write declares — it is enforced only
  on paths a test exercises.
  REJECTED: a check in an interceptor before the transaction — it reads the account before the
  lock and borrows a second connection.
  INVARIANT: every write handler declares exactly one restriction annotation — the restriction
  coverage architecture rule.
- @restriction — What restriction owes a request is one `RestrictionDuty` born once in a handler
  interceptor's `preHandle`: a check due for a signed-in user of a `@Restricted` handler, a
  decision due for a `@RestrictedByState` handler, or nothing. The hook no longer runs the check
  itself at the first write transaction: the service derives `UnrestrictedMember` under the
  account lock, which discharges the duty, and the hook only judges the commit. A check the hook
  ran at transaction begin read the account before the lock.
  REJECTED: keeping the hook's check beside the derived value — two checks, one of them before
  the lock, and the answer came from whichever ran first.
  INVARIANT: a `@Restricted` request that commits a write without the derivation throws in every
  profile; a `@RestrictedByState` request without a decision throws or is counted by
  `restriction.on-undecided` — `RestrictionTransactionHookTest`.
- @users @moderation @lock-order — A staff action on an account (role change, ban, unban,
  timeout, clear-timeout) locks the actor shared and the target exclusive, ascending by id,
  through one function (`AccountLocks.lockActorAndTarget`); an actor who is the target takes one
  exclusive lock. Both locks answer with a value when the account is inactive (`HoldOutcome`,
  `OwnOutcome`), so the staff admission is answered first: an inactive actor gets the route's
  403 whatever the target is, and only a healthy actor is told the target does not exist (404).
  The rank rule reads the locked target's role, and the write takes the target's `OwnedAccount`.
  The role change keeps its exclusive target read under `SERIALIZABLE` (001): two changes to one
  target would otherwise both hold shared locks and deadlock on the write. Before this,
  moderation did not lock its target and arbitrated by a role predicate in the update, so a
  moderation racing a role change answered 404 for a user who existed.
  REJECTED: the actor exclusive, as before — it serializes a staff member's own requests for no
  decision that needs it.
  INVARIANT: an actor who is inactive at the lock is refused with 403 on themselves, on a
  missing target and on an inactive one, in either id order, and a healthy actor gets 404 for
  such a target — `AdminServiceTest`, `UserModerationServiceTest`,
  `RestrictedModeratorAuthorityIT`.
  INVARIANT: a moderation and a role change of one target wait for each other and decide from
  the committed row, with the actor's id above or below the target's — `UserWriteRaceIT`.
- @locks @create — A first save claims its planner id with an insert that ignores a duplicate
  key, under the owner's exclusive account lock, locks the row it claimed, and counts the
  owner's planners only when the claim inserted. A save that loses the claim takes the update
  path and gets that path's answer (a sync conflict, or a refusal for another owner's id). Before
  this the loser was answered in three ways by where the winner's commit landed. The body's
  version, category, season and content checks are one pure value computed from a game-data
  snapshot before the account lock, and acted on only after a claim that inserted and after the
  limit check; a loser discards it. The account lock never guarded game data, so reading the
  snapshot before the lock cannot change an answer, and a draft save no longer holds the lock
  across its parse. A first save that arrives through publish with a body still parses at the
  publish stage under the lock.
  REJECTED: refusing an invalid body before the claim — a loser with an invalid body would get
  400 where the update path answers a conflict or a refusal.
  REJECTED: a retry of the lost create in a fresh transaction — two code paths for one outcome.
  INVARIANT: two first saves of one id, and saves racing at the limit, leave one planner and at
  most the limit — `PlannerUpsertConflictIT`, `PlannerCapRaceIT`.
  INVARIANT: a claim loser with an invalid body gets the update path's answer, never 400, and
  the parse finishes before the account lock is requested — `PlannerFirstSaveParseIT`.
- @locks @vote — A vote writes only its own row and the counter; the catalog's recommended
  column is refreshed by the `PLANNER_RECOMMENDED` effect, which locks the planner in its own
  READ COMMITTED transaction. A vote that also wrote the catalog needed the planner lock on every
  vote. The recommended listing therefore changes one event dispatch after the vote that crosses
  the threshold.
  REJECTED: the planner lock on every vote — it serializes votes on a popular planner.
- @audit @applied — A staff action writes its audit row only when it changed state, and both
  cases give the client the same answer: the planner port answers
  `PlannerModerationOutcome.Applied` or `AlreadyInState`, and an unban or clear-timeout of a
  target that is not restricted writes nothing. A repeated hide keeps the first hide's reason,
  moderator and time.
  INVARIANT: a repeated takedown, unpublish, hide or unhide leaves one audit row, and an unban
  or clear-timeout of an unrestricted target leaves none — `ModerationControllerIT`,
  `FreshnessDeclarationIT`.
  NON-GOAL: a repeated ban or timeout — it rewrites the instant and the actor, so it changed
  state and is audited.

## Takeaway
- takeaway: a rule kept by a list of known cases is re-opened by every new case; a parameter the
  query must read, and one check with no exceptions file, close it.

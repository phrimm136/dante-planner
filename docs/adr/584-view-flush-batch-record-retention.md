# 584 view-flush-batch-record-retention
epic: none · pr: none

## Decisions
- @views @flush @retention — A nightly job deletes the records of applied view batches older than 7 days, except a record whose batch id Redis still lists, and deletes nothing when Redis cannot be read. The record exists so that a replayed batch is not applied twice (131 @views @flush), and a batch can be replayed only while its id is in the Redis registry of batches; every flush adds a record and nothing removed one, so the table grew by a row per flush for as long as the service ran. The purge runs at READ COMMITTED: no index leads with the applied time, so the delete reads the whole table, and at READ COMMITTED it keeps no lock on a record it does not delete, which leaves the flush's insert unblocked.
  REJECTED: deleting the record as soon as the batch key is deleted — two runners can overlap once the flush lock expires, and the second runner's insert would then succeed and apply the batch again.
  REJECTED: retention by age alone — a batch whose replay keeps failing stays listed past any age, and purging its record makes the next successful replay a second application.
  REJECTED: reading an unreachable registry as empty — it would purge the record of a listed batch during exactly the outage that leaves batches listed.
  REJECTED: an index on the applied time — the table stays near a week of flushes, and the purge is one statement a night.
  INVARIANT: a record whose batch id is in the Redis registry survives the purge whatever its age — ViewFlushBatchRetentionIT and PublishedPlannerSplitReadIT.
  INVARIANT: the purge deletes nothing when the registry cannot be read — DegradationIT.
  INVARIANT: the retention window is longer than the flush job's lock can be held, so no runner still holding a batch's increments outlives that batch's record — unenforced.
  NON-GOAL: bounding the Redis registry itself — a listed batch is one that still needs replaying, and its failure is already counted and alarmed.
  Re-check [assert]: `rg -q 'APPLIED_RETENTION_DAYS = 7' backend/src/main/java/org/danteplanner/backend/planner/service/ViewFlushBatchRetentionService.java`

## Takeaway
- takeaway: an idempotency record is needed for as long as its operation can be retried and no longer; the retry's own registry, not a clock, says when that ends.

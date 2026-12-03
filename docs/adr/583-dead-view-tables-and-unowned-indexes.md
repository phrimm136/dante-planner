# 583 dead-view-tables-and-unowned-indexes
epic: none · pr: none

## Decisions
- @schema @views @bookmarks — The `planner_views` and `planner_bookmarks` tables are dropped, with the view entity, its repository and the account purge's view delete. Neither table has a writer: view dedupe is the per-day Redis key of 131 @views @redis, bookmarks were removed by 076, and the purge was the last statement that named `planner_views`. The projection deletes that 199 @accounts @purge @isolation walks from are now the `deleteAllByPlannerIds` methods alone.
  REJECTED: keeping `planner_views` as a record of who viewed what — its rows end at the release that moved recording to Redis, so it is not a continuous record, and nothing reads it.
  REJECTED: dropping the table in the release that stopped writing it — pods of the previous image keep inserting during a rolling deploy.
  INVARIANT: neither table exists after the migrations — SchemaInventoryIT.
  NON-GOAL: rolling back to an image older than the move to Redis — that image writes `planner_views`.
  NON-GOAL: an account purge on a previous-image pod while this change deploys — its view delete fails on the missing table, the failure is logged for that account, and the next nightly run deletes it.
  Re-check [absent]: `rg -n 'planner_views|planner_bookmarks' backend/src/main/java`
- @index @inventory — An index no production query can use is dropped: on `notifications` the duplicate of the unique `public_id` key, the two indexes over the retired `read` column, the `created_at` index and the `planner_id` index; on `users` the `banned_at`, `username_epithet` and `deleted_at` indexes and the composite the unique `username_suffix` key already serves; on `moderation_actions` the `target_type` and `action_type` indexes. The evidence is every production query matched against every secondary index, and EXPLAIN on the primary for each candidate; usage counters do not exist, because the primary runs with `performance_schema` off.
  REJECTED: turning `performance_schema` on to read usage counters first — it takes a primary reboot, and counters restart from zero, so nightly and weekly paths need weeks before a zero means unused.
  REJECTED: also dropping the comment-vote index that is a prefix of its primary key — the optimizer picks it over the primary key for the upvoted-ids read because it is narrower.
  INVARIANT: none of the dropped index names exists after the migrations — SchemaInventoryIT.
  NON-GOAL: dropping the retired `read` and `deleted_at` columns of `notifications` — a column drop rebuilds the table, and a test already keeps production SQL off both columns.
- @index @replacement (taste) — Three indexes are added for paths that scanned: `planner_comments (planner_id, created_at)` replaces `(planner_id, deleted_at)`, whose second column no query reads, and serves the thread read without a sort; `notifications (read_at)` serves the nightly purge of read notifications; `user_settings (notify_new_publications, user_id)` serves the publication fan-out, which read every user to find the few who opted in. The comment index is created in the statement that drops its predecessor, because the foreign key to the planner needs an index leading with `planner_id` at every moment.
  REJECTED: an index for the moderation log's newest-first read — 020 @index @access-path lets a rare path scan, and the table is empty in production, so no plan at realistic volume could justify it.
  REJECTED: running the read purge at READ COMMITTED and keeping the scan — it removes the locks but still reads every notification each night as the table grows.
  INVARIANT: the three indexes exist with these columns in this order — SchemaInventoryIT.

## Takeaway
- takeaway: an index or a table outlives its reader silently; the inventory is checked by walking from the queries to the schema, not from the schema to a guess about who might need it.

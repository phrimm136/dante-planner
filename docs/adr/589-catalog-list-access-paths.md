# 589 catalog-list-access-paths
epic: none · pr: none

## Decisions
- @filters @key @publication-time — The primary keys of `planner_entity_filter` and
  `planner_keyword_filter` carry the planner's `first_published_at` between the facet and the
  planner id: `(entity_type, entity_id, first_published_at, planner_id)` and
  `(keyword, first_published_at, planner_id)`. With the facet followed directly by the planner id,
  one facet's rows sat in id order, so a newest-first page read every match and sorted it (59 ms at
  100 times production data, 0.38 ms when the same page was forced through the catalog's recency
  index). `first_published_at` is written once, by the first publication, and a republication
  leaves it, so the wider key keeps one row per facet and planner. The rebuild procedure reads the
  time from the publication row once and names it in its insert and in its existence probe, which
  stays a point lookup.
  REJECTED: a secondary index `(facet, first_published_at, planner_id)` beside the old key — a
  second copy of the key on a 180,000-row table that every planner save rewrites (020 @index
  @epoch: replace, do not accrete).
  REJECTED: hinting the old query to walk the catalog's recency index — fast when most planners
  hold the facet, a walk of the whole catalog when few do.
  REJECTED: keyset pagination — it removes the offset, not the sort, and the page contract carries
  a total the client pages by.
  INVARIANT: a filter row's `first_published_at` equals its planner's and survives unpublishing and
  republishing — `PlannerPublishFlowIT`.
  INVARIANT: concurrent rebuilds of two planners that are neighbours in the key, by adjacent
  publication times or by adjacent ids at one time, never deadlock —
  `PlannerFilterRowsConcurrencyIT` (500 rounds per adjacency, none deadlocked, at least 499
  overlapped; an overlap shows the two rebuilds ran at once, not that they contended for a lock). 185 @catalog @rebuild-diff measured the same property on the earlier
  key, where neighbours were adjacent ids only.
  NON-GOAL: auditing the time of a filter row in the drift reconciler — the row takes it from the
  publication row in the transaction that writes both, and nothing changes it afterwards.
- @list @driver — A list request reads its page from one driving table chosen by the application
  and checks every other condition by point lookup. A title search drives from `planner_catalog`
  through the FULLTEXT index; otherwise the first entity filter drives from
  `planner_entity_filter`; otherwise the first keyword from `planner_keyword_filter`; otherwise
  `planner_catalog` through its recency index. Each remaining condition is a correlated `EXISTS`
  carrying `NO_SEMIJOIN`, and a facet-driven page always looks the planner up in `planner_catalog`,
  since catalog membership is the visibility predicate (016 @planner_catalog). Left to itself the
  optimizer drove from the filter table and sorted.
  REJECTED: letting the optimizer order the joins — the plan then depends on statistics, and the
  plan it chose is the one this decision removes.
  REJECTED: driving from the rarest facet by its row count — it needs a count per facet on every
  request; on a term table of the same key shape a near-universal driver cost 411 ms against 34 ms
  for a selective one, so this becomes worth its statement when a request that names a common
  entity before a rare one is slow.
  NON-GOAL: a tiebreaker among planners published in the same microsecond on the catalog-driven
  list — the facet-driven lists break the tie by planner id; the catalog's recency index does not
  hold the id next to the time.
- @list @id-page — The list first selects the page's planner ids and then loads those rows by id.
  The statement is native SQL held as a value that a pure function builds from the parsed request;
  request values are bound parameters. A repository fragment on the catalog repository executes it
  through the entity manager. On production data (921 rows) the full-row select read the whole
  table and sorted, while the id-only select read the recency index alone.
  REJECTED: one statement joining the id page back to the catalog — the joined page needs its own
  sort, so the statement under the access-path gate would always show a filesort.
  REJECTED: JPA Specifications — a Specification cannot name the driving table or carry an
  optimizer hint.
  REJECTED: a JDBC-template class beside the repository — a service test may mock only Spring Data
  repositories (171), and the statement budget counts only statements that pass through Hibernate.
  NON-GOAL: dropping the count — the page contract carries a total; a facet-driven count walks that
  facet's whole run.
- @list @access-path @gate — A containerized test explains the generated id-page statement of
  twelve list shapes without a title search, each driver with each kind of remaining condition, on
  seeded and analyzed tables, and fails on a filesort,
  a temporary table, a full scan, or a driving index other than the expected one (020 @index
  @access-path: EXPLAIN under realistic data volume is the gate).
  INVARIANT: each explained list shape reads newest-first from its driving index
  without sorting — `CatalogAccessPathIT`.
  NON-GOAL: the title-search shapes — their matches are sorted (588 @title-search @fulltext).

## Takeaway
- takeaway: a key that ends in an arbitrary id cannot serve an ordered page; when the order column
  never changes, it belongs inside the key, and the access path is then a property a test can hold.

# 588 title-search-terms
epic: none · pr: none · supersedes: 016 @title-search @fulltext @ngram

## Decisions
- @title-search @title-only — The list's `q` parameter matches the planner's title and nothing
  else; a keyword is found through the `keyword` parameter. The earlier predicate ORed the FULLTEXT
  match with an existence check on the keyword index, and no index serves an OR across two tables:
  the search count read the whole catalog (237 ms at 100 times production data, under 5 ms at
  production size). The frontend already sends keywords in `keyword` and documents `q` as the title.
  REJECTED: keeping title-or-keyword as a UNION of two indexed arms — both arms use an index, but
  the list then carries two shapes of page and count for a match no caller asks for.
  REJECTED: keywords inside the searched text — keyword values are internal identifiers, some of
  them numeric (`9154`, `9828`), so a search for `15` would return every planner tagged `9154`, and
  a renamed keyword would need the rename applied to every search word.
  INVARIANT: a planner whose only match is a keyword is not returned by `q` —
  `PlannerTitleSearchIT`.
- @title-search @all-words — A title matches when it contains every searchable word of the query,
  in any order. The boolean expression is `+"w1" +"w2"`: each word is a required phrase.
  REJECTED: any word matches (the earlier expression, phrases joined by spaces) — `bleed squad`
  returned every title holding either word.
  INVARIANT: the order of the words does not change the result, and a word of at most 129 code
  points that is absent from a title excludes it — `PlannerTitleSearchIT`.
- @title-search @phrase-limit — A word longer than 129 code points is required by its first 129.
  MySQL refuses a longer single word as a phrase (error 191, "Too many words in a FTS phrase or
  proximity search": at token size 2 a phrase holds at most 128 bigrams), and the request then
  answered 500. The cut can only widen the result: a title holding the whole word holds its
  first 129 code points too.
  REJECTED: refusing the request — a title may hold a word that long, and its own text must find it.
  REJECTED: dropping the word from the requirement — the result would then ignore the one word
  the query is made of.
  REJECTED: a lower bound on the query's length — the limit is per word, and 129 characters of
  several words is an ordinary query.
  INVARIANT: a word longer than the limit finds a title that holds it, and the request answers
  200 — `PlannerTitleSearchIT`, `TitleSearchTest`.
- @title-search @no-stop-words — The title index holds no stop words: the migration turns
  `innodb_ft_enable_stopword` off for its session and rebuilds `planner_catalog`, and a word is then
  found by all of its bigrams. InnoDB's default stop-word list has the one-letter words `a` and
  `i`, and with it the ngram parser drops every bigram that holds either letter and every bigram
  equal to a two-letter stop word. Measured on mysql 8.4.11: on the default index `sinking` found
  "Banking guide" beside the two titles holding it, and `air`, `data` and `is` found nothing
  although titles held them; on an index built with the setting off `sinking` found only its own
  two titles, `air` and `is` theirs, and `sinking is` the one title holding both.
  The table stores the setting whenever it is rebuilt and at no other time. A rebuild from a
  session with the setting on (`ADD COLUMN`, `OPTIMIZE TABLE`, `ALTER TABLE … FORCE`, `TRUNCATE`)
  brought the stop words back; dropping and adding the index in one `ALTER` kept the stored
  setting, so the migration rebuilds the table with `FORCE`; a restart, a delete and refill and a
  title update kept it. A replica applies the rebuild with its own server's setting: with the
  primary's session off and the replica's server on, the replica's index kept its stop words.
  Both RDS parameter groups therefore turn the setting off, which covers every later rebuild and
  the replica's applier, and the replication harness and the two-region compose stack run their
  servers the same way. The shared test database keeps MySQL's default, so the search tests prove
  the migration and fail on a later migration that rebuilds the table with the setting on.
  REJECTED: stripping stop words from the query in the application — it keeps an all-words query
  from coming back empty, and leaves `sinking` matching "Banking guide" and `air` matching nothing;
  the rule it needs (a word survives when one of its bigrams holds neither `a` nor `i` and is no
  two-letter stop word) copies a server default into the application.
  REJECTED: the migration's own setting alone — the first later rebuild of the table, on
  either server, silently undoes it, and the replica never gets it.
  REJECTED: dropping the index and adding it again in two statements — it resets the setting, and
  between the two statements every `MATCH` on the table fails.
  INVARIANT: a title is found by its own text whenever that text holds a searchable word, and a
  word is not found by a title that shares only some of its bigrams — `PlannerTitleSearchIT`.
  INVARIANT: a replica whose server runs with the setting off finds what the primary finds —
  `ReplicaLagIT`.
  NON-GOAL: a replica whose applier started with the setting on — it rebuilds with stop words
  whatever the migration's session says; the parameter group is applied and replication restarted
  before the release.
- @title-search @unsearchable-words — The application cuts the query into words and drops every
  word shorter than the index's token size of two code points, so no requirement can empty the
  result by itself; a query with no word left answers an empty page without a statement. A word is
  a run of letters, digits and underscores of the basic plane; every other character separates
  words, as it does on the server, so boolean operators and quotes in the input are text.
  Measured on the index without stop words: each of 39 titles in eight scripts was found by the
  expression built from its own text, `T_T` and `foo_bar` were found as one word each, and a
  required one-syllable word (`덱` beside `공략`) emptied the result.
  REJECTED: failing the request when a word cannot be searched — a Korean query commonly holds a
  one-syllable word beside longer ones.
  INVARIANT: the application's token size equals the server's `ngram_token_size` —
  `PlannerTitleSearchIT`.
  INVARIANT: a query with no searchable word sends no statement — `PlannerQueryCountIT`.
- @title-search @fulltext — The search stays on the InnoDB FULLTEXT index with the ngram parser.
  REJECTED: a bigram table of plain rows (`gram`, `planner_id`), rebuilt with the planner's other
  search rows — it is versioned, so it would not lose a planner while its title changes, but it
  costs up to 254 rows per title, a second rebuild procedure and a `LIKE` check per word, for a
  miss that touches one planner during its own title change.
  REJECTED: one term table for bigrams, keywords, entities, category and shelf
  (`kind, term, first_published_at, planner_id`) — measured on mysql 8.4.11 with 50,000 planners
  and 1.07 million rows: one term read 20 rows in 0.5 ms; three terms took 5 ms as one `EXISTS` per
  term, 24 ms as a fixed-shape `IN` with a count (the row-constructor `IN` was not used as a range)
  and 556 ms as `GROUP BY … HAVING`; a near-universal driving term took 411 ms where a selective one
  took 34 ms, so the application still had to choose the driving term. It also stores integer
  entity ids as strings, which 016 @inverted-index rejected, and replaces both filter tables and
  their rebuild.
  REJECTED: a search engine beside the database — results are ordered by publication time and
  nothing ranks them, so the engine would add a store to keep in step for no behaviour the list
  needs.
  NON-GOAL: finding a planner while its title is being changed — InnoDB's full-text state is not
  versioned: a title change marks the old document deleted at once while the new row version is not
  yet visible, and a search missed the row in 3,863 to 4,816 of 20,000 runs, and in 19,960 of
  20,000 inside a REPEATABLE READ transaction.
  NON-GOAL: a search page read without sorting — the matches are sorted by publication time; on a
  50,000-row catalog 10,000 matches cost 71 ms and 1,000 cost 10 ms, each remaining filter being a
  primary-key lookup of 0.003 ms.
- @title-search @bound — `q` is refused above 200 characters at the request boundary, the bound the
  frontend router applies. The backend had none, and the number of required phrases grows with the
  input.
  INVARIANT: a `q` of 201 characters answers 400 `VALIDATION_ERROR` — `PlannerTitleSearchIT`.

## Takeaway
- takeaway: an OR across two indexes is a scan; when one arm already has its own request
  parameter, the cheaper fix is to stop offering it twice.

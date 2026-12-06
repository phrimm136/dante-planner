# Multi-region request paths

How a request actually travels through this system when the database primary lives in one region
and the pod serving the request lives in another. Written at code level: which endpoint enters
which function, what that triggers, and what breaks if it is removed.

Package prefix `org.danteplanner.backend` is omitted from paths below.

---

## 1. What lives where

```
                 Oregon (us-west-2)                 Seoul (ap-northeast-2)
                 ------------------                 ----------------------
  MySQL          RDS PRIMARY  ...................>  read replica
                 (all writes, both regions)         (async GTID replication)

  Redis auth     PRIMARY (durable)  .............>  regional replica
                 rotation families,                 read-local for blacklist
                 blacklist, freshness markers,      checks; SSE subscribe
                 ShedLock, SSE publish

  Redis          local ephemeral                    local ephemeral
  rate-limit     (never cross-region)                (never cross-region)

  Pods           k3s DaemonSet                      k3s DaemonSet
```

Two consequences follow from this picture, and most of the rest of the document is their
elaboration:

- **Every write crosses the WAN when served from Seoul.** There is no write forwarding. A Seoul pod
  opens a connection to the Oregon primary and pays the round trip.
- **Reads are served locally where possible**, which means a Seoul read can be *stale* relative to
  a write the same user just made.

Configuration for the split lives in `shared/config/RoutingDataSourceConfig` (pools),
`shared/config/RedisConnectionConfig` (the four Redis roles), and `backendConfig` in
`deploy/chart/values-{oregon,seoul}.yaml`. Both regions turn on
`datasource.routing.enabled` and list their read sources in order under
`datasource.read-sources`: Seoul reads its replica first and the primary second, Oregon the
primary first and the Seoul replica second (`shared/config/ReadSourcesConfig`).

---

## 2. The routing decision

One class decides which physical pool a query reaches:
`shared/config/ReadOnlyRoutingDataSource.determineCurrentLookupKey()`.

```java
RoutingKey override = OVERRIDE.get();          // a ThreadLocal pin
if (override != null) return override;
return TransactionSynchronizationManager.isCurrentTransactionReadOnly()
        ? RoutingKey.REPLICA
        : RoutingKey.PRIMARY;
```

That is the whole rule, and it has one large implication:

> **`@Transactional(readOnly = true)` is a routing instruction, not an optimization hint.**
> Adding it to a service method moves that method's reads to another continent's replica.
> Removing it moves them back to the primary and adds WAN latency to a read.

Two keys exist (`shared/config/RoutingKey`): `PRIMARY` and `REPLICA`. A read that the freshness
markers send past the replica (§5) lands on the next read source, in Seoul the primary-read pool.
Pool sizes are in `shared/config/PoolLedger`.

The datasource bean is a `LazyConnectionDataSourceProxy` wrapping the router, so the routing
decision is deferred until the first statement — a transaction that opens and never queries
borrows no physical connection.

---

The load balancer's cookie affinity (`__cflb`) is honored regardless of the client's geography:
a cookie issued by one region routes that client's later requests to the same region's pool from
anywhere, so it pins a client to a region without a public bypass of health-based failover.

## 3. Filter chain: what wraps every `/api/**` request

```
 servlet container
   └─ CrossOriginWriteFilter        shared/security/    unsafe methods need an allowed Origin
        └─ JwtAuthenticationFilter  shared/security/    reads access token from COOKIE,
        │                                               consults TokenBlacklistService (auth Redis)
        └─ MdcLoggingFilter
             └─ (Spring Security authorization)
                  └─ FreshnessStampFilter   shared/freshness/    registered separately, LOWEST_PRECEDENCE
                       └─ DispatcherServlet → controller
```

`FreshnessStampFilter` is registered in `shared/freshness/FreshnessConfig` as a `FilterRegistrationBean` on
`/api/*` with `LOWEST_PRECEDENCE`, so it is the **innermost** filter — it wraps the controller and
therefore wraps the transaction. It is registered only when `datasource.routing.enabled=true`,
which both regions set: Oregon reads its primary first and falls back to the Seoul replica, so it reads markers too. The same flag wires marker raising, so a region running with routing off
raises no freshness markers for the writes it serves.

---

## 4. Which commits a response answers for: GTID capture

The problem: a user publishes a planner (write → Oregon primary), then immediately lists their
planners (read → Seoul replica), and replication has not caught up. The answer is the freshness
markers (§5): the response raises a marker for each scope the request changed, holding the GTIDs of
the request's commits. This section is how those GTIDs are known.

### 4a. Capture, on the way out

| Step | Code | What happens |
|---|---|---|
| 1 | `FreshnessStampFilter.doFilterInternal` | calls `writeCapture.begin()` — opens a capture window on this thread |
| 2 | `GtidCapturingDataSource.getConnection` | lends the PRIMARY pool's own connection, after registering the data source's one session-state listener on its physical `JdbcConnection` |
| 3 | the listener, `GtidCapturingDataSource.ownGtidsOf` | the driver calls it inline while it parses each statement response, on the thread that sent the statement; it yields the OWN_GTID each `SESSION_TRACK_GTIDS` change names, and nothing for a response that names none |
| 4 | `GtidWriteCapture.recordCommit(gtid)` | accumulates into this thread's capture window and counts `gtid.capture`; a thread with no open window records and counts nothing |
| 5 | `FreshnessStampAdvice` before a body is written, else `FreshnessStampFilter` after the chain | `MarkerStamp.stamp()`: raises the markers of the declared scopes to the captured GTID set, then waits for a Redis replica |
| 6 | `FreshnessStampFilter` finally | `writeCapture.clear()` |

Why a listener on the connection and not a transaction-manager synchronization: the GTID arrives on
the OK packet of the statement that committed, on the **physical connection that committed**, and an
`afterCommit` callback can only look that connection up again. Under `JpaTransactionManager` the
lookup answers wrongly — Hibernate commits on a connection taken from the `EntityManager`, while the
`ConnectionHolder` bound for the `LazyConnectionDataSourceProxy` is never materialised, so unwrapping
it borrows a *fresh* pooled connection carrying no session state. The listener is handed the
response itself, so it needs no lookup, and it hears every statement that commits: an explicit
`commit()`, an autocommit write, and every transaction the request commits, including the
`REQUIRES_NEW` transaction an `AFTER_COMMIT` listener opens: a publish commits twice — the main
transaction and the filter-index rebuild — and the marker must cover both or a follow-up read waits
only for the first.

Why a window rather than a bare ThreadLocal: scheduled tasks and Flyway commit transactions too, on
threads that never enter the filter. `recordCommit` returns when no window is open, so those commits
cost nothing and leave no state behind.

**Two switches must both be on** for OWN_GTID to work:

- server: `session_track_gtids=OWN_GTID` (`aws_db_parameter_group` in `terraform/rds/main.tf`).
  It seeds a SESSION variable at connect time, so pooled connections keep the old value until they
  rotate — a parameter change is not visible until pods restart or `maxLifetime` cycles.
- driver: `trackSessionState=true` on the **application** JDBC url — see
  `application-prod.properties`. Not on Flyway's url.

Connector/J holds its session-state listeners through weak references and skips a listener equal to
one already registered, so the data source keeps one listener in a field and registers it on every
lease: a connection lent again is not listened twice, and the listener is never collected while the
data source lives.

**The application refuses to boot unless both switches are on.** The `trackedPrimary` bean
(`RoutingDataSourceConfig`) reads `SELECT @@session_track_gtids` and the driver's `trackSessionState`
on one primary connection, and `TrackedPrimary.parse` throws unless they are `OWN_GTID` and `true`; the
capturing data source takes only a `TrackedPrimary`. A response that names no GTID therefore means the
statement wrote nothing, and raises no marker. A tracking setting changed after boot is not detected:
writes on connections that no longer track raise no markers, and a read after such a write can be
served stale from a lagging source until replication applies it. `gtid.capture` counts the GTIDs
recorded into open windows; a fleet that writes and counts none is the sign.

## 5. Read consistency: freshness markers

Every reader relies on the markers, the writer included: a write raises a marker in auth Redis for each scope it changes (an entity, an owner's list, an
author, the public catalog), holding the GTID set that made the change.

```
read-only service method returning ScopedRead (planner and comment reads)
   └─ FreshnessReadAspect (outside the transaction)
        └─ FreshnessReadGuard.read
             ├─ load on the chosen source (replica first)
             └─ decide(scopes, source)
                  ├─ authoritative source → serve
                  ├─ no marker, or a marker applied before the load began → serve
                  ├─ marker not applied → wait up to the bound on that source
                  │     ├─ applied within the bound → load again there (once per source;
                  │     │    a newer unapplied marker after that skips without waiting)
                  │     └─ timeout → skip the source, load on the next one
                  └─ marker store unreadable → read an authoritative source
```

With no healthy authoritative source left, the read answers 503 `READ_TEMPORARILY_UNAVAILABLE`.
A by-id read loads its row without the visibility filter and decides visibility after the
markers, so a miss knows whether the row was absent or hidden; both answer the same 404 body.
Every other read-only service method declares mandatory propagation, a pending marker or an
exemption, and `FreshnessReadCoverageTest` fails the build otherwise.

---

## 6. Write path: publish, end to end

`POST /api/planner/md/{id}/publish` → `PlannerPublishingController.publishPlanner`
`POST /api/planner/md/{id}/unpublish` → `PlannerPublishingController.unpublishPlanner`

`PUT /api/planner/md/{id}/publish` → `PlannerPublishingController.setPublished` is a deprecated
delegate, kept for one release so tabs holding the previous bundle keep working. It resolves the
body's `published` flag to one of the two handlers above and is charged against the same
`CRUD:publish` bucket, so a client crossing over between them draws from one allowance.

```
1. RateLimitInterceptor charges CRUD:publish              rate-limit Redis (LOCAL, never cross-region)
2. body carries a document?
   ├─ yes → PlannerPublishingService.publish(userId, deviceId, id, content)
   │         └─ plannerCommandService.save(...)            account lock, planner lock, then ONE
   │                                                        aggregate load, reused below
   │                                                        → PRIMARY (write tx), cross-region
   └─ no  → PlannerPublishingService.publish(userId, id)
             └─ account lock, restriction check, then the planner lock (ADR 593)
                                                            → PRIMARY (write tx), cross-region
3. applyPublish(userId, planner)
     ├─ title and content validated                        ← before any mutation; a refusal writes nothing
     ├─ planner.publish() reports NONE → return, NO write   ← idempotent; raises no marker
     ├─ plannerRepository.save
     ├─ plannerCatalogService.onBecameVisible
     ├─ subscriptionService.createSubscription
     └─ first publish? recordDomainEvent(PLANNER_PUBLISHED)   same transaction as the write
4. transaction commits  → the GtidCapturingDataSource listener reads the OK packet → capture (§4a)
5. AFTER_COMMIT: DomainEventDispatcher derives PlannerPublishedEffect in its own transaction
     ├─ notifications.notifyPlannerPublished(...)         (§8)
     └─ EffectPushQueue.broadcast(...)                    sent after the dispatch commits; Redis, cross-region (§7)
6. FreshnessStampAdvice (or the filter, for a bodiless answer) raises the markers of the changed
   scopes for every commit in steps 3–5
```

Unpublish runs the same shape through `applyUnpublish`, charged against `CRUD:unpublish`: no
validation, and `plannerCatalogService.onBecameInvisible` in place of the visibility and
subscription calls. It publishes no event, so step 5 does not run.

Three design points that are load-bearing:

- **The aggregate is loaded once.** `save` hands the stored planner and both lock proofs to
  `applyPublish`, which reuses them. Reading it back by id would be three cross-region round trips for one publish.
- **Publishability is decided before the aggregate moves.** A planner that fails validation is
  refused without a write, so a rejected publish raises no marker. The rollback is not
  what keeps the stored state intact.
- **The fan-out runs after commit, not inside.** An `INSERT ... SELECT` nested inside the publish
  transaction takes locks on rows that transaction already holds and self-deadlocks. The publish
  commits a `PLANNER_PUBLISHED` event row and the dispatcher runs the fan-out in a transaction of
  its own, so notifications never persist for a publish that rolled back.

---

## 7. SSE: why every dispatch goes through Redis

An SSE emitter lives in the memory of exactly one pod. `shared/sse/SseService.sendToUser` /
`broadcastToAll` / `notifyAccountSuspended` / `invalidateSettingsCache` write to *that pod's*
emitters only. A user connected to a different pod — or a different region — sees nothing.

So call sites never dispatch. An effect arm enqueues its push on the dispatch's `EffectPushQueue`,
and the queue publishes after the dispatch commits:

```
effect arm                         enqueues                  channel
----------                         --------                  -------
PlannerPublishedEffect             .broadcast                sse:broadcast
PlannerRecommendedEffect           .userEvent                sse:user
CommentReceivedEffect              .commentEvent, .userEvent sse:comment, sse:user
ReplyReceivedEffect                .commentEvent, .userEvent sse:comment, sse:user
AccountSuspendedEffect             .accountSuspended         sse:user
SettingsChangedEffect              .settingsInvalidation     sse:user
```

Publish goes to the **auth Redis primary** (Oregon, cross-region from Seoul).
`shared/sse/SseSubscriberConfig` subscribes each pod to its **local** Redis (`redis.sse-local.*`,
a regional replica). `SseRedisSubscriber.onMessage` then performs the local dispatch on every pod.

Two rules keep this from breaking:

1. **Publishing never happens inside a dispatch method.** If `broadcastToAll` published, the
   subscriber that received an event would re-publish it, and pods would ping-pong forever.
   `architecture/SseDispatchBoundaryTest` fails the build if a dispatch method is called from
   outside `shared/sse`.
2. **The delivered shape depends on the event type.** `shared/entity/SseEventType` carries
   `deliversRawPayload()`. Sync events (`created`/`updated`/`deleted`/`comment:added`) hand the
   client the whole envelope, because the client reads its routing fields. Notification-style
   events (`notify:*`, `account_suspended`) hand over the payload alone, because their client
   schemas require the payload's fields at the top level. `SseRedisSubscriber.clientPayload()`
   applies this. Getting it wrong does not fail any backend test — it fails client-side validation.

`excludeUserId` rides the envelope so the *dispatching* pod can exclude the author, since that pod
is not the one that published. It must not reach clients; delivering the raw payload for broadcast
events is what keeps it server-side.

---

## 8. Notification fan-out

`NotificationDispatchService.notifyPlannerPublished` is one statement:

```sql
INSERT IGNORE INTO notifications (user_id, content_id, notification_type, public_id, planner_id, planner_title)
SELECT s.user_id, :plannerId, 'PLANNER_PUBLISHED', UUID_TO_BIN(UUID()), UUID_TO_BIN(:plannerId), :plannerTitle
FROM user_settings s JOIN users u ON u.id = s.user_id
WHERE s.notify_new_publications = true AND u.deleted_at IS NULL AND s.user_id <> :authorId
```

The recipient filter runs in the database, so the dispatch pays one round trip regardless of
subscriber count. `INSERT IGNORE` against the `uk_notification_dedup` unique key
`(user_id, content_id, notification_type)` makes a re-publish idempotent without a per-recipient
probe. `PlannerPublishedEffect` calls it inside the dispatch's transaction, after the publish has
committed (§6).

---

## 9. Scheduled work

`shared/config/TaskSchedulerConfig` declares `taskScheduler` (`@Primary`, pool from
`spring.task.scheduling.pool.size`, default 4). Every `@Scheduled` method that does not name a
scheduler runs on it.

It is declared explicitly because Spring Boot's `TaskSchedulingAutoConfiguration` is
`@ConditionalOnMissingBean(TaskScheduler.class)`: the probe and heartbeat schedulers are
`TaskScheduler` beans too, so without this declaration the framework's own pool backs off and
`spring.task.scheduling.pool.size` goes unread. The pool needs spare threads, so a task blocked on
a hung cross-region write does not stop the others.

Jobs that must run once per *fleet* rather than once per pod take a `@SchedulerLock` over the
shared auth Redis: `UserCleanupScheduler.cleanupExpiredUsers`,
`NotificationService.cleanupOldNotifications`.

---

## 10. Degradation ladder

What happens when the far region is unreachable, and which knob governs it:

| Failure | Bound | Where set | Client sees |
|---|---|---|---|
| Primary blackholed (connect hangs) | `connectTimeout` / `socketTimeout` 10s | app + replica JDBC urls (`application-prod.properties`) | write → 503 `WRITE_TEMPORARILY_UNAVAILABLE`; reads keep serving from the replica |
| Request pool exhausted | Hikari `connectionTimeout` 5s | `RoutingDataSourceConfig` (primary, replica) | 503 rather than a pinned thread |
| Auth Redis unreachable | Lettuce command timeout 3s | `RedisConnectionConfig.authRedisConnectionFactory` | blacklist check fails **open**; `blacklist_check_skipped_total` increments |
| Rate-limit Redis unreachable | — | — | 503 `RATE_LIMIT_TEMPORARILY_UNAVAILABLE` |
| Flyway migration | deliberately **unbounded** | `spring.flyway.url` has no timeouts | a long migration is not aborted mid-change |

Typed codes live in `shared/exception/DegradationErrorConstants`; mapping is in
`shared/exception/GlobalExceptionHandler`. These are deliberately not reported to Sentry — they are
expected states, not defects.

---

## 11. Endpoint map

| Base path | Controller | Region-relevant behavior |
|---|---|---|
| `/api/planner/md` | `PlannerCommandController` (`PUT /{id}` upsert) | write → primary; raises its markers |
| | `PlannerPublishingController` (`POST /{id}/publish`, `POST /{id}/unpublish`; `PUT /{id}/publish` a deprecated one-release delegate) | §6; publish records a PLANNER_PUBLISHED event whose arm notifies and broadcasts after the dispatch commits |
| | `PlannerEngagementController` (vote, `PUT` and `DELETE /{id}/subscription`) | writes → primary; the subscription requests are state-targeted and idempotent |
| | `PlannerQueryController`, `PublishedPlannerController` | reads → replica; each read is decided by its freshness markers (§5) |
| `/api/sse` | `SseController` (`GET /subscribe`) | subscribes to local Redis fan-out |
| `/api/auth` | `AuthController` (`GET /google/callback`) | a **mutating GET** — commits a user row, so it raises that user's marker (the capture is transaction-driven, not method-driven) |
| `/api/user` | `UserController` (settings) | write → primary; records a SETTINGS_CHANGED event whose arm invalidates every pod's cached settings after the dispatch commits |
| `/api/notifications` | `NotificationController` | inbox reads → replica |
| `/api/moderation`, `/api/admin` | `ModerationController`, `AdminController` | writes → primary; a timeout or ban records an ACCOUNT_SUSPENDED event whose arm sends the notice |
| `/api` | `CommentController` | writes → primary; comment events fan out on `sse:comment` |

---

## 12. If you change one of these, check the others

- Adding `@Transactional(readOnly = true)` to a service method **moves its reads to the replica**.
  If any caller depends on reading its own recent write, it needs a `ScopedRead` return that declares
  its scopes (§5), or mandatory propagation inside a caller that already decides.
- Adding a new SSE dispatch call site requires publishing, not dispatching — the boundary test will
  fail the build otherwise — and requires deciding `deliversRawPayload` for the event type.
- Adding a `@Scheduled` method puts it on the shared scheduler. If it can block on a cross-region
  call for a long time, consider whether it needs its own, and remember that declaring a scheduler
  bean has fleet-wide consequences (§9).
- Adding a JDBC url parameter must be applied to the application and replica urls but not Flyway's.

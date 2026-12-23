# 607 tests-drive-scheduled-work
epic: none · pr: none · supersedes: 171 @tests @schedules

## Decisions
- @tests @schedules — Test and integration contexts register no `@Scheduled` method: `@EnableScheduling` sits on one configuration class gated by `scheduling.enabled`, on unless set, which both test profiles turn off, and a test advances scheduled work only by calling the job's method or running a probe round at the point it needs the work done. A read-source probe tick, running every second in every routed context, closed a breaker a test had forced open by hand between two attempts of one request, and the per-job overrides the test profiles carried (a disabled cron, a day-long delay) never covered the 1 s Redis role and read-source probes, so each scheduled method added later reopened the same hazard. Every production schedule stays pinned by a test that resolves the value the build ships and computes its next fire times from a fixed clock. ShedLock grants every lock in test contexts, so no test relies on a scheduler lock to keep contexts apart. The random order seed is drawn per run, printed even under `-q`, and replayed with `-PtestSeed`.
  REJECTED: a property per job to switch it off in tests — every new scheduled method needs its own override, and the probes, which had none, were the ones that disturbed tests.
  REJECTED: pinning the probe interval per test class — it fixes the class that noticed and leaves the next class that forces a breaker open to meet the same tick.
  REJECTED: making the probe leave a breaker forced open alone — production never forces one, and a test that opens a breaker plainly would stay racy.
  REJECTED: dispatching the outbox synchronously in the integration profile — the flakes it was meant to remove came from a test sweeping the whole events table, and a same-thread executor would run the dispatch while the committed transaction's resources are still bound.
  INVARIANT: with `scheduling.enabled` absent the scheduled-annotation processor registers every `@Scheduled` method, and under the test and it profiles it is absent — `SchedulingConfigTest`, `SchedulerShutdownPolicyIT`.
  INVARIANT: every production `@Scheduled` method appears in the schedule table with its trigger as `application.properties` overlaid by `application-prod.properties` resolves it; environment variables are outside the check — `ScheduledJobsTest`.
  NON-GOAL: changing probe or breaker behaviour in production — the switch removes only the timer, and a round a test runs is the production round.

## Takeaway
- takeaway: a timer running in every test context is a background actor no test owns; switch timers off as a class and let each test run the round it needs, rather than muting the jobs that have already caused trouble.

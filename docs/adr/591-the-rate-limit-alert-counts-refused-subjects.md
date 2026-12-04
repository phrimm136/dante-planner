# 591 the-rate-limit-alert-counts-refused-subjects
epic: none · pr: none

## Decisions
- @alerts @ratelimit (taste) — The rate-limit alert fires when three or more distinct subjects of a cluster have been refused within five minutes, held for five minutes, read from a gauge each pod exports; the alert on the count of 429 responses is gone. A count of refusals cannot tell one client that retries from many clients that are refused: one account whose tabs reconnected together produced hundreds of refusals while nobody else was affected, and the alert fired as it would for an outage of the limiter's tuning. A subject is who the limiter charged, the user or the client identifier, so one account refused on several endpoints that charge the user is one; an account that is also refused on an endpoint that charges the client, as the comment stream does, is two. Three is a judgement: one account, as one subject or two, is the case the old alert kept firing on, and the service sees about two hundred accounts a day.
  REJECTED: a rule over the log lines of refusals, counting distinct accounts — every other alert reads metrics, and this one would depend on the log pipeline being up to say that the application is refusing people.
  REJECTED: a label per subject on the refusal counter — the label's values are unbounded.
  INVARIANT: a subject refused many times inside the window counts once, and leaves the count one window after its last refusal — the refused subjects' tests on an injected ticker.
  INVARIANT: the set of remembered subjects is bounded — the cache's maximum size; the test at the bound.
  INVARIANT: the rule's metric is stored and shipped by every region — the remote-write keep-list check.
  NON-GOAL: one count across pods — the rule sums the pods of a cluster, so a subject refused on two pods inside the window counts twice; the last day read showed one pod per region outside a rollout.
  NON-GOAL: counting a refusal that is not the limiter's — a stream refused at an account's or a planner's bound answers 429 for capacity, and a request refused because the limiter's store is down answers 503; neither is a refused subject.
- @sse @observability — Each pod exports the number of open streams in its registry per stream kind, and both gauges exist from startup. The count of open streams could only be inferred from the lines that log a stream's opening and end.
  INVARIANT: both gauges are registered when the context starts, so a rule that reads one has a series before the first refusal or the first stream — the startup gauges test.
- @alerts @provisioning — A rule that leaves the rule files is deleted from Grafana by the provisioning run: after the imports succeed, a step deletes every rule in the managed folder that no rule file and no staleness title declares, and the audit that follows reads the same definition of undeclared. The imports only created and updated, so a retired rule kept paging and the audit failed every run after it until someone deleted the rule by hand.
  REJECTED: a label the import stamps on its rules, with deletion limited to labelled rules — a rule made by hand in the folder would survive, but the audit already refuses such a rule, so the folder would have two definitions of what belongs in it, and the rules already live would need a run that only labels them.
  REJECTED: deleting a retired rule by hand — it is forgotten once per retirement, and until then the retired rule pages.
  INVARIANT: the retirement and the audit name the same rules — one function computes them; the test that runs both on one listing.
  INVARIANT: a rule file that declares nothing deletes nothing — the declared set refuses unless every rule file declares a rule, and names the file; the tests of the refusal, one with the app rules empty beside intact cluster rules.
  INVARIANT: nothing is deleted unless every import succeeded, and only on a run from main — the workflow's step order, with no step that continues on error and no condition but the retirement's own; the provision workflow's tests.
  INVARIANT: the staleness rules the retirement spares are the ones the staleness script creates — the script takes its regions and titles from the list the audit and the retirement read; the test that the script spells neither.
  NON-GOAL: keeping a rule made by hand in the managed folder — it is deleted on the next run and logged by title; the delivery drill's rule is one, and the drill says so where its operator reads it.
  NON-GOAL: a manual run from another branch — its imports overwrite main's rules as they did before, and its audit fails on rules only main declares; the retirement does not run there.

## Takeaway
- takeaway: alert on how many are affected, not on how often one of them is; a counter of events needs a second, bounded measure of who before it can page.

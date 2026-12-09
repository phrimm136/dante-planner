# 605 prometheus-ships-raw-slo-buckets-as-an-agent
epic: none · pr: none

## Decisions
- @metrics @histogram — The backend publishes `http.server.requests` with ten explicit SLO buckets (5 ms, 10 ms, 25 ms, 50 ms, 100 ms, 250 ms, 500 ms, 1 s, 2.5 s, 5 s), Prometheus ships the raw per-pod buckets, and the fleet dashboard computes quantiles at query time from `increase` over the panel's range. The free plan of Grafana Cloud caps active series, and Spring's percentiles histogram emits about 69 `le` values per series: one day's count across both regions was 5666 series shipped and 11913 stored locally, about 6200 of them raw buckets. No alert or panel compares a latency to a fixed number, so the bucket edges only have to resolve the dashboard's quantiles. Re-check [manual]: `.claude/skills/ops/bin/ops metrics 'count({__name__=~".+"})'` stays under the plan's active-series cap.
  REJECTED: recording rules in a server-mode Prometheus that fold the per-pod buckets into per-uri series before shipping — it keeps a seven-day TSDB only to evaluate two rules, about 190 to 250 MiB on the tightest node.
  REJECTED: Grafana-side recording rules over the raw percentiles-histogram buckets — every raw bucket would have to be shipped first, about 11.9k series, over the cap.
  INVARIANT: the SLO list in `application.properties` is the only histogram configuration of `http.server.requests`, and a scrape carries exactly its ten bounds plus `+Inf` — `HttpServerRequestsHistogramTest`.
  NON-GOAL: latency alerts — none reads a latency today, and an alert on a fixed threshold would pick its bucket edge then.
- @metrics @agent — Prometheus runs in agent mode: it scrapes, keeps a write-ahead log and remote-writes to Grafana Cloud, with no TSDB, no rules and no query API; every alert rule and dashboard panel reads Grafana Cloud only. With the recording rules gone nothing read the local TSDB, and a reader of the local query API would see data the alerts and panels do not. The self-scraped cardinality gauge is `prometheus_agent_active_series`.
  REJECTED: keeping server mode with a short retention — it still holds a TSDB and a query API that no alert or panel reads.

## Takeaway
- takeaway: when a hosted backend bills by active series, shape the histogram at the source rather than folding it downstream; a local aggregation tier costs memory and a second place to look.

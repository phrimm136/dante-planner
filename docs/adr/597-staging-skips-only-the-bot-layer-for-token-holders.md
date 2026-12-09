# 597 staging-skips-only-the-bot-layer-for-token-holders
epic: none · pr: none

## Decisions

## Superseded
- @cloudflare @bots → 606 — The zone runs Super Bot Fight Mode in place of classic Bot Fight Mode: definitely automated traffic gets a managed challenge, verified bots are allowed, JavaScript detections stay on. Classic Bot Fight Mode cannot be skipped by any rule, and it challenged the CI runners' requests to the staging hosts, so staging could not be tested from CI at all. Re-check [manual]: Cloudflare's WAF skip options still say Bot Fight Mode cannot be skipped, only Super Bot Fight Mode.
  REJECTED: turning bot protection off and rebuilding it from WAF rules (hosting-network ASNs, rate limits) — the plan has no bot score, an ASN list needs upkeep, and bots on residential addresses pass.
  REJECTED: keeping classic Bot Fight Mode and testing staging from outside CI — the edge gate exists to run on every deploy.
- @cloudflare @staging → 606 — One custom firewall rule skips only the Super Bot Fight Mode phase, only for the staging hostnames, and only for requests that carry an Access service-token header. Access still validates the token behind the skip, so a forged header buys a refusal at Access. Managed WAF rules are not skipped: staging exists to catch a request the managed rules would reject. Re-check [manual]: a request to a staging host with a forged `cf-access-client-id` and no valid secret gets the Access refusal.
  REJECTED: skipping the bot layer for every request to the staging hosts — any client could then probe the Access login without the bot challenge.
  REJECTED: skipping the managed rules too — it hides exactly the rejection staging is meant to surface.
  INVARIANT: exactly one Terraform state owns the zone's bot settings and custom firewall entrypoint — both are created only when `own_zone_security` is set, which only the prod settings do; unenforced beyond the variable's default of false.
  NON-GOAL: the staging runner's refusal at Access itself — a separate defect of the token's policy.

## Takeaway
- takeaway: an exemption should be as narrow as the client that needs it, and should leave the real check behind it; an exemption that the check cannot follow is a hole, not an exemption.

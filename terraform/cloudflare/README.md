# terraform/cloudflare

The two-region front door: a named tunnel per region and the load balancer that steers to them.

Applied once and globally — the front door must survive either region's rebuild, so it lives
outside `../oregon` and `../seoul`.

## Before the first apply

Two subscriptions on the zone, and each carries a stop condition:

| Item | Expected | Stop if |
|---|---|---|
| Load Balancing | ~$5/mo | — |
| Traffic Steering add-on | ~$10/mo | it requires a Pro zone — the cost case inverts, so stop and re-decide |
| Minimum monitor interval | ≤60s | the floor is higher — the failover window needs re-ratifying, then set `monitor_interval_seconds` |

Record the real numbers before relying on them; `monitor_interval_seconds` defaults to the
assumed floor, not a measured one.

## Applying

Each environment keeps one state, in its own bucket's default workspace, and has its own
var-file. The backend file chosen at init is the only thing that picks the environment. From the
repo root, through the guard:

```bash
cp terraform/cloudflare/environment.tfvars.example terraform/cloudflare/prod.tfvars   # fill in token, account, zone
AWS_PROFILE=<prod> scripts/ops/terraform-run.sh -chdir=terraform/cloudflare init -reconfigure -backend-config=../backend.prod.hcl
.claude/skills/ops/bin/ops tf plan cloudflare -- -var-file=prod.tfvars
.claude/skills/ops/bin/ops tf apply <plan file printed above>    # the user, as the printed ! line
```

Staging:

```bash
AWS_PROFILE=<staging> scripts/ops/terraform-run.sh -chdir=terraform/cloudflare init -reconfigure -backend-config=../backend.staging.hcl
.claude/skills/ops/bin/ops --env staging tf plan cloudflare -- -var-file=staging.tfvars
```

One `.terraform/` holds one backend at a time, so re-run the init on every switch between the two.

Point `api_hostname` at a throwaway hostname for the first apply, and confirm each tunnel
reports **≥4 edge connections** before any client depends on it — one connection is a single
edge location away from an outage. Moving `api_hostname` to the real hostname puts the front
door in service; moving it off again detaches it, and no other front door stands behind it.

## What this stack does not own

- **cloudflared itself.** The Deployments live under `deploy/`. This stack outputs the tunnel
  tokens; put each in its region's Secrets Manager entry and let the `ExternalSecret` deliver
  it. A hand-authored Kubernetes Secret is not how secrets reach this cluster.
- **The origin.** Each region's tunnel forwards to the Traefik its chart values select
  (`regions.tf` reads `edge.origin` from `deploy/chart/values-<region>.yaml`): the legacy
  hostNetwork Traefik on the `role=ingress` node (`https://localhost:443`) until that region's
  edge cutover (ADR 598), the `traefik-edge` Service on the data node after it. Only the
  docker-compose edge test overrides it, with `compose_origin`. Both terminate
  TLS with the `origin-tls` secret. cloudflared presents no client certificate, so Traefik must
  not require one: that would bring down the tunnel.
- **The CA bundle.** `origin_ca_pool_path` is a path *inside* the cloudflared container. The
  Deployment mounts the file; this stack only says where to look.

## Operational notes

Never health-check through the proxied public hostname — bot protection answers 521/403 and
you will chase an outage that is not happening. The load balancer's own monitors are internal
probes and are exempt; deploy-time verification stays on SSM and kubectl.

`write_forwarding` stages the load-balancer rule that sends every request other than GET, HEAD
and OPTIONS to the first `default_pool_order` region's pool, falling back to the next pool in
that order when it is unhealthy; a fallback write then reaches the primary over the peering
link. Stages: `off` (no rule), `probe` (only requests carrying `x-write-probe: 1`), then `all`.
Advance one stage per apply; `off` is the rollback. It has no effect where
`enable_load_balancer` is false.

The window sequence, drills, and teardown ledger live in
`../../docs/runbooks/schema-decomposition-migration.md`.

## Constraints

Cloudflare load balancing is at the account's limit of two origins, both used by the production
pools, so no second environment can hold a load balancer. Nothing in this stack expresses the
limit: each environment plans cleanly on its own, and the limit appears only as a 400 during apply.

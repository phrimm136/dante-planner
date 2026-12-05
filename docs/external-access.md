# External Access

How to reach production systems from a workstation. Every repeated read and every terraform
plan runs through one CLI, `.claude/skills/ops/bin/ops` (ADR 512); the access scripts it runs
live in `scripts/ops/access/`, and one-time credential provisioning lives in
`scripts/ops/provision/`. Every read command is read-only by construction: SQL authenticates
as a read-only MySQL user (`SELECT` on the schema and `REPLICATION CLIENT`), log and metrics
queries use a read-scoped observability token. The two commands that write are `tf apply` and
`replica restart`, which the user runs.

Transport is SSM Session Manager (port forwarding through an instance), not SSH:
no inbound ports on any node, IAM controls who can connect, and every session is
recorded in CloudTrail.

## Commands

`ops <command> [args] [--env prod|staging|mgmt]`: `--env` picks the AWS profile (`prod`, `staging`
or `mgmt` in `~/.aws/config`, default `prod`; a management-account stack defaults to `mgmt`) and
checks its SSO session first. Each run writes
`.claude/reports/logs/ops-<command>-<ts>.log` and exits with the script's code. CI does not use
the CLI; it calls the scripts by path with its own credentials. The Bash hook
`.claude/hooks/ops-redirect.sh` refuses a direct call to a wrapped script and names the `ops`
command. `ops list` prints every command, `ops --help` the details.

| Command | Runs | Target | Notes |
|---------|------|--------|-------|
| `tunnel start\|stop\|status [--site oregon\|seoul]` | `access/rds-tunnel.sh` | RDS network path | Local port 3306 (override `RDS_TUNNEL_PORT`); oregon = primary, seoul = replica. `status` exits 1 when down and 3 when the tunnel reaches the other site; `start` refuses a port held by the other site's tunnel |
| `sql "SQL" [--site …]` / `sql -f file.sql [--site …]` | `access/rds-query.sh` | Prod MySQL | Auto-starts the tunnel; refuses one open to the other site and names `ops tunnel stop`; throwaway `mysql:8.4.11` client container pinned by digest |
| `replica restart` | `access/rds-replica-restart.sh` | Seoul read replica | The user runs it with `!`, as the env's `-apply` profile; master user, see [Restart the replica's replication](#restart-the-replicas-replication) |
| `logs '<logql>' [--since D] [--limit N]` / `logs --day YYYY-MM-DD '<logql>'` | `access/logs-query.sh` | Grafana Cloud Loki | Labels: `namespace`, `pod`, `app` (backend), `cluster` (oregon\|seoul) |
| `metrics '<promql>' [--since D] [--step S] [--names]` | `access/metrics-query.sh` | Grafana Cloud Mimir | `--names` adds the metric name to each line. The dashboard's Prometheus panels; CloudWatch panels query via `aws cloudwatch` directly |
| `verify db` | `access/db-observability-check.sh` | DB observability path | Metric families per cluster, `mysql_up`, the DB alert rules |
| `verify fleet [--site oregon\|seoul]` | `fleet-verify.sh` | One site's fleet (default oregon) | Nodes, pods, Argo CD apps, RDS reachability, etcd snapshot count, S3 count and newest age, the snapshot metric series; the kubeconfig fetch (`--kubeconfig`) stays a direct script call |
| `verify rules [--since D]` | `access/metrics-query.sh` | Grafana Cloud Mimir | One line per Prometheus alert rule (`ok`, `ok (absent until event)`, `NO SERIES <metric> (<sites>)`, `unreadable`) from one query over the window (default 24h); exit 0 all ok, 1 a metric has no series, 2 unreadable |
| `nodes [--site oregon\|seoul]` | `access/fleet-nodes.sh` | One site's instances and nodes (default oregon) | Joined, joining, NOT JOINED or gone per instance and node; exit 0, 4 (joining) or 1; prints the `!` terminate command of a NOT JOINED surge instance and never runs it |
| `bootlog <instance-id> [--site …] [--lines N]` | `access/boot-log.sh` | EC2 console output | The last N lines (default 60), redacted by `ops`; the script alone prints the raw output |
| `app [--site oregon\|seoul]` | `access/argocd-app.sh` | One site's root Application (default oregon) | Source path, values file, sync, health, automated sync, conditions and every resource that is not Synced |
| `tf plan <stack> [-- args]` | `terraform-run.sh … plan` | Terraform | Plan file and full text go to the log; prints the summary and, when every replace, destroy, forget and update of an `aws_instance`, `aws_autoscaling_group` or `aws_db_instance` is named with `--expect`, the `! … ops tf apply <plan file>` command the user runs. A stack with an `envs/` directory (`rds`) gets `envs/<env>.tfvars` and the profile's account id from ops and refuses `-var-file`, and `-var` for a variable that file sets or for `aws_account_id` |
| `tf apply <plan file>` | `terraform-run.sh … apply` | Terraform | The user runs it with `!`; applies only a plan file `tf plan` cleared and that has not changed since, with the stack from its verdict file, as that env's `-apply` profile (`prod-apply`, `staging-apply`, `mgmt-apply`; TerraformApply permission set, one-hour session) |
| `whoami` | `aws sts get-caller-identity` | AWS identity | The account the selected profile resolves to |
| `doctor` | — | Workstation | SSO session per profile, the three `-apply` profiles, `session-manager-plugin`, Docker and the mysql image, `jq`, open tunnels |

```bash
.claude/skills/ops/bin/ops sql "SELECT COUNT(*) FROM planner_catalog"
.claude/skills/ops/bin/ops sql -f query.sql --site seoul
.claude/skills/ops/bin/ops logs '{app="backend"} |= "ERROR"' --since 24h
.claude/skills/ops/bin/ops logs --day 2026-07-23 '{app="backend", cluster="seoul"}'
.claude/skills/ops/bin/ops --env staging tf plan secrets
```

## Restart the replica's replication

`! .claude/skills/ops/bin/ops replica restart` (add `--env staging` for staging; it runs as the env's `-apply` profile). It reads
`SHOW REPLICA STATUS` on the Seoul replica as the master user (`admin`, password from
`danteplanner/rds/master-password`) and:

- refuses, changing nothing, when the server is a primary (`read_only = 0` or an empty
  status), when replication is in error (a thread down with `Last_IO_Errno` or `Last_SQL_Errno`
  non-zero: a stop would keep it down; the error is printed), or when the status cannot be read.
  Both threads `Yes` with a recorded errno count as Running, and the past error is printed with it.
  An access-denied answer adds that the tunnel may reach another account's database with the same
  instance name, since the tunnel check compares the instance name and region only;
- from Running, calls `mysql.rds_stop_replication`, then `mysql.rds_start_replication`; from
  Stopped without an error, only the start;
- reads the status after each start attempt and retries a refused start (`ERROR 1644`), up to
  5 attempts 30s apart. A start answered "Replication may already be running" counts only when the
  next status is Running.

It opens the seoul tunnel when it is down and closes it after, reuses an open seoul tunnel and
leaves it open, and refuses while the tunnel is open to oregon (`ops tunnel stop` first). After
the SSO session, Docker and open-tunnel checks (which change nothing; see the note under the
table), every ending is one outcome: before any stop or start, a refusal, a failed script
(its own exit code is named in the cause, not passed through), an error of any kind or an
interrupt prints a line that ends "nothing was changed"; after one, any ending other than a
decided outcome (an error of any kind, Ctrl-C, SIGTERM, SIGHUP) prints `Unfinished` with its
cause in one line, the status read and `! ops replica restart`. The outcome lines and the
`# ops: exit N` line go to the log first, then to the terminal; the log and the terminal are both
best effort, so a full disk or a closed terminal (a dropped SSH session, a closed pipe) never
ends the run or changes its exit code. The tunnel close comes after the outcome; a failed or
interrupted close says the tunnel may still be open (`ops tunnel stop`) and leaves the exit code
as the outcome's.

| Exit | Outcome printed and logged | Replication | Tunnel this run opened |
|------|----------------------------|-------------|------------------------|
| 0 | `Restarted` | runs (the last read is Running) | closed, unless the close line says it may still be open |
| 1 | `Refused, nothing was changed` (a primary, an errored or unreadable status, a refused stop of running replication, a secret that could not be read, a seoul tunnel that did not open), or `Unfinished before any stop or start was issued (<error>); nothing was changed` (any error before a change, including a log that could not be created) | unchanged | closed, or never opened |
| 2 | an `ops:` error before the run starts: an SSO session, Docker, or a tunnel open to oregon | unchanged | never opened |
| 3 | `NotRestarted`: not running (run the restart again, it only starts), in error (no ops command, below) or unknown (status unreadable, it may be running; read it) | not Running at the last read | closed, unless the close line says it may still be open |
| 4 | `Unfinished after a stop or start was issued (<error>)` | may be stopped: read the status, then `! ops replica restart` | closed, unless the close line says it may still be open |
| 130 | `Unfinished` by Ctrl-C, SIGTERM or SIGHUP: before any stop or start, "nothing was changed"; after one, "replication may be stopped" | before a stop or start: unchanged; after one: may be stopped | closed, unless the close line says it may still be open |

The SSO session, Docker and open-tunnel checks run before the log opens and before any change; an
interrupt there exits 130 for Ctrl-C, or 143 for SIGTERM (the default handler, not yet replaced),
with nothing printed and nothing changed. An interrupt during the outcome's writes, the close or
its message is absorbed (each write is retried up to three times).

`FaultSweepTest` in `.claude/skills/ops/tests/test_ops.py` checks these rules by injecting faults
through the effects the command makes after the log opens: every script call (the secret check,
the tunnel start and stop, each status read, stop and start), every sleep, and every log and
terminal write. The faults are an OSError, an ops error, an unexpected error, Ctrl-C, SIGTERM, the
terminal or the log failing from that step on, and, at a script call, a script exiting 1. In first
order every fault kind goes at every step of four scenarios. In second order the first fault goes
at three steps per scenario (the first stop or start, the first sleep, the first outcome log
write) with every kind, and a second fault of every kind at every step from the outcome's first
write on. Each run is judged on the outcome text and the exit code this table gives for it.
`test_the_sweep_catches_each_mutation_of_the_restart` checks the sweep itself against nine plausible
regressions. Not swept: the session, Docker and process checks, the signal-handler installation
and the log close. What can still go silent is the sweep's list of accepted exceptions: the log
and the terminal both failing, which leaves no channel for the outcome while the exit code stays
the outcome's. A missing secret or an expired session stops it before
any tunnel or SQL. Read the status without the master user with
`ops sql "SHOW REPLICA STATUS\G" --site seoul`, once `scripts/ops/rds-bootstrap-readonly-user.sh`
has applied the `REPLICATION CLIENT` grant in `rds-readonly-user.sql`.

An errored replica needs its error read first: `Last_IO_Errno`/`Last_IO_Error` and
`Last_SQL_Errno`/`Last_SQL_Error` in `SHOW REPLICA STATUS`. The RDS-documented options, not
verified here, are `CALL mysql.rds_skip_repl_error;`, run by hand as the master user on the
replica, for a single error that is safe to skip, and otherwise rebuilding the replica from the
primary. No ops command does either.

## One-time setup

1. Store the read-only credentials first: `scripts/ops/provision/rds-readonly-secrets.sh`.
   The password is generated in-process (base64 alphabet, so SQL-quote-safe)
   and goes straight to Secrets Manager — it is never displayed or typed.
2. Create the MySQL user: `scripts/ops/rds-bootstrap-readonly-user.sh`.
3. Mint a Grafana Cloud access-policy token with `logs:read` + `metrics:read`
   scopes, then store
   it with `scripts/ops/provision/grafana-secrets.sh`. That script writes the whole
   `danteplanner/grafana/cloud` bundle, so every run supplies all five current values, not only
   the read token.
4. `.claude/skills/ops/bin/ops tf plan secrets`, then the printed `! … ops tf apply <plan file>` — the
   secret names are enrolled in `secret_names`, so apply attaches the Seoul replica to each container.

Workstation prerequisites: AWS CLI with the `prod` and `staging` SSO profiles, and for
`tf apply` and `replica restart` the `prod-apply`, `staging-apply` and `mgmt-apply` profiles under
their own `[sso-session danteplanner-apply]` (ops prints the lines when one is missing),
`session-manager-plugin`, `docker`, `jq`; `ops doctor` reports each one.

The everyday `prod` and `staging` profiles hold the Operator set: read-only, plus the state lock, the
database tunnel, commands to the control plane and the read bundles. A write run by hand goes
through the env's `-apply` profile (`AWS_PROFILE=prod-apply …`): the secret writers under
`scripts/ops/provision`, `scripts/ops/rds-bootstrap-readonly-user.sh` (it reads the master
password), `seed-tf-inputs.sh --apply`, and an SSM command to any node but the control plane.

The first time, the TerraformApply role does not exist yet, so ops cannot apply the change that
creates it: set `apply_assignments` in the organization stack's settings, apply
`terraform/organization` once by hand through `scripts/ops/terraform-run.sh` with the `mgmt`
profile (typed with a leading `!`), then add the `-apply` profiles and log in to their session.

Terraform is run through `scripts/ops/terraform-run.sh`, never the raw binary. It refuses a
command whose credentials belong to a different account than the state bucket it would write,
and one whose directory holds an auto-loaded `terraform.tfvars`, then hands off unchanged.
Plans run as `ops tf plan <stack>` and applies as `ops tf apply <plan file>`, both of which call it;
apply is a command only the user runs, typed with `!`, and the hook refuses every form of it that it
can see in a Bash-tool command, which guards ordinary commands but is no sandbox.

## Credential handling

Secrets Manager is the only credential store (the `danteplanner/rds/readonly` bundle with
`username` and `password`, `danteplanner/rds/master-password` for `replica restart`, and
`observability_read_token` in the `danteplanner/grafana/cloud` bundle). Scripts fetch values per invocation and pass them through environment variables
only — never argv, never a file. The provision scripts prompt with hidden input for the same
reason.

## Adding an access script

New targets (control plane, individual pods) follow the same shape:

- The script goes in `scripts/ops/access/`, named `<target>-<verb>.sh`.
- A read the workstation repeats gets an `ops` command: a row in the CLI's `DISPATCH_TABLE`
  (`.claude/skills/ops/lib/opscli/commands.py`), its argument mapping, the hook's replacement for a direct call,
  and the pinned table in the CLI's tests. Write paths stay scripts run from runbooks, except a
  write the user runs as an `ops` command the hook refuses from the Bash tool (`tf apply`,
  `replica restart`).
- Reuse SSM as transport: `AWS-StartPortForwardingSessionToRemoteHost` for a
  network path, `aws ssm send-command` for one-shot remote execution.
- Any new credential gets a Secrets Manager container, a `*-secrets.sh`
  injector in `scripts/ops/provision/`, and enrollment in
  `terraform/secrets/variables.tf` `secret_names`.
- Default to the least privilege that serves the daily need; write paths need an
  explicit decision, not a broader grant.

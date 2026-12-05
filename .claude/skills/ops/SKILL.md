---
name: ops
description: Read production (Mimir metrics, Loki logs, read-only SQL, the RDS tunnel, the DB and fleet verification checks, node join state, instance boot logs, the Argo CD Application) and run terraform plans through one local CLI that names the AWS profile, checks the SSO session, writes a dated log and changes production only through `tf apply` and `replica restart`, which the user runs and the hook refuses in every form it can see in a Bash-tool command. Use for any production read or terraform plan, when the Bash hook refuses a direct call to scripts/ops/access/*, fleet-verify.sh or terraform-run.sh plan, or when an AWS session, Docker or a tunnel looks wrong.
---

# ops

Every repeated workstation read of production and every terraform plan runs as
`ops <command> [args] [--env prod|staging|mgmt]` (ADR 512). `--env` sets `AWS_PROFILE` for the
wrapped script (`prod`, `staging` or `mgmt`, the profiles in `~/.aws/config`; default `prod`), and the
CLI checks that profile's SSO session before it runs anything. `tf apply` and `replica restart` run
instead as that env's `<profile>-apply` profile (`prod-apply`, `staging-apply`, `mgmt-apply`: the
`TerraformApply` permission set behind its own `[sso-session danteplanner-apply]`) and check its
session; when the profile is not in `~/.aws/config` they refuse with nothing run and print the lines
to add (the sso-session with the start URL and region of `danteplanner`, and each missing profile with
`sso_role_name = TerraformApply`; the account id line names the profile to copy it from, since
every printed line hides account ids). The script's output goes to
stdout and to `.claude/reports/logs/ops-<command>-<YYYYMMDD-HHMMSS>.log`; the exit code is the
script's. Only `tf apply <plan file>` and `replica restart` write: the first applies a plan `tf plan` cleared, the second restarts the Seoul replica's replication, and the user runs both with `!`; the hook refuses their direct forms, every `rds-replica-restart.sh stop` or `start` (a direct `status` or `check` is sent to `ops sql "SHOW REPLICA STATUS\G" --site seoul`), and any command whose text names the CLI with `apply`, `destroy`, or both `replica` and `restart`, `terraform-run.sh` with `apply` or `destroy`, or `rds-replica-restart.sh` with `start` or `stop`, which guards ordinary commands but is no sandbox against a process sharing the user's cloud session. The
`ops-redirect.sh` hook refuses direct calls to the scripts it wraps and names the `ops` command.
CI does not call this CLI. Every line it prints or logs passes one redaction: each `sso_account_id` in
`~/.aws/config` (or `$AWS_CONFIG_FILE`) becomes `<account:PROFILE>` and any other account number inside
an ARN or an ECR host becomes `<account>`; join and IMDS tokens, `TOKEN=` values, passwords, private keys and SSH key blocks become `<redacted>`; `whoami` and `doctor` name the profile and the caller, never the number.
A key block that never closes is hidden for at most 128 lines after its BEGIN line and announced; `bootlog` drops its first line, which may start inside a secret, and says so.

The CLI runs the scripts of the checkout it lives in: from a worktree run
`<worktree>/.claude/skills/ops/bin/ops`. `tf plan <stack>`, and `verify fleet`, `nodes` and `app` for their `--site` (unless
`CP_INSTANCE_ID` is set) need the stack's data directory (`TF_DATA_DIR`, absolute or under the stack, else
`terraform/<stack>/.terraform`; the site's stack for those three) in that checkout; when it is missing
they stop before terraform runs and print the `init` command, with absolute paths and the
stack's backend file (`backend.<env>.hcl` from `--env`, `backend.management.hcl` for `mgmt`, or the fixed file a fixed-account stack
names in its header). Worktrees start uninitialized; plan from the main checkout or run that init.

| Command | Use |
|---------|-----|
| `doctor` | First, when anything fails: SSO session per profile with the login command; each `-apply` profile (a missing one is a problem and gets the lines to add, an expired one is reported and is not); `session-manager-plugin`, Docker and the pinned mysql client image, `jq`, open tunnels |
| `list` | Every command with its purpose |
| `whoami` | The account the selected profile resolves to |
| `metrics '<promql>' [--since D] [--step S] [--names]` | Mimir range query; `--names` adds the metric name to each line |
| `logs '<logql>' [--since D] [--limit N]` / `logs --day YYYY-MM-DD '<logql>'` | Loki range query |
| `sql "<SELECT …>" [--site oregon\|seoul]` / `sql -f FILE` | Read-only SQL; starts the tunnel when down; refuses while the tunnel on the local port is open to the other site and names `tunnel stop`. `SHOW REPLICA STATUS\G` needs `--site seoul` |
| `tunnel start\|stop\|status [--site …]` | The SSM port-forward to RDS; `start` refuses a tunnel open to the other site, `status` exits 3 for one |
| `replica restart` | The user runs it with `!`, as the env's `-apply` profile. Reads `SHOW REPLICA STATUS` on the Seoul replica as the master user; from Running stops and starts replication, from Stopped only starts it, refuses (nothing changed) a primary, an Errored or an unreadable status; reads the status after each start and retries a refused one up to 5 times; both threads `Yes` with a recorded errno is Running. Before any stop or start every ending says nothing was changed; after one, any other ending (any error, Ctrl-C, SIGTERM, SIGHUP) prints `Unfinished` with its cause, the status read and the restart. The outcome goes to the log first, then the terminal; neither a full disk, a closed terminal nor a failed tunnel close ends the run or changes its exit code. Opens and closes the seoul tunnel, or reuses an open one. Every exit code, with what it means for replication and the tunnel: the table in `docs/external-access.md`, "Restart the replica's replication" |
| `verify db` / `verify fleet [--site oregon\|seoul]` | The DB observability check / one site's fleet check, etcd snapshots included (site default oregon) |
| `verify rules [--since D]` | One line per Prometheus alert rule in `deploy/grafana/rules` (loaded through `deploy/grafana/rules.py`): `ok`, `NO SERIES <metric> (<sites>)` for each metric its expression reads that has no series in oregon or seoul within the window (default 24h; a selector with `cluster="<site>"` is checked in that site only), or `unreadable <reason>`; a metric the rule lists in `absent_until_event` prints `ok (absent until event)` when it has no series; loki and cloudwatch rules are counted, not checked. One `metrics-query.sh` read; exit 0 every rule has series, 1 one has no series, 2 one is unreadable. Run it after a change to the rules, the remote-write keep-list or an exporter |
| `nodes [--site oregon\|seoul]` | Each app, data, ingress and cp instance joined with its cluster node; exit 4 while one is joining, 1 when one is NOT JOINED or gone; prints the `!` terminate command for a stuck surge instance |
| `bootlog <instance-id> [--site …] [--lines N]` | The redacted tail of an instance's EC2 console output |
| `app [--site oregon\|seoul]` | The site's root Argo CD Application: source, sync, health, conditions, what is not Synced |
| `tf plan <stack> [--expect <address>]… [-- terraform args]` | Plan file and full text to the log; prints one line per changed resource (destroy, replace, update, create, import, move, forget), the counts, and, when every replace, destroy, forget and update of an `aws_instance`, `aws_autoscaling_group` or `aws_db_instance` is named with `--expect <address>`, the `! … ops tf apply <plan file>` command for the user to run. A stack is any `terraform/` directory with `*.tf` files except `modules`. A stack whose backend is the management account (`registry`, `organization`) defaults to `mgmt`; `log-archive`, whose account has no ops profile, is planned directly with `scripts/ops/terraform-run.sh`. A stack with an `envs/` directory (`rds`) is planned with `-var-file=envs/<env>.tfvars` and, when it declares `aws_account_id`, the selected profile's `sso_account_id`; after `--` it refuses `-var-file`, and `-var` for a variable the settings file assigns or for `aws_account_id` (a per-run `-var` such as `apply_immediately` passes), and a missing settings file or account id is an ops error. A stack applied once per account (`account.tfvars.example` and no fixed backend file: `state-backend`, `iam-bootstrap`) takes no default and is refused without `--env` |

The CLI is the entry `bin/ops` and the modules in `lib/opscli` (paths, redaction, session, series,
replica, commands, terraform, hook; each imports only those before it). Its own tests: `python3 -m unittest discover -s .claude/skills/ops/tests`.

Flags, log location and messages: `ops help`.

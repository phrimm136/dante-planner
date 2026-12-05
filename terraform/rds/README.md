# terraform/rds — Phase 1 RDS provisioning

Provisions the **empty** RDS MySQL 8.0 instance + networking + parameter group for the migration.
It does **not** load data and does **not** run the cutover — those are operator runbook steps
(`docs/runbooks/rds-migration.md`). Terraform owns infra; never data.

## Prereqs
- A dedicated least-privilege **provisioning identity** assumed via STS (kept in private ops notes,
  not this repo). Confirm with `aws sts get-caller-identity` before applying.
- The settings of each environment are tracked in `envs/<env>.tfvars` (`prod`, `staging`); change
  them there, in a reviewed commit. `ops tf plan rds` passes that file and the selected profile's
  `sso_account_id` as `aws_account_id`. It refuses `-var-file`, and `-var` for a variable the file
  sets or for `aws_account_id`; a per-run value such as `-- -var apply_immediately=true` passes.
- The Secrets Manager entry `danteplanner/rds/master-password` must exist: the stack adopts it by
  import, looking up its ARN by name at plan time.

## Usage
```bash
export AWS_PROFILE=<your-provisioning-profile>
scripts/ops/terraform-run.sh -chdir=terraform/rds init -backend-config=../backend.<account>.hcl
scripts/ops/terraform-run.sh -chdir=terraform/rds validate
.claude/skills/ops/bin/ops tf plan rds   # READ IT — provisioning a prod DB; verify no replace/destroy
.claude/skills/ops/bin/ops tf apply <plan file printed above>     # the user, as the printed ! line
scripts/ops/terraform-run.sh -chdir=terraform/rds output rds_endpoint   # → put the host into SSM MYSQL_HOST (Commit 2)
```

## Guards
`prevent_destroy` + `deletion_protection` + `skip_final_snapshot=false` protect the data-bearing
instance: a replace-forcing change or a `terraform destroy` will **error**, not delete. Removing the
instance intentionally requires lifting these guards deliberately.

## Master password
The stack owns the Secrets Manager entry `danteplanner/rds/master-password`
(`master_password_secret_name`, replicated to `replica_region`). An ephemeral `random_password`
feeds two write-only arguments, the entry's `secret_string_wo` and the instance's `password_wo`,
both versioned by `master_password_version`. Raising that number in `envs/<env>.tfvars` is the
only rotation: the apply writes one new value to the entry and to the instance. Neither state nor
the plan holds the value, and planning needs no `secretsmanager:GetSecretValue`.
`manage_master_user_password` is off, so `master_user_secret_arn` is always null. Read the entry,
a plain string, for admin ops.

The instance is written first and the entry after it. A plan that changes the password version
of only one of the two is the trace of a partial run (the instance took the new value, the entry
write failed): do not apply it; raise `master_password_version` again, so both get a fresh value
together.

## Not managed here
- The **app DB user** `danteplanner` + grants are created by SQL on RDS (runbook 0.6b), not Terraform —
  `mysqldump <db>` does not carry users/grants.
- The state backend: the account's state bucket, key `rds/terraform.tfstate`, chosen by the gitignored
  `terraform/backend.<account>.hcl`. Never commit `*.tfstate` — it can contain sensitive values.

# 596 cloud-writes-use-a-separate-short-credential
epic: none · pr: none

## Decisions
- @ops @iam — The two `ops` commands that change production, `tf apply` and `replica restart`, run under a separate Identity Center permission set, `TerraformApply`, with a one-hour session, through `<env>-apply` profiles bound to their own SSO session; every other command keeps the everyday profile. The everyday profiles were AdministratorAccess, so the hook that refuses an apply was the only line between an agent's session and a production write. Re-check [manual]: `~/.aws/config` names `sso_role_name = TerraformApply` only under the `-apply` profiles, and `ops doctor` reports them.
  REJECTED: one profile for everything with a confirmation prompt — the credential an agent can use is unchanged, so the prompt guards nothing the hook did not.
  REJECTED: leaving `replica restart` on the everyday profile — it writes production and reads the master password, so the everyday profile would keep both rights.
  NON-GOAL: applying through `ops` the change that creates the apply set — the `-apply` profiles need that role, so the first organization apply runs once by hand through the terraform runner with the management profile.
  NON-GOAL: a barrier while an apply session is live — an agent running as the same operating-system user can use that session for its hour; the one-hour limit bounds the window, it does not close it.
- @ops @iam — The everyday profiles move to an `Operator` permission set: `ReadOnlyAccess` plus the lock-object writes a plan takes, the port-forward session the database tunnel opens, `SendCommand` on the control plane, and reads of the bundles the read commands use. `SendCommand` on the control plane is root on that host, so "everyday" is not read-only. The move waits for a green drift run, which proves read-only rights can plan every stack. Re-check [manual]: the Identity Center assignments of the prod and staging accounts name `Operator` for the everyday group.
  REJECTED: keeping AdministratorAccess for everyday work — the apply set would then add a step without removing a right.
  REJECTED: narrowing the management account first — losing access there leaves only its root user to recover, so it moves last, after the apply profiles are proven.

## Takeaway
- takeaway: separating the credential that writes from the one that reads is what makes a write guard real; narrowing comes after the read-only path is proven, not before.

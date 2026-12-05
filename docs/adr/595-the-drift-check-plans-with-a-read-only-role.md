# 595 the-drift-check-plans-with-a-read-only-role
epic: none · pr: none

## Decisions
- @terraform @drift — The scheduled drift check runs in a GitHub environment named `drift` with no reviewers whose deployment branches are limited to the default branch, and assumes a plan-only IAM role whose trust accepts exactly that environment's OIDC subject. The role is `ReadOnlyAccess` with explicit denies on secret values, object writes, the etcd snapshot objects and instance access (sessions, commands, console output). The check plans the stacks whose inputs are tracked (oregon, seoul, rds, secrets) with no state lock. It had assumed the provisioner role, whose trust names the gated deployment environments, so a run from the default branch was refused and the check never ran. Re-check [manual]: the GitHub environment `drift` exists with no required reviewers and a deployment branch policy that admits only the default branch.
  REJECTED: reusing the provisioner role with a wider trust — every scheduled run would then hold write rights to production for a read-only job.
  REJECTED: a hand-written allow list instead of `ReadOnlyAccess` — it goes stale with every new data source, and the denies already cut what read-only must not reach.
  REJECTED: an ungated environment without a branch policy — any pushed branch could then dispatch the workflow and assume the role.
  INVARIANT: the role can change nothing — `ReadOnlyAccess` plus explicit denies on object writes; unenforced by a test.
  NON-GOAL: secret material is not fully out of reach — planning oregon and seoul refreshes the kubeconfig and the join token, which the provider reads with decryption, so the plan role can read both until those values leave Terraform.
  NON-GOAL: stacks whose inputs are still gitignored (iam-bootstrap, state-backend) and the Cloudflare stack, which returns with its own read-only token.
- @terraform @version — The Terraform version lives in one file at the repository root, read by every workflow that installs Terraform and raised by Renovate's Terraform-version manager. Two literals in two workflows had drifted from the stacks' required versions, and a version nobody moves stays pinned forever.
  REJECTED: a literal per workflow — each copy is a place to forget, and Renovate would need one rule per copy.

## Takeaway
- takeaway: a scheduled check is only as alive as the identity it runs as; give it its own narrow one, bound to where it runs, or it silently stops.

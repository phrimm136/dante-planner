# 600 the-node-ami-is-pinned-and-moved-by-pull-request
epic: none · pr: none

## Decisions
- @terraform @fleet @drift — Each fleet region's node AMI is a pinned id in one tracked file, passed to the fleet module as an input, and a scheduled workflow opens or updates one pull request moving every region's pin when the public Amazon Linux 2023 arm64 parameter names a newer image. Reading the parameter on every plan turned each AWS image release into drift on the app launch template, so the drift check could not stay quiet. Re-check [absent]: `rg -n 'aws_ssm_parameter" "node_ami' terraform`
  REJECTED: ignore_changes on the launch template image — the app tier would never take a new image, and the drift check would stop seeing a hand-changed image.
  REJECTED: Renovate's machine-image datasource — the hosted app reaches AWS only through a static access key, which the repository does not hold.
  INVARIANT: both regions move in one pull request — the bump script writes every changed region into one commit on one branch; tested by the bump script's tests.
  NON-GOAL: moving the pets — they keep ignore_changes on the image and take a new pin only when their generation number is raised.
- @ci @github — The bump pull request is opened with the workflow's own token, so the repository allows Actions to create pull requests, and each bump's PR Gate run waits for a person to approve it. A run started by that token does not start other workflows on its own.
  REJECTED: a GitHub App token — a long-lived private key kept in the repository, to save one approval every week or two.
  INVARIANT: none — a bump merges only after PR Gate's required checks pass, which branch protection already demands.

## Takeaway
- takeaway: an input read fresh on every plan is drift by construction; pin it and give the pin a mover that goes through review.

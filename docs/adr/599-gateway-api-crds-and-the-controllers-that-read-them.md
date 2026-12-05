# 599 gateway-api-crds-and-the-controllers-that-read-them
epic: none · pr: none

## Decisions
- @gateway-api @crds — The Gateway API CRDs are owned by an Argo CD Application with a git source at a release tag (the standard channel), server-side apply, no pruning and no resources finalizer, at sync wave -1; the root Applications skip the dry run of kinds still missing and retry with backoff, so a fresh control plane converges once the CRDs are established. The CP boot script installed them before, but the CP ignores a changed boot script after its first boot, so raising the version there never reached a running cluster. The standard bundle also ships the `safe-upgrades` admission policy, so once applied the CRDs cannot be lowered below the release that policy allows.
  REJECTED: keeping the boot-script install — a version raise needs a command on every control plane, outside Git and outside review.
  REJECTED: an Argo CD health check for Application objects so waves wait for the CRDs — one more cluster-wide setting the boot script must carry, where a retry gives the same convergence.
  INVARIANT: the tag the Application installs equals the tag deploy-test installs — enforced by the deploy-test charts stage.
  NON-GOAL: deleting the CRDs with the Application — without the finalizer, removing the Application leaves every Gateway and route in place.

## Takeaway
- takeaway: a version a boot script installs is a version nobody can raise; hand it to the tool that keeps reconciling.

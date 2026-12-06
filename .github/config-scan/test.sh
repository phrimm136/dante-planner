#!/usr/bin/env bash
# The scenarios that need Helm and Checkov. The baseline comparison itself (NEW, FIXED, MOVED, --update,
# version-free Pod keys, state prefixes, unreadable scans and baselines) is unit-tested without them in
# scripts/ops/tests/test_config_scan_compare.py; the plain scan of the tree is the job's own first step.
set -euo pipefail

repo=$(cd "$(dirname "$0")/../.." && pwd)
scan=$repo/.github/scripts/config-scan.sh
. "$repo/.github/scripts/edge-states.sh"
renders=()
for state in "${EDGE_STATES[@]}"; do
  for region in oregon seoul; do renders+=("$state/$region"); done
done
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
trap 'exit 130' INT

fail() {
  echo "FAIL $1: $2"
  [ ! -s "${3:-/dev/null}" ] || cat "$3"
  exit 1
}

copy_tree() {
  mkdir -p "$1/.github/config-scan"
  git -C "$repo" ls-files -z terraform deploy | tar -C "$repo" --null -T - -cf - | tar -C "$1" -xf -
  cp "$repo/.github/config-scan/terraform.baseline.json" "$repo/.github/config-scan/kubernetes.baseline.json" "$1/.github/config-scan/"
}

track() {
  git -C "$1" init -q
  git -C "$1" add -A
}

run_scan() {
  local out=$1
  shift
  status=0
  "$scan" "$@" >"$out" 2>&1 || status=$?
}

has_line() {
  grep -qxF -- "$2" "$1"
}

add_probe_pod() {
  cat >"$1/deploy/chart/templates/$2.yaml" <<EOF
apiVersion: v1
kind: Pod
metadata:
  name: $2
  namespace: danteplanner
$3
spec:
  hostNetwork: true
  containers:
    - name: probe
      image: busybox
EOF
}

entries_of() {
  python3 -I - "$@" <<'PY'
import json
import sys

for baseline_path in sys.argv[1:]:
    with open(baseline_path, encoding="utf-8") as baseline_file:
        baseline = json.load(baseline_file)
    for file_entry in baseline["failed_checks"]:
        for finding in file_entry["findings"]:
            for check_id in finding["check_ids"]:
                print(f"{check_id} {file_entry['file']} {finding['resource']}")
PY
}

add_version_probe() {
  cat >"$1/deploy/chart/templates/version-probe.yaml" <<EOF
apiVersion: apps/v1
kind: Deployment
metadata:
  name: version-probe
  namespace: danteplanner
spec:
  selector:
    matchLabels:
      app: version-probe
  template:
    metadata:
      labels:
        app: version-probe
        helm.sh/chart: version-probe-$2
        app.kubernetes.io/version: "$2"
    spec:
      containers:
        - name: probe
          image: busybox
EOF
}

pod_key="Pod.danteplanner.kube-state-metrics.app.kubernetes.io/managed-by-Helm.app.kubernetes.io/component-metrics.app.kubernetes.io/part-of-kube-state-metrics.app.kubernetes.io/name-kube-state-metrics.app.kubernetes.io/instance-kube-state-metrics"

# One copy carries every change whose findings do not overlap, so Helm and Checkov run once for all of them.
name="one scan reports each change of a probed tree"
probed=$work/probed
copy_tree "$probed"
add_probe_pod "$probed" scan-probe ""
add_probe_pod "$probed" scan-probe-skipped "  annotations:
    checkov.io/skip1: CKV_K8S_19=scan probe needs the host network"
add_version_probe "$probed" 2.20.0-rc.alpha
printf 'resource "aws_s3_bucket" "scan_probe" {\n  bucket = "scan-probe"\n}\n' >"$probed/terraform/secrets/scan-probe.tf"
awk '{ print } /^    spec:$/ { print "      automountServiceAccountToken: false" }' \
  "$probed/deploy/chart/templates/redis-ratelimit.yaml" >"$work/redis-ratelimit.yaml"
mv "$work/redis-ratelimit.yaml" "$probed/deploy/chart/templates/redis-ratelimit.yaml"
awk '{ print } /^      valuesObject:$/ {
  print "        containerSecurityContext:"; print "          allowPrivilegeEscalation: true"
}' "$probed/deploy/chart/templates/kube-state-metrics.yaml" >"$work/kube-state-metrics.yaml"
mv "$work/kube-state-metrics.yaml" "$probed/deploy/chart/templates/kube-state-metrics.yaml"
grep -qx '          allowPrivilegeEscalation: true' "$probed/deploy/chart/templates/kube-state-metrics.yaml" \
  || fail "$name" "the kube-state-metrics values rewrite matched nothing"
# A move to another published version of the chart; both versions named here exist, so the probe survives a Renovate raise.
chart_version=$(sed -n 's/^    targetRevision: \(.*\)$/\1/p' "$probed/deploy/chart/templates/kube-state-metrics.yaml")
other_version=8.3.0
[ "$chart_version" != "$other_version" ] || other_version=8.3.1
sed -i "s/^    targetRevision: $chart_version\$/    targetRevision: $other_version/" "$probed/deploy/chart/templates/kube-state-metrics.yaml"
grep -qx "    targetRevision: $other_version" "$probed/deploy/chart/templates/kube-state-metrics.yaml" \
  || fail "$name" "the targetRevision rewrite from ${chart_version:-(none)} matched nothing"
sed -i 's|app.kubernetes.io/component-metrics.app.kubernetes.io/part-of|app.kubernetes.io/component-other.app.kubernetes.io/part-of|' \
  "$probed/.github/config-scan/kubernetes.baseline.json"
grep -q 'component-other' "$probed/.github/config-scan/kubernetes.baseline.json" || fail "$name" "the baseline relabel matched nothing"
for region in oregon seoul; do
  sed -i 's/^\(  tag: \).*/\1"0123456789abcdef0123456789abcdef01234567"/' "$probed/deploy/chart/values-$region.yaml"
  has_line "$probed/deploy/chart/values-$region.yaml" '  tag: "0123456789abcdef0123456789abcdef01234567"' \
    || fail "$name" "the tag rewrite matched nothing in values-$region.yaml"
done
track "$probed"
mkdir -p "$probed/terraform/scratch-stack"
printf 'resource "aws_s3_bucket" "scratch_probe" {\n  bucket = "scratch-probe"\n}\n' >"$probed/terraform/scratch-stack/main.tf"
printf 'resource "aws_s3_bucket" "untracked_probe" {\n  bucket = "untracked-probe"\n}\n' >"$probed/terraform/secrets/untracked-probe.tf"
run_scan "$work/probed.out" "$probed"
out=$work/probed.out
[ "$status" -eq 1 ] || fail "$name" "exit $status, expected 1" "$out"
for render in "${renders[@]}"; do
  has_line "$out" "NEW CKV_K8S_19 /$render.yaml Pod.danteplanner.scan-probe" \
    || fail "$name" "a new violation: no NEW CKV_K8S_19 line for Pod.danteplanner.scan-probe in /$render.yaml" "$out"
  has_line "$out" "FIXED CKV_K8S_38 /$render.yaml Deployment.danteplanner.redis-ratelimit" \
    || fail "$name" "a fixed finding: no FIXED CKV_K8S_38 line for redis-ratelimit in /$render.yaml" "$out"
done
grep -qE '^NEW [A-Z0-9_]+ /secrets/scan-probe\.tf aws_s3_bucket\.scan_probe$' "$out" \
  || fail "$name" "a new terraform violation: no NEW line naming aws_s3_bucket.scan_probe" "$out"
for state in "${EDGE_STATES[@]}"; do
  has_line "$out" "NEW CKV_K8S_20 /$state/chart-kube-state-metrics.yaml Deployment.danteplanner.kube-state-metrics" \
    || fail "$name" "a weakened chart value: no NEW CKV_K8S_20 line in /$state/chart-kube-state-metrics.yaml" "$out"
done
! grep '^NEW .* /[a-z-]*/\(oregon\|seoul\)\.yaml ' "$out" | grep -qv 'scan-probe\|version-probe' \
  || fail "$name" "a chart value or the image tag changed a finding of a region" "$out"
grep -q '^NEW .* Pod\.danteplanner\.scan-probe-skipped$' "$out" \
  && ! grep -q '^NEW CKV_K8S_19 .* Pod\.danteplanner\.scan-probe-skipped$' "$out" \
  || fail "$name" "an accepted finding: the annotated Pod was not scanned, or CKV_K8S_19 still reports it" "$out"
has_line "$out" "NEW CKV2_K8S_6 /legacy/oregon.yaml Pod.danteplanner.version-probe.app-version-probe" \
  || fail "$name" "a pre-release version label: Checkov's Pod id did not reduce to the version-free key" "$out"
! grep -q 'scratch_probe\|untracked_probe' "$out" || fail "$name" "untracked local terraform was scanned" "$out"
for state in legacy side-by-side; do
  has_line "$out" "NEW CKV2_K8S_6 /$state/chart-kube-state-metrics.yaml $pod_key" \
    && has_line "$out" "FIXED CKV2_K8S_6 /$state/chart-kube-state-metrics.yaml ${pod_key/component-metrics/component-other}" \
    || fail "$name" "chart $other_version against a relabeled baseline key: no NEW line for the version-free key plus FIXED for the relabeled one in /$state" "$out"
done
! grep -qE 'helm\.sh/chart-|app\.kubernetes\.io/version-' "$out" \
  || fail "$name" "a chart version label reached a finding's key" "$out"
grep -q -- '--update' "$out" || fail "$name" "the output does not name --update" "$out"
echo "PASS $name"

name="update drops exactly the fixed entries"
fixed=$work/fixed
copy_tree "$fixed"
awk '{ print } /^    spec:$/ { print "      automountServiceAccountToken: false" }' \
  "$fixed/deploy/chart/templates/redis-ratelimit.yaml" >"$work/redis-ratelimit.yaml"
mv "$work/redis-ratelimit.yaml" "$fixed/deploy/chart/templates/redis-ratelimit.yaml"
track "$fixed"
entries_of "$fixed/.github/config-scan/kubernetes.baseline.json" | sort >"$work/before.txt"
run_scan "$work/update.out" --update "$fixed"
[ "$status" -eq 0 ] || fail "$name" "--update exited $status" "$work/update.out"
entries_of "$fixed/.github/config-scan/kubernetes.baseline.json" | sort >"$work/after.txt"
for render in "${renders[@]}"; do
  echo "CKV_K8S_38 /$render.yaml Deployment.danteplanner.redis-ratelimit"
done | sort >"$work/expected-removed.txt"
comm -23 "$work/before.txt" "$work/after.txt" >"$work/removed.txt"
cmp -s "$work/removed.txt" "$work/expected-removed.txt" || fail "$name" "--update removed other entries than the fixed ones" "$work/removed.txt"
[ -z "$(comm -13 "$work/before.txt" "$work/after.txt")" ] || fail "$name" "--update added entries"
cmp -s "$repo/.github/config-scan/terraform.baseline.json" "$fixed/.github/config-scan/terraform.baseline.json" \
  || fail "$name" "--update changed the terraform baseline although terraform did not change"
echo "PASS $name"

name="a broken tool is not a pass"
status=0
CONFIG_SCAN_CHECKOV_IMAGE=bridgecrew/checkov:0.0.0-config-scan-missing "$scan" >"$work/broken.out" 2>&1 || status=$?
[ "$status" -eq 2 ] || fail "$name" "exit $status, expected 2" "$work/broken.out"
echo "PASS $name"

name="the lane runs when either input changes"
awk '/^  scan-config:$/ { inside = 1; next } inside && /^  [^ ]/ { inside = 0 } inside' \
  "$repo/.github/workflows/pr-gate.yml" >"$work/job.yml"
grep -qx '    needs: changes' "$work/job.yml" \
  && grep -qxF "    if: needs.changes.outputs.deploy == 'true' || needs.changes.outputs.terraform == 'true'" "$work/job.yml" \
  || fail "$name" "pr-gate.yml has no scan-config job needing changes with the deploy-or-terraform condition"
for lister in deploy-test-inputs.sh terraform-inputs.sh; do
  "$repo/.github/scripts/$lister" --list-inputs >"$work/inputs.txt"
  for input in .github/scripts/config-scan.sh .github/scripts/config-scan-compare.py .github/scripts/render-charts.sh \
    .github/scripts/images.sh .github/scripts/edge-states.sh .github/config-scan; do
    has_line "$work/inputs.txt" "$input" || fail "$name" "$lister --list-inputs does not list $input"
  done
done
echo "PASS $name"

name="a terraform file that does not parse is not a pass"
unparsable=$work/unparsable
copy_tree "$unparsable"
printf 'resource "aws_s3_bucket" "broken_probe" {\n  bucket =\n' >"$unparsable/terraform/secrets/broken-probe.tf"
track "$unparsable"
run_scan "$work/unparsable.out" "$unparsable"
[ "$status" -eq 2 ] || fail "$name" "exit $status, expected 2" "$work/unparsable.out"
echo "PASS $name"

name="a region that does not render is not a pass"
unrendered=$work/unrendered
copy_tree "$unrendered"
printf '{{ if eq .Values.region "seoul" }}{{ fail "render probe" }}{{ end }}\n' >"$unrendered/deploy/chart/templates/render-probe.yaml"
track "$unrendered"
run_scan "$work/unrendered.out" "$unrendered"
[ "$status" -eq 2 ] || fail "$name" "exit $status, expected 2" "$work/unrendered.out"
grep -qF "values-seoul.yaml failed" "$work/unrendered.out" && grep -qF "render probe" "$work/unrendered.out" \
  || fail "$name" "the output does not name seoul and the render failure" "$work/unrendered.out"
echo "PASS $name"

name="an unknown region is not a pass"
third=$work/third-region
copy_tree "$third"
sed 's/^region: seoul$/region: probe/' "$third/deploy/chart/values-seoul.yaml" >"$third/deploy/chart/values-probe.yaml"
has_line "$third/deploy/chart/values-probe.yaml" "region: probe" || fail "$name" "the region rewrite matched nothing"
track "$third"
run_scan "$work/third-region.out" "$third"
[ "$status" -eq 2 ] || fail "$name" "exit $status, expected 2" "$work/third-region.out"
grep -qF "values-probe.yaml failed" "$work/third-region.out" \
  && grep -qF "don't meet the specifications of the schema" "$work/third-region.out" \
  || fail "$name" "the output does not name values-probe.yaml and the schema" "$work/third-region.out"
echo "PASS $name"

name="a missing repo-dir is exit 2"
run_scan "$work/no-repo.out" "$work/does-not-exist"
[ "$status" -eq 2 ] || fail "$name" "exit $status, expected 2" "$work/no-repo.out"
echo "PASS $name"

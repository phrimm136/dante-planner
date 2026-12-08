#!/usr/bin/env bash
set -Eeuo pipefail
shopt -s nullglob
trap 'echo "config-scan: line $LINENO exited $?" >&2; exit 2' ERR

usage() {
  echo "usage: $0 [--update] [repo-dir]   (default: the repository this script lives in; needs docker, git and python3 with PyYAML)" >&2
  exit 2
}

update=false
if [ "${1:-}" = "--update" ]; then
  update=true
  shift
fi
[ $# -le 1 ] || usage
case "${1:-}" in -*) usage ;; esac

fail_tool() {
  echo "config-scan: $1" >&2
  [ ! -s "${2:-/dev/null}" ] || cat "$2" >&2
  exit 2
}

script_dir=$(cd "$(dirname "$0")" && pwd)
. "$script_dir/images.sh"
CHECKOV_IMAGE=${CONFIG_SCAN_CHECKOV_IMAGE:-$CHECKOV_IMAGE}
repo=$(cd "${1:-$script_dir/../..}" 2>/dev/null && pwd) || fail_tool "repo-dir ${1:-} is not a directory"
baselines=$repo/.github/config-scan
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
trap 'exit 130' INT

regions=()
for values_file in "$repo"/deploy/chart/values-*.yaml; do
  region=$(basename "$values_file" .yaml)
  regions+=("${region#values-}")
done
[ "${#regions[@]}" -gt 0 ] || fail_tool "no values-<region>.yaml under $repo/deploy/chart"

mkdir -p "$work/terraform"
tracked=$(git -C "$repo" ls-files terraform) || fail_tool "git ls-files failed in $repo; the terraform input needs a git checkout"
[ -n "$tracked" ] || fail_tool "git ls-files terraform in $repo listed nothing"
git -C "$repo" ls-files -z terraform | tar -C "$repo" --null -T - -cf - | tar -C "$work/terraform" --strip-components=1 -xf - \
  || fail_tool "copying the tracked terraform files out of $repo failed"

mkdir -p "$work/kubernetes"
for region in "${regions[@]}"; do
  render=$work/kubernetes/$region.yaml
  if ! docker run --rm --network none -v "$repo/deploy/chart:/chart:ro" "$HELM_IMAGE" template "danteplanner-$region" /chart \
    -f "/chart/values-$region.yaml" >"$render" 2>"$work/helm.err"; then
    fail_tool "helm template deploy/chart with values-$region.yaml failed" "$work/helm.err"
  fi
  [ -s "$render" ] || fail_tool "helm template deploy/chart with values-$region.yaml printed nothing" "$work/helm.err"
done

"$script_dir/render-charts.sh" "$work/kubernetes" "$work/kubernetes"/*.yaml >/dev/null 2>"$work/charts.err" \
  || fail_tool "rendering the charts of the rendered Applications failed" "$work/charts.err"

scan() {
  local input=$1 framework=$2 status=0
  docker run --rm --network none --user "$(id -u):$(id -g)" -e HOME=/tmp \
    -v "$work/$input:/scan:ro" "$CHECKOV_IMAGE" \
    -d /scan --framework "$framework" --skip-download --quiet --compact -o json \
    >"$work/$input.json" 2>"$work/$input.err" || status=$?
  echo "$status" >"$work/$input.status"
}
# The scans are independent, so they run at once; the job's time is the slowest one's.
scan terraform terraform &
scan kubernetes kubernetes &
wait
for input in terraform kubernetes; do
  status=$(cat "$work/$input.status" 2>/dev/null || echo missing)
  case $status in
    0 | 1) ;;
    *) fail_tool "checkov on the $input input exited $status" "$work/$input.err" ;;
  esac
done

compare_status=0
python3 -I "$script_dir/config-scan-compare.py" "$update" \
  terraform "$baselines/terraform.baseline.json" "$work/terraform.json" "$work/terraform.err" \
  kubernetes "$baselines/kubernetes.baseline.json" "$work/kubernetes.json" "$work/kubernetes.err" || compare_status=$?
exit "$compare_status"

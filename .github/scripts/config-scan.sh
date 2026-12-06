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
. "$script_dir/edge-states.sh"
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

# One kubernetes input per edge state, scanned on its own: a graph check such as CKV2_K8S_6 reads every
# object in its input, so a NetworkPolicy of the final state must not count for a pod of another state.
for state in "${EDGE_STATES[@]}"; do
  mapfile -t state_values < <(edge_state_values "$state")
  mkdir -p "$work/kubernetes-$state"
  for region in "${regions[@]}"; do
    render=$work/kubernetes-$state/$region.yaml
    if ! docker run --rm --network none -v "$repo/deploy/chart:/chart:ro" "$HELM_IMAGE" template "danteplanner-$region" /chart \
      -f "/chart/values-$region.yaml" "${state_values[@]}" >"$render" 2>"$work/helm.err"; then
      fail_tool "helm template deploy/chart with values-$region.yaml failed in the $state edge state (${state_values[*]})" "$work/helm.err"
    fi
    [ -s "$render" ] || fail_tool "helm template deploy/chart with values-$region.yaml printed nothing in the $state edge state (${state_values[*]})" "$work/helm.err"
  done
done

# Each state's input holds the charts of the Applications that state renders. The states render at
# once, each writing its exit status, as the scans below do.
render_state_charts() {
  local state=$1 status=0
  "$script_dir/render-charts.sh" "$work/kubernetes-$state" "$work/kubernetes-$state"/*.yaml >/dev/null 2>"$work/charts-$state.err" || status=$?
  echo "$status" >"$work/charts-$state.status"
}
for state in "${EDGE_STATES[@]}"; do render_state_charts "$state" & done
wait
for state in "${EDGE_STATES[@]}"; do
  [ "$(cat "$work/charts-$state.status" 2>/dev/null || echo missing)" = 0 ] \
    || fail_tool "rendering the charts of the rendered Applications in the $state edge state failed" "$work/charts-$state.err"
done

scan() {
  local input=$1 framework=$2 status=0
  docker run --rm --network none --user "$(id -u):$(id -g)" -e HOME=/tmp \
    -v "$work/$input:/scan:ro" "$CHECKOV_IMAGE" \
    -d /scan --framework "$framework" --skip-download --quiet --compact -o json \
    >"$work/$input.json" 2>"$work/$input.err" || status=$?
  echo "$status" >"$work/$input.status"
}
# The scans are independent, so they run at once; the job's time is the slowest one's.
inputs=(terraform)
scan terraform terraform &
kubernetes_scans=()
for state in "${EDGE_STATES[@]}"; do
  inputs+=("kubernetes-$state")
  scan "kubernetes-$state" kubernetes &
  kubernetes_scans+=("$work/kubernetes-$state.json" "$work/kubernetes-$state.err" "$work/kubernetes-$state" "/$state")
done
wait
for input in "${inputs[@]}"; do
  status=$(cat "$work/$input.status" 2>/dev/null || echo missing)
  case $status in
    0 | 1) ;;
    *) fail_tool "checkov on the $input input exited $status" "$work/$input.err" ;;
  esac
done

compare_status=0
python3 -I "$script_dir/config-scan-compare.py" "$update" \
  terraform "$baselines/terraform.baseline.json" 1 "$work/terraform.json" "$work/terraform.err" "$work/terraform" "" \
  kubernetes "$baselines/kubernetes.baseline.json" "${#EDGE_STATES[@]}" "${kubernetes_scans[@]}" || compare_status=$?
exit "$compare_status"

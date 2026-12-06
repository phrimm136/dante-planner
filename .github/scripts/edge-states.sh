# The edge states a region may be in (ADR 598), as helm --set arguments. deploy-test and config-scan
# render every region in each state, whichever one its values select, so an object one state adds is
# checked before a region moves to it.
LEGACY_EDGE_VALUES=(--set edge.origin=localhost --set edge.legacy=true)
SIDE_BY_SIDE_EDGE_VALUES=(--set edge.origin=service --set edge.legacy=true)
FINAL_EDGE_VALUES=(--set edge.origin=service --set edge.legacy=false --set networkPolicy.enabled=true --set pss.enforce=true)
EDGE_STATES=(legacy side-by-side final)

edge_state_values() {
  case $1 in
    legacy) printf '%s\n' "${LEGACY_EDGE_VALUES[@]}" ;;
    side-by-side) printf '%s\n' "${SIDE_BY_SIDE_EDGE_VALUES[@]}" ;;
    final) printf '%s\n' "${FINAL_EDGE_VALUES[@]}" ;;
    *) return 1 ;;
  esac
}

# The three edge states of ADR 598's cutover, as helm --set arguments. deploy-test and config-scan
# render every region in each, whichever its values select, so an object one state adds is checked
# before a region moves to it. A region between side-by-side and final (legacy off, NetworkPolicies
# or Pod Security not yet enforced) renders the final state's objects less those two.
# The legacy pair cannot be selected by a NetworkPolicy and breaks Pod Security restricted, so the two
# states that keep it turn both off whatever a region's values set.
LEGACY_EDGE_VALUES=(--set edge.origin=localhost --set edge.legacy=true --set networkPolicy.enabled=false --set pss.enforce=false)
SIDE_BY_SIDE_EDGE_VALUES=(--set edge.origin=service --set edge.legacy=true --set networkPolicy.enabled=false --set pss.enforce=false)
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

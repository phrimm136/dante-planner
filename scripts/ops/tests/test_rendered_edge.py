import importlib.util
import unittest
from pathlib import Path

import yaml

REPO_ROOT = Path(__file__).resolve().parents[3]
RULE_PATH = REPO_ROOT / ".github" / "scripts" / "rendered-edge.py"
FIXTURE_DIR = Path(__file__).resolve().parent / "fixtures"
CHART_PATHS = sorted((FIXTURE_DIR / "rendered-netpol").glob("chart-*.yaml"))


def load_rule():
    rule_spec = importlib.util.spec_from_file_location("rendered_edge", RULE_PATH)
    rule_module = importlib.util.module_from_spec(rule_spec)
    rule_spec.loader.exec_module(rule_module)
    return rule_module


RENDERED_EDGE = load_rule()


def recorded_objects(file_name):
    return [manifest for manifest in yaml.safe_load_all((FIXTURE_DIR / "rendered-edge" / file_name).read_text()) if manifest]


def final_problems(manifests):
    return RENDERED_EDGE.final_problems(manifests, RENDERED_EDGE.chart_workloads_in_namespace(manifests, CHART_PATHS))


def legacy_problems(manifests):
    return RENDERED_EDGE.legacy_problems(manifests, side_by_side=False)


def side_by_side_objects():
    connector = named_object(recorded_objects("oregon-final.yaml"), "DaemonSet", "cloudflared-edge")
    return recorded_objects("oregon-default.yaml") + [connector]


def named_object(manifests, kind_name, object_name):
    return next(manifest for manifest in manifests if manifest["kind"] == kind_name and manifest["metadata"]["name"] == object_name)


class RenderedEdgeTest(unittest.TestCase):
    def test_the_recorded_renders_pass(self):
        self.assertEqual(legacy_problems(recorded_objects("oregon-default.yaml")), [])
        self.assertEqual(final_problems(recorded_objects("oregon-final.yaml")), [])

    def test_the_legacy_pair_beside_cloudflared_edge_passes_as_side_by_side(self):
        self.assertEqual(RENDERED_EDGE.legacy_problems(side_by_side_objects(), side_by_side=True), [])

    def test_cloudflared_edge_fails_while_the_origin_is_localhost(self):
        self.assertEqual(legacy_problems(side_by_side_objects()),
                         ["renders DaemonSet cloudflared-edge although edge.origin is localhost"])

    def test_side_by_side_without_cloudflared_edge_fails(self):
        self.assertEqual(RENDERED_EDGE.legacy_problems(recorded_objects("oregon-default.yaml"), side_by_side=True),
                         ["renders no DaemonSet cloudflared-edge on role=data although edge.origin is service"])

    def test_side_by_side_with_cloudflared_edge_off_the_data_node_fails(self):
        manifests = side_by_side_objects()
        named_object(manifests, "DaemonSet", "cloudflared-edge")["spec"]["template"]["spec"]["nodeSelector"] = {"role": "ingress"}
        self.assertEqual(RENDERED_EDGE.legacy_problems(manifests, side_by_side=True),
                         ["renders no DaemonSet cloudflared-edge on role=data although edge.origin is service"])

    def test_a_legacy_connector_that_does_not_prune_last_fails(self):
        manifests = recorded_objects("oregon-default.yaml")
        named_object(manifests, "DaemonSet", "cloudflared")["metadata"].pop("annotations")
        self.assertEqual(legacy_problems(manifests), [
            f"DaemonSet cloudflared lacks {RENDERED_EDGE.SYNC_OPTIONS_KEY}: PruneLast=true, "
            "so a flip that also adds cloudflared-edge may leave the tunnel without a connector"])

    def test_an_edge_route_that_does_not_prune_last_fails(self):
        manifests = recorded_objects("oregon-default.yaml")
        named_object(manifests, "HTTPRoute", "healthz-local-edge")["metadata"].pop("annotations")
        self.assertEqual(legacy_problems(manifests), [
            f"HTTPRoute healthz-local-edge lacks {RENDERED_EDGE.SYNC_OPTIONS_KEY}: PruneLast=true, "
            "so the edge.legacy flip may prune it before healthz-local reaches Gateway edge"])

    def test_the_final_routes_match_their_side_by_side_edge_twins(self):
        self.assertEqual(RENDERED_EDGE.final_route_problems(recorded_objects("oregon-final.yaml"), side_by_side_objects()), [])

    def test_a_final_route_whose_rules_drift_from_its_edge_twin_fails(self):
        final_manifests = recorded_objects("oregon-final.yaml")
        named_object(final_manifests, "HTTPRoute", "backend")["spec"]["rules"][0]["filters"] = []
        self.assertEqual(RENDERED_EDGE.final_route_problems(final_manifests, side_by_side_objects()),
                         ["HTTPRoute backend differs from the side-by-side backend-edge beyond its parentRefs"])

    def test_an_unlabeled_legacy_class_fails(self):
        manifests = recorded_objects("oregon-default.yaml")
        named_object(manifests, "GatewayClass", "traefik")["metadata"].pop("labels")
        self.assertEqual(legacy_problems(manifests),
                         ["GatewayClass traefik is not labeled edge=legacy, so traefik-edge would serve it too"])

    def test_a_legacy_traefik_without_the_selector_fails(self):
        manifests = recorded_objects("oregon-default.yaml")
        container_args = named_object(manifests, "DaemonSet", "traefik")["spec"]["template"]["spec"]["containers"][0]["args"]
        container_args.remove(RENDERED_EDGE.LEGACY_SELECTOR_ARG)
        self.assertEqual(legacy_problems(manifests), [
            f"DaemonSet traefik lacks {RENDERED_EDGE.LEGACY_SELECTOR_ARG}, so it would serve GatewayClass traefik-edge too"])

    def test_an_edge_route_that_drifts_from_its_twin_fails(self):
        manifests = recorded_objects("oregon-default.yaml")
        named_object(manifests, "HTTPRoute", "backend-edge")["spec"]["rules"][0]["filters"] = []
        self.assertEqual(legacy_problems(manifests),
                         ["HTTPRoute backend-edge differs from backend beyond its parentRefs"])

    def test_the_final_render_checked_as_legacy_fails(self):
        problem_lines = legacy_problems(recorded_objects("oregon-final.yaml"))
        self.assertIn("renders no DaemonSet traefik, which edge.legacy=true keeps", problem_lines)
        self.assertIn("renders DaemonSet cloudflared-edge although edge.origin is localhost", problem_lines)
        self.assertIn("renders a NetworkPolicy although networkPolicy.enabled is false", problem_lines)
        self.assertIn("Namespace danteplanner carries pod-security.kubernetes.io/enforce although pss.enforce is false", problem_lines)

    def test_the_legacy_render_checked_as_final_fails(self):
        problem_lines = final_problems(recorded_objects("oregon-default.yaml"))
        self.assertIn("HTTPRoute backend attaches to ['web'], want ['edge']", problem_lines)
        self.assertIn("renders no DaemonSet cloudflared-edge on role=data", problem_lines)
        self.assertIn("DaemonSet traefik shares the host network", problem_lines)
        self.assertIn("DaemonSet cloudflared shares the host network", problem_lines)


if __name__ == "__main__":
    unittest.main()

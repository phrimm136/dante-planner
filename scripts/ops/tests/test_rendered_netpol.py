import importlib.util
import unittest
from pathlib import Path

import yaml

REPO_ROOT = Path(__file__).resolve().parents[3]
RULE_PATH = REPO_ROOT / ".github" / "scripts" / "rendered-netpol.py"
FIXTURE_DIR = Path(__file__).resolve().parent / "fixtures" / "rendered-netpol"


def load_rule():
    rule_spec = importlib.util.spec_from_file_location("rendered_netpol", RULE_PATH)
    rule_module = importlib.util.module_from_spec(rule_spec)
    rule_spec.loader.exec_module(rule_module)
    return rule_module


RENDERED_NETPOL = load_rule()
CHART_PATHS = sorted(FIXTURE_DIR.glob("chart-*.yaml"))


def region_objects():
    return [manifest for manifest in yaml.safe_load_all((FIXTURE_DIR / "oregon.yaml").read_text()) if manifest]


def named_policy(objects, policy_name):
    return next(manifest for manifest in objects if manifest["kind"] == "NetworkPolicy" and manifest["metadata"]["name"] == policy_name)


class RenderedNetpolTest(unittest.TestCase):
    def test_the_recorded_render_passes_and_skips_charts_outside_the_namespace(self):
        self.assertEqual(RENDERED_NETPOL.find_problems(region_objects(), CHART_PATHS), [])

    def test_a_render_without_policies_fails(self):
        objects = [manifest for manifest in region_objects() if manifest["kind"] != "NetworkPolicy"]
        self.assertEqual(RENDERED_NETPOL.find_problems(objects, CHART_PATHS),
                         ["no NetworkPolicy in namespace danteplanner is rendered"])

    def test_a_missing_default_deny_fails(self):
        objects = [manifest for manifest in region_objects() if manifest["metadata"]["name"] != "default-deny-ingress"]
        self.assertEqual(RENDERED_NETPOL.find_problems(objects, CHART_PATHS),
                         ["no default-deny policy (podSelector {}, policyTypes [Ingress], no ingress rule) is rendered"])

    def test_a_pod_no_policy_admits_fails(self):
        objects = [manifest for manifest in region_objects() if manifest["metadata"]["name"] != "mysqld-exporter"
                   or manifest["kind"] != "NetworkPolicy"]
        self.assertEqual(RENDERED_NETPOL.find_problems(objects, CHART_PATHS), [
            "Deployment mysqld-exporter: no NetworkPolicy admits ingress to it; add an allow, or list it in "
            "NO_INGRESS_WORKLOADS of .github/scripts/rendered-netpol.py if no pod connects to it",
            "Deployment mysqld-exporter: Prometheus scrapes port 9104, but no NetworkPolicy admits app=prometheus to it"])

    def test_a_from_selector_matching_no_pod_fails(self):
        objects = region_objects()
        named_policy(objects, "traefik-edge")["spec"]["ingress"][0]["from"][0]["podSelector"] = {"matchLabels": {"app": "cloudflared"}}
        self.assertEqual(RENDERED_NETPOL.find_problems(objects, CHART_PATHS), [
            "NetworkPolicy traefik-edge: from-selector {'matchLabels': {'app': 'cloudflared'}} matches no rendered pod"])

    def test_a_port_the_pods_do_not_open_fails(self):
        objects = region_objects()
        named_policy(objects, "backend")["spec"]["ingress"][0]["ports"] = [{"port": 8081}]
        self.assertEqual(RENDERED_NETPOL.find_problems(objects, CHART_PATHS), [
            "NetworkPolicy backend: port 8081 is no container port of the pods it selects",
            "DaemonSet backend: Prometheus scrapes port 8080, but no NetworkPolicy admits app=prometheus to it"])

    def test_a_listed_pod_that_a_policy_admits_fails(self):
        objects = region_objects()
        named_policy(objects, "backend")["spec"]["podSelector"] = {
            "matchExpressions": [{"key": "app", "operator": "In", "values": ["backend", "prometheus"]}]}
        named_policy(objects, "backend")["spec"]["ingress"][0]["ports"] = [{"port": 8080}, {"port": 9090}]
        self.assertEqual(RENDERED_NETPOL.find_problems(objects, CHART_PATHS), [
            "Deployment prometheus: a NetworkPolicy admits ingress to it, but NO_INGRESS_WORKLOADS lists it; remove the entry"])

    def test_a_scraped_pod_whose_policy_omits_prometheus_fails(self):
        objects = region_objects()
        del named_policy(objects, "traefik-edge")["spec"]["ingress"][1]
        self.assertEqual(RENDERED_NETPOL.find_problems(objects, CHART_PATHS), [
            "DaemonSet traefik-edge: Prometheus scrapes port 9100, but no NetworkPolicy admits app=prometheus to it"])

    def test_a_scraped_pod_whose_policy_admits_prometheus_on_another_port_fails(self):
        objects = region_objects()
        named_policy(objects, "mysqld-exporter")["spec"]["ingress"][0]["ports"] = [{"port": 9105}]
        self.assertEqual(RENDERED_NETPOL.find_problems(objects, CHART_PATHS), [
            "NetworkPolicy mysqld-exporter: port 9105 is no container port of the pods it selects",
            "Deployment mysqld-exporter: Prometheus scrapes port 9104, but no NetworkPolicy admits app=prometheus to it"])

    def test_a_scraped_pod_whose_policy_has_no_prometheus_peer_fails(self):
        objects = region_objects()
        named_policy(objects, "backend")["spec"]["ingress"][0]["from"] = [{"podSelector": {"matchLabels": {"app": "traefik-edge"}}}]
        self.assertEqual(RENDERED_NETPOL.find_problems(objects, CHART_PATHS), [
            "DaemonSet backend: Prometheus scrapes port 8080, but no NetworkPolicy admits app=prometheus to it"])

    def test_a_named_scrape_port_or_a_rule_without_ports_admits_prometheus(self):
        objects = region_objects()
        named_policy(objects, "traefik-edge")["spec"]["ingress"][1]["ports"] = [{"port": "metrics"}]
        del named_policy(objects, "mysqld-exporter")["spec"]["ingress"][0]["ports"]
        self.assertEqual(RENDERED_NETPOL.find_problems(objects, CHART_PATHS), [])

    def test_a_scrape_port_admitted_only_for_udp_fails(self):
        objects = region_objects()
        named_policy(objects, "traefik-edge")["spec"]["ingress"][1]["ports"] = [{"port": 9100, "protocol": "UDP"}]
        self.assertEqual(RENDERED_NETPOL.find_problems(objects, CHART_PATHS), [
            "DaemonSet traefik-edge: Prometheus scrapes port 9100, but no NetworkPolicy admits app=prometheus to it"])

    def test_a_rule_without_from_admits_prometheus(self):
        objects = region_objects()
        del named_policy(objects, "mysqld-exporter")["spec"]["ingress"][0]["from"]
        self.assertEqual(RENDERED_NETPOL.find_problems(objects, CHART_PATHS), [])

    def test_empty_or_null_from_and_ports_and_a_portless_entry_admit_prometheus(self):
        objects = region_objects()
        named_policy(objects, "mysqld-exporter")["spec"]["ingress"][0].update({"from": [], "ports": None})
        named_policy(objects, "traefik-edge")["spec"]["ingress"][1].update({"from": None, "ports": [{"protocol": "TCP"}]})
        self.assertEqual(RENDERED_NETPOL.find_problems(objects, CHART_PATHS), [])

    def test_a_prometheus_peer_with_a_namespace_selector_does_not_admit(self):
        objects = region_objects()
        named_policy(objects, "backend")["spec"]["ingress"][0]["from"] = [
            {"namespaceSelector": {}, "podSelector": {"matchLabels": {"app": "prometheus"}}}]
        self.assertEqual(RENDERED_NETPOL.find_problems(objects, CHART_PATHS), [
            "DaemonSet backend: Prometheus scrapes port 8080, but no NetworkPolicy admits app=prometheus to it"])

    def test_a_scraped_pod_without_a_port_annotation_fails(self):
        objects = region_objects()
        backend = next(manifest for manifest in objects if manifest["kind"] == "DaemonSet" and manifest["metadata"]["name"] == "backend")
        del backend["spec"]["template"]["metadata"]["annotations"]["prometheus.io/port"]
        self.assertEqual(RENDERED_NETPOL.find_problems(objects, CHART_PATHS), [
            "DaemonSet backend: Prometheus scrapes it, but its pod template has no prometheus.io/port annotation"])

    def test_a_listed_workload_that_is_not_rendered_fails(self):
        chart_paths = [chart_path for chart_path in CHART_PATHS if chart_path.name != "chart-alloy.yaml"]
        self.assertEqual(RENDERED_NETPOL.find_problems(region_objects(), chart_paths),
                         ["NO_INGRESS_WORKLOADS lists Deployment alloy, which is not rendered into danteplanner; remove the entry"])


if __name__ == "__main__":
    unittest.main()

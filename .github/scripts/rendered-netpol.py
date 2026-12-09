import pathlib
import sys

import yaml

POLICY_NAMESPACE = "danteplanner"
POD_KINDS = {"Deployment", "DaemonSet", "StatefulSet"}
NO_INGRESS_WORKLOADS = {
    ("DaemonSet", "cloudflared-edge"),
    ("Deployment", "prometheus"),
    ("Deployment", "alloy"),
}
PROMETHEUS_WORKLOAD = ("Deployment", "prometheus")


def read_objects(rendered_path):
    for manifest in yaml.safe_load_all(pathlib.Path(rendered_path).read_text(encoding="utf-8")):
        if manifest:
            yield manifest


def chart_namespaces(region_objects):
    return {
        manifest["metadata"]["name"]: manifest["spec"]["destination"].get("namespace")
        for manifest in region_objects
        if manifest["kind"] == "Application"
    }


def pod_workloads(region_objects, chart_paths):
    workloads = [
        manifest
        for manifest in region_objects
        if manifest["kind"] in POD_KINDS and manifest["metadata"].get("namespace") == POLICY_NAMESPACE
    ]
    app_namespaces = chart_namespaces(region_objects)
    for chart_path in chart_paths:
        app_name = pathlib.Path(chart_path).stem.removeprefix("chart-")
        if app_namespaces.get(app_name) != POLICY_NAMESPACE:
            continue
        workloads += [manifest for manifest in read_objects(chart_path) if manifest["kind"] in POD_KINDS]
    return workloads


def expression_holds(pod_labels, label_expression):
    label_key, label_operator = label_expression["key"], label_expression["operator"]
    allowed_values = label_expression.get("values") or []
    if label_operator == "In":
        return pod_labels.get(label_key) in allowed_values
    if label_operator == "NotIn":
        return label_key in pod_labels and pod_labels[label_key] not in allowed_values
    if label_operator == "Exists":
        return label_key in pod_labels
    if label_operator == "DoesNotExist":
        return label_key not in pod_labels
    raise ValueError(f"unknown matchExpressions operator {label_operator}")


def selector_matches(label_selector, pod_labels):
    return all(pod_labels.get(label_key) == label_value for label_key, label_value in (label_selector.get("matchLabels") or {}).items()) and all(
        expression_holds(pod_labels, label_expression) for label_expression in label_selector.get("matchExpressions") or []
    )


def workload_labels(workload):
    return (workload["spec"]["template"].get("metadata") or {}).get("labels") or {}


def container_ports(workload):
    resolved_ports = {}
    for pod_container in workload["spec"]["template"]["spec"]["containers"]:
        for container_port in pod_container.get("ports") or []:
            resolved_ports[container_port["containerPort"]] = container_port["containerPort"]
            if "name" in container_port:
                resolved_ports[container_port["name"]] = container_port["containerPort"]
    return resolved_ports


def workload_key(workload):
    return (workload["kind"], workload["metadata"]["name"])


def pod_annotations(workload):
    return (workload["spec"]["template"].get("metadata") or {}).get("annotations") or {}


def port_admits(port_entry, scrape_port, workload):
    if port_entry.get("protocol", "TCP") != "TCP":
        return False
    return "port" not in port_entry or container_ports(workload).get(port_entry["port"], port_entry["port"]) == scrape_port


def rule_admits(ingress_rule, peer_labels, scrape_port, workload):
    from_admits = not ingress_rule.get("from") or any(
        "podSelector" in peer_entry and "namespaceSelector" not in peer_entry and selector_matches(peer_entry["podSelector"], peer_labels)
        for peer_entry in ingress_rule["from"]
    )
    ports_admit = not ingress_rule.get("ports") or any(port_admits(port_entry, scrape_port, workload) for port_entry in ingress_rule["ports"])
    return from_admits and ports_admit


def scrape_problems(workloads, policies):
    prometheus_labels = next((workload_labels(workload) for workload in workloads if workload_key(workload) == PROMETHEUS_WORKLOAD), {})
    problem_lines = []
    for workload in workloads:
        annotations = pod_annotations(workload)
        if annotations.get("prometheus.io/scrape") != "true":
            continue
        subject = "{} {}".format(*workload_key(workload))
        if "prometheus.io/port" not in annotations:
            problem_lines.append(f"{subject}: Prometheus scrapes it, but its pod template has no prometheus.io/port annotation")
            continue
        scrape_port = int(annotations["prometheus.io/port"])
        admitted = any(
            rule_admits(ingress_rule, prometheus_labels, scrape_port, workload)
            for policy in policies
            if selector_matches(policy["spec"]["podSelector"], workload_labels(workload))
            for ingress_rule in policy["spec"].get("ingress") or []
        )
        if not admitted:
            problem_lines.append(f"{subject}: Prometheus scrapes port {scrape_port}, but no NetworkPolicy admits app=prometheus to it")
    return problem_lines


def find_problems(region_objects, chart_paths):
    workloads = pod_workloads(region_objects, chart_paths)
    policies = [
        manifest
        for manifest in region_objects
        if manifest["kind"] == "NetworkPolicy" and manifest["metadata"].get("namespace") == POLICY_NAMESPACE
    ]
    if not policies:
        return [f"no NetworkPolicy in namespace {POLICY_NAMESPACE} is rendered"]
    problem_lines = []
    deny_policies = [
        policy for policy in policies if policy["spec"].get("podSelector") == {} and "ingress" not in policy["spec"]
        and policy["spec"].get("policyTypes") == ["Ingress"]
    ]
    if not deny_policies:
        problem_lines.append("no default-deny policy (podSelector {}, policyTypes [Ingress], no ingress rule) is rendered")
    admitted_keys = set()
    for policy in policies:
        if "ingress" not in policy["spec"]:
            continue
        policy_name = policy["metadata"]["name"]
        selected_workloads = [
            workload for workload in workloads if selector_matches(policy["spec"]["podSelector"], workload_labels(workload))
        ]
        if not selected_workloads:
            problem_lines.append(f"NetworkPolicy {policy_name}: its podSelector selects no rendered pod")
        admitted_keys |= {workload_key(workload) for workload in selected_workloads}
        selected_ports = {port_value for workload in selected_workloads for port_value in container_ports(workload)}
        for ingress_rule in policy["spec"]["ingress"]:
            for peer_entry in ingress_rule.get("from") or []:
                if "podSelector" in peer_entry and not any(
                    selector_matches(peer_entry["podSelector"], workload_labels(workload)) for workload in workloads
                ):
                    problem_lines.append(f"NetworkPolicy {policy_name}: from-selector {peer_entry['podSelector']} matches no rendered pod")
            for port_entry in ingress_rule.get("ports") or []:
                if "port" in port_entry and port_entry["port"] not in selected_ports:
                    problem_lines.append(f"NetworkPolicy {policy_name}: port {port_entry['port']} is no container port of the pods it selects")
    for workload in workloads:
        subject = "{} {}".format(*workload_key(workload))
        admitted = workload_key(workload) in admitted_keys
        listed = workload_key(workload) in NO_INGRESS_WORKLOADS
        if not admitted and not listed:
            problem_lines.append(f"{subject}: no NetworkPolicy admits ingress to it; add an allow, or list it in NO_INGRESS_WORKLOADS of .github/scripts/rendered-netpol.py if no pod connects to it")
        if admitted and listed:
            problem_lines.append(f"{subject}: a NetworkPolicy admits ingress to it, but NO_INGRESS_WORKLOADS lists it; remove the entry")
    problem_lines += scrape_problems(workloads, policies)
    rendered_keys = {workload_key(workload) for workload in workloads}
    for kind_name, workload_name in sorted(NO_INGRESS_WORKLOADS - rendered_keys):
        problem_lines.append(f"NO_INGRESS_WORKLOADS lists {kind_name} {workload_name}, which is not rendered into {POLICY_NAMESPACE}; remove the entry")
    return problem_lines


def main(argument_list):
    if "--regions" not in argument_list or "--charts" not in argument_list:
        print("usage: rendered-netpol.py --regions <region render>... --charts <chart-<app>.yaml>...   (needs PyYAML)", file=sys.stderr)
        return 2
    regions_at, charts_at = argument_list.index("--regions"), argument_list.index("--charts")
    region_paths = argument_list[regions_at + 1:charts_at] if regions_at < charts_at else argument_list[regions_at + 1:]
    chart_paths = argument_list[charts_at + 1:regions_at] if charts_at < regions_at else argument_list[charts_at + 1:]
    problem_lines = [
        f"{pathlib.Path(region_path).name}: {problem_line}"
        for region_path in region_paths
        for problem_line in find_problems(list(read_objects(region_path)), chart_paths)
    ]
    for problem_line in problem_lines:
        print(problem_line)
    return 1 if problem_lines else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

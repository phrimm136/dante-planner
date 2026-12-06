import copy
import pathlib
import sys

import yaml

EDGE_NAMESPACE = "danteplanner"
POD_KINDS = {"Deployment", "DaemonSet", "StatefulSet"}
ROUTE_NAMES = ("backend", "healthz-local")
LEGACY_OBJECTS = [
    ("DaemonSet", "traefik"),
    ("DaemonSet", "cloudflared"),
    ("GatewayClass", "traefik"),
    ("Gateway", "web"),
    ("ServiceAccount", "traefik"),
    ("ClusterRole", "traefik"),
    ("ClusterRoleBinding", "traefik"),
]
LEGACY_SELECTOR_ARG = "--providers.kubernetesgateway.labelselector=edge=legacy"
SYNC_OPTIONS_KEY = "argocd.argoproj.io/sync-options"
ENFORCE_LABEL = "pod-security.kubernetes.io/enforce"


def read_objects(rendered_path):
    for manifest in yaml.safe_load_all(pathlib.Path(rendered_path).read_text(encoding="utf-8")):
        if manifest:
            yield manifest


def objects_by_key(manifests):
    return {(manifest["kind"], manifest["metadata"]["name"]): manifest for manifest in manifests}


def parent_names(http_route):
    return [parent_ref["name"] for parent_ref in http_route["spec"]["parentRefs"]]


def node_role(workload):
    return (workload["spec"]["template"]["spec"].get("nodeSelector") or {}).get("role")


def route_problems(keyed_objects, route_gateways):
    rendered_routes = sorted(route_name for kind_name, route_name in keyed_objects if kind_name == "HTTPRoute")
    problem_lines = []
    if rendered_routes != sorted(route_gateways):
        problem_lines.append(f"renders HTTPRoutes {rendered_routes}, want {sorted(route_gateways)}")
    for route_name, gateway_name in route_gateways.items():
        http_route = keyed_objects.get(("HTTPRoute", route_name))
        if http_route and parent_names(http_route) != [gateway_name]:
            problem_lines.append(f"HTTPRoute {route_name} attaches to {parent_names(http_route)}, want [{gateway_name!r}]")
    return problem_lines


def edge_problems(keyed_objects):
    problem_lines = []
    gateway = keyed_objects.get(("Gateway", "edge"))
    if not gateway or gateway["spec"]["gatewayClassName"] != "traefik-edge":
        problem_lines.append("renders no Gateway edge of GatewayClass traefik-edge")
    gateway_class = keyed_objects.get(("GatewayClass", "traefik-edge"))
    if not gateway_class or (gateway_class["metadata"].get("labels") or {}).get("edge") != "chart":
        problem_lines.append("renders no GatewayClass traefik-edge labeled edge=chart")
    return problem_lines


def spec_without_parents(http_route):
    route_spec = copy.deepcopy(http_route["spec"])
    route_spec.pop("parentRefs")
    return route_spec


def prunes_last(manifest):
    sync_options = ((manifest.get("metadata") or {}).get("annotations") or {}).get(SYNC_OPTIONS_KEY, "")
    return "PruneLast=true" in sync_options.split(",")


def legacy_problems(manifests, side_by_side):
    """edge.legacy=true: the legacy pair serves; side_by_side (edge.origin=service) adds cloudflared-edge."""
    keyed_objects = objects_by_key(manifests)
    problem_lines = edge_problems(keyed_objects)
    for kind_name, object_name in LEGACY_OBJECTS:
        if (kind_name, object_name) not in keyed_objects:
            problem_lines.append(f"renders no {kind_name} {object_name}, which edge.legacy=true keeps")
    for workload_name in ("traefik", "cloudflared"):
        workload = keyed_objects.get(("DaemonSet", workload_name))
        if workload and node_role(workload) != "ingress":
            problem_lines.append(f"DaemonSet {workload_name} runs on role={node_role(workload)}, want role=ingress")
    legacy_class = keyed_objects.get(("GatewayClass", "traefik"))
    if legacy_class and (legacy_class["metadata"].get("labels") or {}).get("edge") != "legacy":
        problem_lines.append("GatewayClass traefik is not labeled edge=legacy, so traefik-edge would serve it too")
    legacy_traefik = keyed_objects.get(("DaemonSet", "traefik"))
    if legacy_traefik and LEGACY_SELECTOR_ARG not in legacy_traefik["spec"]["template"]["spec"]["containers"][0]["args"]:
        problem_lines.append(f"DaemonSet traefik lacks {LEGACY_SELECTOR_ARG}, so it would serve GatewayClass traefik-edge too")
    route_gateways = {route_name: "web" for route_name in ROUTE_NAMES} | {f"{route_name}-edge": "edge" for route_name in ROUTE_NAMES}
    problem_lines += route_problems(keyed_objects, route_gateways)
    for route_name in ROUTE_NAMES:
        legacy_route, edge_route = keyed_objects.get(("HTTPRoute", route_name)), keyed_objects.get(("HTTPRoute", f"{route_name}-edge"))
        if legacy_route and edge_route:
            if spec_without_parents(legacy_route) != spec_without_parents(edge_route):
                problem_lines.append(f"HTTPRoute {route_name}-edge differs from {route_name} beyond its parentRefs")
        if edge_route and not prunes_last(edge_route):
            problem_lines.append(f"HTTPRoute {route_name}-edge lacks {SYNC_OPTIONS_KEY}: PruneLast=true, so the edge.legacy flip may prune it before {route_name} reaches Gateway edge")
    legacy_connector = keyed_objects.get(("DaemonSet", "cloudflared"))
    if legacy_connector and not prunes_last(legacy_connector):
        problem_lines.append(f"DaemonSet cloudflared lacks {SYNC_OPTIONS_KEY}: PruneLast=true, so a flip that also adds cloudflared-edge may leave the tunnel without a connector")
    connector = keyed_objects.get(("DaemonSet", "cloudflared-edge"))
    if side_by_side and (not connector or node_role(connector) != "data"):
        problem_lines.append("renders no DaemonSet cloudflared-edge on role=data although edge.origin is service")
    if not side_by_side and connector:
        problem_lines.append("renders DaemonSet cloudflared-edge although edge.origin is localhost")
    if any(kind_name == "NetworkPolicy" for kind_name, _ in keyed_objects):
        problem_lines.append("renders a NetworkPolicy although networkPolicy.enabled is false")
    namespace_labels = keyed_objects[("Namespace", EDGE_NAMESPACE)]["metadata"].get("labels") or {}
    if ENFORCE_LABEL in namespace_labels:
        problem_lines.append(f"Namespace {EDGE_NAMESPACE} carries {ENFORCE_LABEL} although pss.enforce is false")
    return problem_lines


def final_problems(manifests, chart_workloads):
    keyed_objects = objects_by_key(manifests)
    problem_lines = edge_problems(keyed_objects)
    for kind_name, object_name in LEGACY_OBJECTS:
        if (kind_name, object_name) in keyed_objects:
            problem_lines.append(f"renders {kind_name} {object_name} although edge.legacy is false")
    problem_lines += route_problems(keyed_objects, {route_name: "edge" for route_name in ROUTE_NAMES})
    connector = keyed_objects.get(("DaemonSet", "cloudflared-edge"))
    if not connector or node_role(connector) != "data":
        problem_lines.append("renders no DaemonSet cloudflared-edge on role=data")
    workloads = [
        manifest for manifest in manifests
        if manifest["kind"] in POD_KINDS and manifest["metadata"].get("namespace") == EDGE_NAMESPACE
    ] + chart_workloads
    for workload in workloads:
        if workload["spec"]["template"]["spec"].get("hostNetwork"):
            problem_lines.append(f"{workload['kind']} {workload['metadata']['name']} shares the host network")
    return problem_lines


def final_route_problems(final_manifests, side_by_side_manifests):
    """The final state serves each route under its own name; its rules must be the -edge twin's that the
    side-by-side state serves through traefik-edge, the routes deploy-test's behavior stage exercises."""
    final_objects, side_by_side_objects = objects_by_key(final_manifests), objects_by_key(side_by_side_manifests)
    problem_lines = []
    for route_name in ROUTE_NAMES:
        final_route = final_objects.get(("HTTPRoute", route_name))
        edge_twin = side_by_side_objects.get(("HTTPRoute", f"{route_name}-edge"))
        if final_route and edge_twin and spec_without_parents(final_route) != spec_without_parents(edge_twin):
            problem_lines.append(f"HTTPRoute {route_name} differs from the side-by-side {route_name}-edge beyond its parentRefs")
    return problem_lines


def chart_workloads_in_namespace(region_manifests, chart_paths):
    app_namespaces = {
        manifest["metadata"]["name"]: manifest["spec"]["destination"].get("namespace")
        for manifest in region_manifests if manifest["kind"] == "Application"
    }
    return [
        manifest
        for chart_path in chart_paths
        if app_namespaces.get(pathlib.Path(chart_path).stem.removeprefix("chart-")) == EDGE_NAMESPACE
        for manifest in read_objects(chart_path)
        if manifest["kind"] in POD_KINDS
    ]


def split_arguments(argument_list, flag_names):
    grouped_paths = {flag_name: [] for flag_name in flag_names}
    current_flag = None
    for argument_text in argument_list:
        if argument_text in grouped_paths:
            current_flag = argument_text
        elif current_flag is None:
            return None
        else:
            grouped_paths[current_flag].append(argument_text)
    return grouped_paths


def main(argument_list):
    grouped_paths = split_arguments(argument_list, ("--legacy", "--side-by-side", "--final", "--charts"))
    if not grouped_paths or not all(grouped_paths[flag_name] for flag_name in ("--legacy", "--side-by-side", "--final")):
        print("usage: rendered-edge.py --legacy <region render with edge.origin=localhost, edge.legacy=true>... --side-by-side <region render with edge.origin=service, edge.legacy=true>... --final <region render with edge.origin=service, edge.legacy=false>... --charts <chart-<app>.yaml>...   (needs PyYAML)", file=sys.stderr)
        return 2
    problem_lines = []
    for flag_name, side_by_side in (("--legacy", False), ("--side-by-side", True)):
        for region_path in grouped_paths[flag_name]:
            problem_lines += [f"{pathlib.Path(region_path).name}: {problem_line}" for problem_line in legacy_problems(list(read_objects(region_path)), side_by_side)]
    side_by_side_by_region = {pathlib.Path(path).name.removeprefix("side-by-side-"): path for path in grouped_paths["--side-by-side"]}
    for region_path in grouped_paths["--final"]:
        region_manifests = list(read_objects(region_path))
        chart_workloads = chart_workloads_in_namespace(region_manifests, grouped_paths["--charts"])
        problem_lines += [f"{pathlib.Path(region_path).name}: {problem_line}" for problem_line in final_problems(region_manifests, chart_workloads)]
        side_by_side_path = side_by_side_by_region.get(pathlib.Path(region_path).name.removeprefix("final-"))
        if side_by_side_path is None:
            problem_lines.append(f"{pathlib.Path(region_path).name}: no side-by-side render of the same region to compare its routes with")
        else:
            problem_lines += [f"{pathlib.Path(region_path).name}: {problem_line}"
                              for problem_line in final_route_problems(region_manifests, list(read_objects(side_by_side_path)))]
    for problem_line in problem_lines:
        print(problem_line)
    return 1 if problem_lines else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

# One tunnel per region the chart deploys (deploy/chart/values-<region>.yaml), each forwarding to the
# Traefik that region's chart values select (ADR 598), so the chart and the tunnel name one origin;
# a region's pinned hostnames (extra_ingress) forward to the same origin.
#
# The origin is a Traefik, not the backend Service: Traefik terminates TLS with the origin-tls
# certificate, which is why the service is https and why origin_server_name must match it. With
# edge.origin localhost the origin is the legacy hostNetwork Traefik, which has no Service, so the
# legacy cloudflared shares its host network and reaches it on the loopback. With edge.origin
# service it is the traefik-edge Service, which both the legacy cloudflared (ClusterFirstWithHostNet)
# and cloudflared-edge resolve. The origin is one value per tunnel and cloudflared-edge renders as
# soon as the chart change merges, so a region's move to service is applied here from the pull
# request's tree before that pull request merges.
locals {
  chart_dir      = "${path.module}/../../deploy/chart"
  chart_defaults = yamldecode(file("${local.chart_dir}/values.yaml"))
  origin_services = {
    localhost = "https://localhost:443"
    service   = "https://traefik-edge.danteplanner.svc.cluster.local:443"
  }
  region_values = {
    for values_file in fileset(local.chart_dir, "values-*.yaml") :
    trimsuffix(trimprefix(values_file, "values-"), ".yaml") => yamldecode(file("${local.chart_dir}/${values_file}"))
  }
  # Only a region that sets no edge.origin takes the default: a values file that does not parse fails here.
  region_origins = {
    for region, values in local.region_values : region => try(values.edge.origin, local.chart_defaults.edge.origin)
  }
  regions = {
    for region, origin in local.region_origins : region => {
      origin_service = coalesce(var.compose_origin, local.origin_services[origin])
    }
  }
}

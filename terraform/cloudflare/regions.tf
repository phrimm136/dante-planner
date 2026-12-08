# One tunnel per region the chart deploys (deploy/chart/values-<region>.yaml), each forwarding to the
# traefik-edge Service that cloudflared-edge resolves in that region's cluster; a region's pinned
# hostnames (extra_ingress) forward to the same origin.
#
# The origin is a Traefik, not the backend Service: Traefik terminates TLS with the origin-tls
# certificate, which is why the service is https and why origin_server_name must match it.
locals {
  chart_dir    = "${path.module}/../../deploy/chart"
  edge_service = "https://traefik-edge.danteplanner.svc.cluster.local:443"
  regions = {
    for values_file in fileset(local.chart_dir, "values-*.yaml") :
    trimsuffix(trimprefix(values_file, "values-"), ".yaml") => {
      origin_service = coalesce(var.compose_origin, local.edge_service)
    }
  }
}

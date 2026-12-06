# One named tunnel per region, the only entry plane. The tunnel dials out from the cluster, so
# the fleet needs no public inbound for it.

resource "cloudflare_zero_trust_tunnel_cloudflared" "region" {
  for_each = local.regions

  account_id = var.account_id
  name       = "${var.name_prefix}-${each.key}"

  # tunnel_secret is omitted so Cloudflare mints it. Supplying one puts it in state twice (at the
  # generator and on this resource), and this provider offers no write-only argument to prevent it.

  # Remotely managed: the ingress rules below live in this state, and the pods carry only a
  # token. A locally-configured tunnel would put routing in a ConfigMap and split the source
  # of truth across two repos.
  config_src = "cloudflare"
}

resource "cloudflare_zero_trust_tunnel_cloudflared_config" "region" {
  for_each = local.regions

  account_id = var.account_id
  tunnel_id  = cloudflare_zero_trust_tunnel_cloudflared.region[each.key].id

  config = {
    ingress = concat(
      [
        {
          hostname = var.api_hostname
          service  = each.value.origin_service

          origin_request = {
            origin_server_name = var.origin_server_name
            ca_pool            = var.origin_ca_pool_path
            http_host_header   = var.api_hostname
          }
        },
      ],
      [
        for extra in lookup(var.extra_ingress, each.key, []) : {
          hostname = extra.hostname
          service  = each.value.origin_service

          origin_request = {
            origin_server_name = var.origin_server_name
            ca_pool            = var.origin_ca_pool_path
            http_host_header   = extra.hostname
          }
        }
      ],
      # cloudflared requires a final catch-all. Anything not matching a hostname above is
      # not ours to serve.
      [
        {
          service = "http_status:404"
        },
      ],
    )
  }
}

# The provider does not expose the token on the tunnel resource; it is served by its own data source.
data "cloudflare_zero_trust_tunnel_cloudflared_token" "region" {
  for_each = local.regions

  account_id = var.account_id
  tunnel_id  = cloudflare_zero_trust_tunnel_cloudflared.region[each.key].id
}

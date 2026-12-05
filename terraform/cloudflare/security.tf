resource "cloudflare_bot_management" "zone" {
  count = var.own_zone_security ? 1 : 0

  zone_id                         = var.zone_id
  fight_mode                      = false
  sbfm_definitely_automated       = "managed_challenge"
  sbfm_verified_bots              = "allow"
  sbfm_static_resource_protection = false
  enable_js                       = true
}

resource "cloudflare_ruleset" "zone_custom_firewall" {
  count = var.own_zone_security && length(var.bot_skip_hostnames) > 0 ? 1 : 0

  zone_id = var.zone_id
  name    = "${var.name_prefix} custom firewall"
  kind    = "zone"
  phase   = "http_request_firewall_custom"

  rules = [{
    description = "staging service-token requests skip Super Bot Fight Mode"
    action      = "skip"
    expression  = "(http.host in {${join(" ", [for host in sort(var.bot_skip_hostnames) : jsonencode(host)])}}) and len(http.request.headers[\"cf-access-client-id\"]) > 0"
    action_parameters = {
      phases = ["http_request_sbfm"]
    }
    logging = {
      enabled = true
    }
  }]
}

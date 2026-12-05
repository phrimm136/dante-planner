module "fleet" {
  source = "../modules/fleet"

  providers = {
    aws = aws
  }

  region                          = var.region
  name_prefix                     = var.name_prefix
  backend_ecr_account_id          = var.backend_ecr_account_id
  vpc_cidr                        = var.vpc_cidr
  availability_zones              = var.availability_zones
  public_subnet_cidrs             = var.public_subnet_cidrs
  ingress_allowed_cidrs           = local.ingress_allowed_cidrs
  redis_cross_region_cidr         = var.redis_cross_region_cidr
  enable_global_accelerator       = var.enable_global_accelerator
  instance_type                   = var.instance_type
  node_ami_id                     = jsondecode(file("${path.module}/../node-amis.json"))[var.region]
  ssh_key_name                    = var.ssh_key_name
  app_asg_min_size                = var.app_asg_min_size
  app_asg_desired_capacity        = var.app_asg_desired_capacity
  app_asg_max_size                = var.app_asg_max_size
  backend_image_repo              = var.backend_image_repo
  gitops_repo_url                 = var.gitops_repo_url
  gitops_target_revision          = var.gitops_target_revision
  argocd_version                  = var.argocd_version
  gateway_api_version             = var.gateway_api_version
  external_secrets_chart_version  = var.external_secrets_chart_version
  ecr_credential_provider_version = var.ecr_credential_provider_version
  alarm_sns_topic_arn             = var.alarm_sns_topic_arn
  etcd_snapshot_retention         = var.etcd_snapshot_retention
  tags                            = var.tags
  rds_vpc_id                      = data.terraform_remote_state.rds.outputs.rds_vpc_id

  node_generation = { cp = 1, data = 1, ingress = 1 }
}

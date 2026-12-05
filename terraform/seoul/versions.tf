terraform {
  # terraform init -backend-config=../backend.<account>.hcl
  backend "s3" {
    key                  = "seoul/terraform.tfstate"
    region               = "us-west-2"
    workspace_key_prefix = "env"
    encrypt              = true
    use_lockfile         = true
  }

  required_version = ">= 1.11"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.71"
    }
    random = {
      source  = "hashicorp/random"
      version = "~> 3.7"
    }
  }
}

# Seoul (second region). The fleet runs here.
provider "aws" {
  allowed_account_ids = [var.aws_account_id]
  region              = var.region
}

# The RDS (prod) region — us-west-2. Holds the accepter side of the cross-region
# Seoul-VPC <-> RDS-VPC peering, which cannot auto_accept (AWS requires the
# accepter to run in the peer's region). This is what keeps peering a single
# unattended apply instead of a console click.
provider "aws" {
  allowed_account_ids = [var.aws_account_id]
  alias               = "rds"
  region              = var.rds_region
}

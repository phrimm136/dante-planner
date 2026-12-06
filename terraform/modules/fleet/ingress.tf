# --- Ingress node (pet) -------------------------------------------------------
# Joins as a k3s agent labeled role=ingress. No workload of the chart is pinned
# here: the edge runs on the data node. Carries the public-443 ingress SG.
resource "aws_instance" "ingress" {
  ami                    = var.node_ami_id
  instance_type          = var.instance_type
  subnet_id              = aws_subnet.public[0].id
  vpc_security_group_ids = [aws_security_group.cluster.id, aws_security_group.ingress.id]
  iam_instance_profile   = aws_iam_instance_profile.ingress.name
  key_name               = var.ssh_key_name != "" ? var.ssh_key_name : null

  user_data = local.ingress_user_data

  metadata_options {
    http_tokens   = "required"
    http_endpoint = "enabled"
  }

  root_block_device {
    volume_type = "gp3"
    volume_size = 20
    encrypted   = true
  }

  tags = merge(var.tags, { Name = "${var.name_prefix}-${var.region_name_suffix}-ingress", Role = "ingress" })

  # A pet takes a new image or a new boot script only when its number in var.node_generation
  # changes, which replaces that one instance. Every AMI pin bump changes the image, so without
  # ignore_changes the apply of a bump replaces all three pets at once. A changed user_data is applied in place by stopping and starting the instance, and
  # cloud-init does not run it again on that boot, so the node would restart and keep its old setup.
  lifecycle {
    ignore_changes       = [ami, user_data]
    replace_triggered_by = [terraform_data.node_generation["ingress"]]
  }
}

locals {
  ingress_user_data = templatefile("${path.module}/user-data/agent.sh.tftpl", {
    region                = var.region
    k3s_version           = terraform_data.k3s_release.output
    token_param           = aws_ssm_parameter.k3s_token.name
    server_url            = "https://${aws_instance.cp.private_ip}:6443"
    node_label            = "role=ingress"
    set_nofile            = false
    cred_provider_version = var.ecr_credential_provider_version
    boot_lib              = file("${path.module}/user-data/boot-lib.sh")
  })
}


data "aws_iam_policy_document" "drift_assume" {
  statement {
    sid     = "GitHubActionsDriftOIDC"
    effect  = "Allow"
    actions = ["sts:AssumeRoleWithWebIdentity"]
    principals {
      type        = "Federated"
      identifiers = [local.github_oidc_provider_arn]
    }
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:aud"
      values   = ["sts.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:sub"
      values   = [var.drift_oidc_subject]
    }
  }
}

resource "aws_iam_role" "drift_plan" {
  name                 = "terraform-drift-plan"
  description          = "Plan-only identity for the scheduled terraform drift check. Read-only, with secret values, state and object writes, etcd snapshots and instance access denied."
  assume_role_policy   = data.aws_iam_policy_document.drift_assume.json
  max_session_duration = 3600
  tags                 = var.tags
}

resource "aws_iam_role_policy_attachment" "drift_plan_read_only" {
  role       = aws_iam_role.drift_plan.name
  policy_arn = "arn:aws:iam::aws:policy/ReadOnlyAccess"
}

data "aws_iam_policy_document" "drift_plan_deny" {
  statement {
    sid       = "DenySecretValues"
    effect    = "Deny"
    actions   = ["secretsmanager:GetSecretValue"]
    resources = ["*"]
  }

  statement {
    sid       = "DenyObjectWrites"
    effect    = "Deny"
    actions   = ["s3:PutObject", "s3:DeleteObject"]
    resources = ["*"]
  }

  statement {
    sid       = "DenyEtcdSnapshots"
    effect    = "Deny"
    actions   = ["s3:GetObject"]
    resources = ["arn:aws:s3:::${var.name_prefix}-*-etcd-snapshots-*/*"]
  }

  statement {
    sid       = "DenyInstanceAccess"
    effect    = "Deny"
    actions   = ["ssm:StartSession", "ssm:SendCommand", "ec2:GetConsoleOutput"]
    resources = ["*"]
  }
}

resource "aws_iam_role_policy" "drift_plan_deny" {
  name   = "terraform-drift-plan-deny"
  role   = aws_iam_role.drift_plan.id
  policy = data.aws_iam_policy_document.drift_plan_deny.json
}

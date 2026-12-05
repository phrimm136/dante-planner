# shellcheck shell=bash
# Values that must agree across scripts.

# Pinned by digest so a poisoned mysql:8.4.11 tag can't run with a live credential.
MYSQL_CLIENT_IMAGE="mysql:8.4.11@sha256:0f51e63e537a1f176423fa03ef559aabe6fa4372a53160a44bc7e75da7d15364"

RDS_OREGON_REGION="us-west-2"
RDS_OREGON_INSTANCE="danteplanner-mysql"
RDS_SEOUL_REGION="ap-northeast-2"
RDS_SEOUL_INSTANCE="danteplanner-mysql-seoul"
RDS_MASTER_USER="admin"

SECRET_RDS_MASTER_PASSWORD="danteplanner/rds/master-password"
SECRET_STAGING_E2E_ENDPOINTS="danteplanner/staging/e2e-endpoints"
SECRET_JWT_BUNDLE="danteplanner/jwt/material"
SECRET_GRAFANA_BUNDLE="danteplanner/grafana/cloud"
SECRET_MYSQLD_EXPORTER_BUNDLE="danteplanner/mysqld-exporter/dsn"
SECRET_RDS_READONLY_BUNDLE="danteplanner/rds/readonly"

AWS_SSO_SESSION="danteplanner"
AWS_APPLY_SSO_SESSION="${AWS_SSO_SESSION}-apply"

require_aws_session() {
  aws sts get-caller-identity --query Account --output text >/dev/null 2>&1 && return 0
  {
    echo "No live AWS session${AWS_PROFILE:+ for profile '$AWS_PROFILE'}."
    echo "From a workstation run this through .claude/skills/ops/bin/ops, which names the profile;"
    echo "  .claude/skills/ops/bin/ops doctor reports each profile's session."
    echo "Calling the script directly needs the profile named: AWS_PROFILE=prod $(basename "$0") ..."
    echo "  after: aws sso login --sso-session $AWS_SSO_SESSION"
  } >&2
  return 1
}

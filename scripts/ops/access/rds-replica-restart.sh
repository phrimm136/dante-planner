#!/usr/bin/env bash
set -euo pipefail
MODE=${1:?usage: rds-replica-restart.sh check|status|stop|start}
SITE=seoul
LOCAL_PORT=${RDS_TUNNEL_PORT:-3306}
OPS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=../lib/constants.sh
source "$OPS_DIR/../lib/constants.sh"
# shellcheck source=../lib/secrets.sh
source "$OPS_DIR/../lib/secrets.sh"
case "$MODE" in
  check|status|stop|start) ;;
  *) echo "mode must be check|status|stop|start" >&2; exit 2 ;;
esac
require_aws_session

if [ "$MODE" != check ] && ! "$OPS_DIR/rds-tunnel.sh" status "$SITE" >/dev/null 2>&1; then
  echo "no tunnel to the ${SITE} replica on 127.0.0.1:${LOCAL_PORT}; .claude/skills/ops/bin/ops replica restart opens it" >&2
  exit 1
fi

MYSQL_PWD=$(read_bundle us-west-2 "$SECRET_RDS_MASTER_PASSWORD")
[ -n "$MYSQL_PWD" ] || { echo "$SECRET_RDS_MASTER_PASSWORD is empty" >&2; exit 1; }
export MYSQL_PWD

run_client() {
  docker run --rm -i --network host -e MYSQL_PWD "$MYSQL_CLIENT_IMAGE" \
    mysql -h 127.0.0.1 -P "$LOCAL_PORT" -u "$RDS_MASTER_USER" --connect-timeout=5 "$@"
}

case "$MODE" in
  check) echo "read $SECRET_RDS_MASTER_PASSWORD" ;;
  status)
    read_only=$(run_client -N -B -e 'SELECT @@global.read_only')
    echo "@@global.read_only: ${read_only}"
    run_client -e 'SHOW REPLICA STATUS\G'
    ;;
  stop) run_client -e 'CALL mysql.rds_stop_replication' ;;
  start) run_client -e 'CALL mysql.rds_start_replication' ;;
esac

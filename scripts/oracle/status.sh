#!/usr/bin/env bash
# CafeQR status summary on Oracle Cloud VM.
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=_common.sh
source "${SCRIPT_DIR}/_common.sh"

require_oracle_stack
init_docker
cd "${APP_DIR}"

echo "=== ${ENV_LABEL} ==="
echo "  App dir: ${APP_DIR}"
echo "  Compose: ${COMPOSE_FILE}"
[ -n "${COMPOSE_PROJECT_NAME}" ] && echo "  Project: ${COMPOSE_PROJECT_NAME}"
echo "  CPU:     $(nproc) cores"
echo "  RAM:     $(free -h | awk '/Mem:/{print $3 "/" $2 " (free " $4 ")"}')"
echo "  Swap:    $(free -h | awk '/Swap:/{print $3 "/" $2}')"
echo "  Disk:    $(df -h / | awk 'NR==2{print $3 "/" $2 " (" $5 " used)"}')"
echo "  Uptime:  $(uptime -p)"

echo ""
echo "-- Compose Services --"
"${COMPOSE[@]}" ps

echo ""
echo "-- Container Resources --"
"${DOCKER[@]}" stats --no-stream --format "table {{.Name}}\t{{.CPUPerc}}\t{{.MemUsage}}\t{{.NetIO}}" 2>/dev/null || true

echo ""
echo "-- Recent Backend Errors --"
"${COMPOSE[@]}" logs --tail=50 "${DEFAULT_SERVICE}" 2>/dev/null | grep -iE "error|exception|fail" | tail -10 || echo "  None found."

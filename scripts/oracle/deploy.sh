#!/usr/bin/env bash
# Safe Oracle Cloud service recreation/deploy script for CafeQR Test.
# Usage:
#   ./deploy.sh                  # Recreate test-backend
#   ./deploy.sh whatsapp-gateway # Recreate whatsapp-gateway only
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=_common.sh
source "${SCRIPT_DIR}/_common.sh"

SERVICE="${1:-${DEFAULT_SERVICE}}"
WAIT_ATTEMPTS="${WAIT_ATTEMPTS:-90}"
WAIT_DELAY="${WAIT_DELAY:-5}"

wait_for_container() {
  local service="$1"
  local cid state health

  cid="$("${COMPOSE[@]}" ps -q "${service}" | head -n 1)"
  [ -n "${cid}" ] || die "No container ID found for service: ${service}"

  echo "-- Waiting for ${service} (${cid:0:12}) --"
  for i in $(seq 1 "${WAIT_ATTEMPTS}"); do
    state="$("${DOCKER[@]}" inspect --format='{{.State.Status}}' "${cid}" 2>/dev/null || echo "missing")"
    health="$("${DOCKER[@]}" inspect --format='{{if .State.Health}}{{.State.Health.Status}}{{else}}no-healthcheck{{end}}' "${cid}" 2>/dev/null || echo "missing")"

    if [ "${health}" = "healthy" ] || { [ "${health}" = "no-healthcheck" ] && [ "${state}" = "running" ]; }; then
      echo "  ${service}: ${health} (${state})"
      return 0
    fi

    echo "  attempt ${i}/${WAIT_ATTEMPTS}: state=${state} health=${health}"
    sleep "${WAIT_DELAY}"
  done

  "${DOCKER[@]}" logs --tail=120 "${cid}" >&2 || true
  die "${service} did not become ready within $((WAIT_ATTEMPTS * WAIT_DELAY))s."
}

require_oracle_stack
init_docker
cd "${APP_DIR}"

validate_compose_config

echo "-- Pulling ${SERVICE} image --"
"${COMPOSE[@]}" pull "${SERVICE}"

echo "-- Recreating ${SERVICE} (--no-deps; db/redis untouched) --"
"${COMPOSE[@]}" up -d --no-deps --force-recreate "${SERVICE}"

wait_for_container "${SERVICE}"
"${COMPOSE[@]}" ps "${SERVICE}"

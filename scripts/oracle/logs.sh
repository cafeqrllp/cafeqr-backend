#!/usr/bin/env bash
# View CafeQR Test service logs on Oracle Cloud VM.
# Usage:
#   ./logs.sh                   # Follow test-backend (last 100 lines)
#   ./logs.sh test-backend 200  # Follow test-backend (last 200 lines)
#   ./logs.sh all 50            # Follow all services
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=_common.sh
source "${SCRIPT_DIR}/_common.sh"

SERVICE="${1:-${DEFAULT_SERVICE}}"
LINES="${2:-100}"

require_oracle_stack
init_docker
cd "${APP_DIR}"

if [ "${SERVICE}" = "all" ]; then
  "${COMPOSE[@]}" logs --tail="${LINES}" -f
else
  "${COMPOSE[@]}" logs --tail="${LINES}" -f "${SERVICE}"
fi

#!/usr/bin/env bash
# Shared helpers for CafeQR Oracle Cloud operations scripts (auto-detects Test vs Production).

APP_DIR="${APP_DIR:-}"
COMPOSE_FILE="${COMPOSE_FILE:-}"
COMPOSE_PROJECT_NAME="${COMPOSE_PROJECT_NAME:-}"
DEFAULT_SERVICE="${DEFAULT_SERVICE:-}"
ENV_LABEL="${ENV_LABEL:-}"

die() {
  echo "ERROR: $*" >&2
  exit 1
}

detect_oracle_env() {
  if [ -z "${APP_DIR}" ]; then
    if [ -d "/home/ubuntu/cafeqr-production" ] && [ -f "/home/ubuntu/cafeqr-production/docker-compose.yml" ]; then
      APP_DIR="/home/ubuntu/cafeqr-production"
    else
      APP_DIR="/home/ubuntu"
    fi
  fi

  if [[ "${APP_DIR}" == *"cafeqr-production"* ]]; then
    ENV_LABEL="${ENV_LABEL:-CafeQR Production (Oracle Cloud VPS)}"
    COMPOSE_PROJECT_NAME="${COMPOSE_PROJECT_NAME:-cafeqr-production}"
    DEFAULT_SERVICE="${DEFAULT_SERVICE:-backend}"
  else
    ENV_LABEL="${ENV_LABEL:-CafeQR Test (Oracle Cloud VM)}"
    DEFAULT_SERVICE="${DEFAULT_SERVICE:-test-backend}"
  fi
}

resolve_compose_file() {
  if [ -n "${COMPOSE_FILE}" ]; then
    [ -f "${COMPOSE_FILE}" ] || die "Compose file not found: ${COMPOSE_FILE}"
    return
  fi

  local candidate
  for candidate in "docker-compose.yml" "compose.yaml" "docker-compose.prod.yml"; do
    if [ -f "${APP_DIR}/${candidate}" ]; then
      COMPOSE_FILE="${APP_DIR}/${candidate}"
      return
    fi
  done

  die "No compose file found in ${APP_DIR} (checked docker-compose.yml, compose.yaml, docker-compose.prod.yml)."
}

init_docker() {
  if docker info >/dev/null 2>&1; then
    DOCKER=(docker)
  elif sudo docker info >/dev/null 2>&1; then
    DOCKER=(sudo docker)
  else
    die "Cannot access Docker daemon (checked docker and sudo docker)."
  fi

  if "${DOCKER[@]}" compose version >/dev/null 2>&1; then
    COMPOSE=("${DOCKER[@]}" compose)
  elif command -v docker-compose >/dev/null 2>&1; then
    if [ "${DOCKER[0]}" = "sudo" ]; then
      COMPOSE=(sudo docker-compose)
    else
      COMPOSE=(docker-compose)
    fi
  else
    die "Neither 'docker compose' nor 'docker-compose' is installed."
  fi

  if [ -n "${COMPOSE_PROJECT_NAME}" ]; then
    COMPOSE+=(-p "${COMPOSE_PROJECT_NAME}")
  fi
  COMPOSE+=(-f "${COMPOSE_FILE}")
}

require_oracle_stack() {
  detect_oracle_env
  [ -d "${APP_DIR}" ] || die "App directory not found: ${APP_DIR}"
  resolve_compose_file

  if [[ "${APP_DIR}" == *"cafeqr-production"* ]]; then
    [ -f "${APP_DIR}/.env" ] || die "Missing ${APP_DIR}/.env"
    if [ -f "${APP_DIR}/cafeqr-backend/.env" ]; then
      echo "WARNING: Stray ${APP_DIR}/cafeqr-backend/.env detected; keeping project pinned to ${COMPOSE_PROJECT_NAME}." >&2
    fi
  fi
}

validate_compose_config() {
  local log_file
  log_file="$(mktemp)"

  echo "-- Validating Docker Compose (${COMPOSE_FILE}) --"
  if ! "${COMPOSE[@]}" config -q >"${log_file}" 2>&1; then
    sed -n '1,120p' "${log_file}" >&2
    rm -f "${log_file}"
    die "Docker Compose validation failed. Live containers were not modified."
  fi

  if grep -qi 'variable is not set' "${log_file}"; then
    grep -i 'variable is not set' "${log_file}" >&2 || true
    rm -f "${log_file}"
    die "Unset variable detected in .env. If a secret contains $, wrap it in single quotes."
  fi

  rm -f "${log_file}"
}

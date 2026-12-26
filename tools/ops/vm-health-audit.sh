#!/usr/bin/env bash
# Read-only health & capacity audit for the primary NexaChat Azure VM.
# Never reads, modifies, or prints any .env file or secret value.
set -euo pipefail

DISK_WARN_PCT="${DISK_WARN_PCT:-80}"
RAM_AVAIL_WARN_MIB="${RAM_AVAIL_WARN_MIB:-256}"
SWAP_USED_WARN_MIB="${SWAP_USED_WARN_MIB:-256}"
APP_CONTAINER="${APP_CONTAINER:-nexachat-app}"
CADDY_CONTAINER="${CADDY_CONTAINER:-nexachat-caddy}"
SINCE_WINDOW="${SINCE_WINDOW:-24h}"

usage() {
  cat <<'EOF'
Usage: vm-health-audit.sh [--self-test]

Runs read-only container, disk, memory/swap, Flyway, slow-query, and Caddy
diagnostics on the current host (designed to be piped over SSH to the VM).
EOF
}

evaluate_thresholds() {
  local disk_pct="$1"
  local ram_avail_mib="$2"
  local swap_used_mib="$3"
  local state="$4"
  local health="$5"
  local warnings=0

  if [ "$state" != "running" ] || [ "$health" != "healthy" ]; then
    echo "FAIL  container=$state/$health"
    return 1
  fi
  echo "PASS  container=$state/$health"

  if [ "$disk_pct" -ge "$DISK_WARN_PCT" ]; then
    echo "WARN  disk_used=${disk_pct}% (threshold ${DISK_WARN_PCT}%)"
    warnings=$((warnings + 1))
  else
    echo "PASS  disk_used=${disk_pct}%"
  fi

  if [ "$ram_avail_mib" -lt "$RAM_AVAIL_WARN_MIB" ]; then
    echo "WARN  ram_available=${ram_avail_mib}MiB (threshold >= ${RAM_AVAIL_WARN_MIB}MiB)"
    warnings=$((warnings + 1))
  else
    echo "PASS  ram_available=${ram_avail_mib}MiB"
  fi

  if [ "$swap_used_mib" -ge "$SWAP_USED_WARN_MIB" ]; then
    echo "WARN  swap_used=${swap_used_mib}MiB (threshold < ${SWAP_USED_WARN_MIB}MiB — consider upgrading VM to >= 2 GiB RAM)"
    warnings=$((warnings + 1))
  else
    echo "PASS  swap_used=${swap_used_mib}MiB"
  fi

  echo "SUMMARY warnings=$warnings"
  return 0
}

run_self_test() {
  local out
  out="$(evaluate_thresholds 22 400 100 running healthy)"
  grep -q 'SUMMARY warnings=0' <<<"$out"
  out="$(evaluate_thresholds 85 180 480 running healthy)"
  grep -q 'SUMMARY warnings=3' <<<"$out"
  if evaluate_thresholds 22 400 100 exited unhealthy >/dev/null; then
    echo "FAIL  expected non-zero exit for unhealthy container"
    return 1
  fi
  echo "PASS  vm-health-audit self-test"
}

if [ "${1:-}" = "--help" ] || [ "${1:-}" = "-h" ]; then
  usage
  exit 0
fi

if [ "${1:-}" = "--self-test" ]; then
  run_self_test
  exit 0
fi

echo "=== CONTAINERS ==="
docker ps --format "table {{.Names}}\t{{.Status}}\t{{.Image}}"
inspect_line="$(docker inspect -f '{{.State.Status}}|{{.State.Health.Status}}|{{.RestartCount}}' "$APP_CONTAINER")"
IFS='|' read -r app_state app_health app_restarts <<<"$inspect_line"
echo "app_inspect=$app_state|$app_health|restarts=$app_restarts"

disk_pct="$(df -P / | awk 'NR==2 {gsub("%","",$5); print $5}')"
ram_avail_mib="$(free -m | awk '/^Mem:/ {print $7}')"
swap_used_mib="$(free -m | awk '/^Swap:/ {print $3}')"

echo "=== THRESHOLDS ==="
evaluate_thresholds "$disk_pct" "$ram_avail_mib" "$swap_used_mib" "$app_state" "$app_health"

echo "=== FLYWAY ==="
docker logs "$APP_CONTAINER" 2>&1 | grep -iE 'Current version of schema|Successfully validated' | tail -n 5 || true

echo "=== SLOW QUERIES (${SINCE_WINDOW}) ==="
docker logs "$APP_CONTAINER" --since "$SINCE_WINDOW" 2>&1 \
  | grep 'Slow repository call' \
  | sed -E 's/.*"message":"([^"]+)".*/\1/' \
  | sed -E 's/ took [0-9]+ ms//' \
  | sort | uniq -c | sort -rn | head -n 15 || true

echo "=== CADDY ERRORS (${SINCE_WINDOW}) ==="
docker logs "$CADDY_CONTAINER" --since "$SINCE_WINDOW" 2>&1 \
  | grep -icE '"level":"(error|warn)"' || true

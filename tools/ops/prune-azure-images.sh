#!/usr/bin/env bash
# Safely prune old unused NexaChat Docker images on the Azure VM.
# Keeps:
#   - every image ID used by a currently running container
#   - nexachat-app:azure-prod
#   - the most recent KEEP_PRE (default 1) nexachat-app:pre-* rollback tags
# Removes only older nexachat-app:pre-*, older ghcr.io server sha-* tags, and
# unused postgres images. Never touches volumes, running containers, or .env.
set -euo pipefail

KEEP_PRE="${KEEP_PRE:-1}"
if ! [[ "$KEEP_PRE" =~ ^[0-9]+$ ]]; then
  echo "ERROR: KEEP_PRE must be a non-negative integer (got: $KEEP_PRE)" >&2
  exit 2
fi

echo "=== BEFORE ==="
df -h /
docker system df

# Build keep list of full image IDs (running containers + azure-prod + newest KEEP_PRE pre-* tags).
PRE_KEEP_TAGS=""
if [ "$KEEP_PRE" -gt 0 ]; then
  PRE_KEEP_TAGS="$(
    docker images --format '{{.CreatedAt}}|{{.Repository}}:{{.Tag}}' \
      | awk -F'|' '$2 ~ /^nexachat-app:pre-/ {print}' \
      | sort -r \
      | head -n "$KEEP_PRE" \
      | cut -d'|' -f2
  )"
fi

KEEP_IDS="$(
  {
    docker ps -q | xargs -r docker inspect --format '{{.Image}}'
    docker image inspect nexachat-app:azure-prod --format '{{.Id}}' 2>/dev/null || true
    for tag in $PRE_KEEP_TAGS; do
      docker image inspect "$tag" --format '{{.Id}}' 2>/dev/null || true
    done
  } | sort -u
)"

is_kept_id() {
  local id="$1"
  echo "$KEEP_IDS" | grep -Fxq "$id"
}

is_kept_pre_tag() {
  local tag="$1"
  [ -n "$PRE_KEEP_TAGS" ] && echo "$PRE_KEEP_TAGS" | grep -Fxq "$tag"
}

# 1. Remove older nexachat-app:pre-* tags not in PRE_KEEP_TAGS.
docker images --format '{{.Repository}}:{{.Tag}}' \
  | awk '$1 ~ /^nexachat-app:pre-/ {print $1}' \
  | while read -r ref; do
      if ! is_kept_pre_tag "$ref"; then
        docker rmi "$ref" || true
      fi
    done

# 2. Remove old ghcr.io server sha-* tags whose image ID is not in KEEP_IDS.
docker images --format '{{.Repository}}:{{.Tag}}' \
  | awk '$1 ~ /^ghcr\.io\/jasontm17\/nexachat_appj\/nexachat-server:sha-/ {print $1}' \
  | while read -r ref; do
      full_id="$(docker image inspect "$ref" --format '{{.Id}}' 2>/dev/null || true)"
      if [ -n "$full_id" ] && ! is_kept_id "$full_id"; then
        docker rmi "$ref" || true
      fi
    done

# 3. Remove unused postgres images (including untagged postgres:<none>).
docker images --format '{{.Repository}} {{.Tag}} {{.ID}}' \
  | awk '$1 == "postgres" {print $1":"$2, $3}' \
  | while read -r ref short_id; do
      full_id="$(docker image inspect "$short_id" --format '{{.Id}}' 2>/dev/null || true)"
      if [ -n "$full_id" ] && ! is_kept_id "$full_id"; then
        if [ "${ref##*:}" = "<none>" ]; then
          docker rmi "$short_id" || true
        else
          docker rmi "$ref" || true
        fi
      fi
    done

echo "=== AFTER ==="
df -h /
docker system df
docker images --format 'table {{.Repository}}\t{{.Tag}}\t{{.ID}}\t{{.Size}}\t{{.CreatedSince}}'

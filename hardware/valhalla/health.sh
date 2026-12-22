#!/usr/bin/env bash
# Restarts Valhalla when Docker marks it unhealthy: it can hang without exiting, and "restart: unless-stopped" only
# covers a container that exits. Runs every 5 minutes from cron (installed by setup.sh); says something only when it acts.
set -Eeuo pipefail
cd "$(dirname "$(readlink -f "$0")")"

id=$(docker compose ps -q valhalla)
[[ -n "$id" ]] || exit 0
read -r health started < <(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}} {{.State.StartedAt}}' "$id")
[[ "$health" == unhealthy ]] || exit 0
# a big graph takes a while to load, and update.sh watches a router it just started itself
(( $(date +%s) - $(date -d "$started" +%s) > 900 )) || exit 0
printf '%s  Valhalla is unhealthy, restarting it\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
docker restart "$id" >/dev/null

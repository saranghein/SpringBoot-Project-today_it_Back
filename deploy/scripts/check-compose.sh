#!/usr/bin/env bash
set -Eeuo pipefail
cd "$(dirname "$0")/../compose"

compose=(docker compose --env-file .env.example -f compose.yml)
validate() {
  "${compose[@]}" "$@" config --quiet
}
validate
validate -f compose.local.yml
validate -f compose.monitoring.yml
validate -f compose.worker.yml
validate -f compose.worker.yml -f compose.worker.local.yml
validate -f compose.worker.yml -f compose.monitoring.yml
validate -f compose.local.yml -f compose.worker.yml -f compose.worker.local.yml -f compose.monitoring.yml

base_services="$("${compose[@]}" config --services)"
worker_services="$("${compose[@]}" -f compose.worker.yml config --services)"
if grep -Fxq data-worker <<<"$base_services" || ! grep -Fxq data-worker <<<"$worker_services"; then
  echo "워커 Compose 서비스 구성을 확인하세요." >&2
  exit 1
fi
PLACE_SCHEDULE_ENABLED=true CULTURE_ENABLED=true DATA_WORKER_RESTART_POLICY=unless-stopped \
  validate -f compose.worker.yml

bash -n ../scripts/deploy-worker.sh
bash ../scripts/test-deploy-worker.sh

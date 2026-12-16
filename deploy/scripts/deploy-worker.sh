#!/usr/bin/env bash
set -Eeuo pipefail
umask 077

app_dir="${TODAYIT_APP_DIR:-/opt/todayit}"
cd "$app_dir/compose"
compose=(docker compose --env-file .env -f compose.yml -f compose.worker.yml)
failed_image_file="$app_dir/.failed-worker-image"
rollback_tag=todayit-data-worker:rollback

log() { printf '[worker] %s\n' "$*"; }

# .env를 셸 코드로 실행하지 않고 Compose가 해석한 배포 설정만 읽는다.
settings="$("${compose[@]}" config --environment |
  sed -nE '/^(DATA_WORKER_AUTO_DEPLOY|DATA_WORKER_IMAGE|PLACE_SCHEDULE_ENABLED|POSTGRES_DB_SCHEMA)=/p')"
setting() { sed -n "s/^$1=//p" <<<"$settings"; }

if [[ "$(setting DATA_WORKER_AUTO_DEPLOY)" != true || "$(setting PLACE_SCHEDULE_ENABLED)" != true ]]; then
  log "자동 배포 또는 정기 실행이 꺼져 있습니다."
  exit 0
fi
image="$(setting DATA_WORKER_IMAGE)"
schema="$(setting POSTGRES_DB_SCHEMA)"
schema="${schema:-todayit}"
if [[ -z "$image" || "$image" == *[[:space:]]* || "$image" == "$rollback_tag" ]]; then
  log "DATA_WORKER_IMAGE 설정을 확인하세요."
  exit 1
fi

exec 8>"$app_dir/.worker-deploy.lock"
flock -n 8 || exit 0
"${compose[@]}" config --quiet
config_hash_line="$("${compose[@]}" config --hash data-worker)"
read -r service config_hash <<<"$config_hash_line"
if [[ "$service" != data-worker || -z "$config_hash" ]]; then
  log "워커 Compose 설정 해시를 확인할 수 없습니다."
  exit 1
fi
"${compose[@]}" pull data-worker
candidate="$(docker image inspect --format '{{.Id}}' "$image")"
[[ -n "$candidate" ]] || exit 1
deployment="$candidate $config_hash"
failed_deployment=""
if [[ -f "$failed_image_file" ]]; then
  failed_deployment="$(<"$failed_image_file")"
fi
if [[ "$failed_deployment" == "$deployment" ]]; then
  log "이전 기동 실패와 같은 이미지 및 설정의 재배포를 보류합니다."
  exit 0
fi

# API 교체 중에는 배포하지 않는다. 이미지 다운로드는 공용 잠금 밖에서 끝낸다.
exec 9>"$app_dir/.deploy.lock"
flock -n 9 || exit 0
current="$("${compose[@]}" ps --all --quiet data-worker)"
previous=""
if [[ -n "$current" ]]; then
  current_info="$(docker inspect --format '{{.Image}} {{.State.Status}} {{index .Config.Labels "com.docker.compose.config-hash"}}' "$current")"
  read -r previous current_status current_hash <<<"$current_info"
  if [[ "$previous" == "$candidate" && "$current_status" == running && "$current_hash" == "$config_hash" ]]; then
    log "같은 이미지와 설정으로 실행 중인 워커를 유지합니다."
    exit 0
  fi
  # 같은 이미지로는 변경 전 설정을 복구할 수 없다.
  if [[ "$previous" == "$candidate" || "$failed_deployment" == "$previous $current_hash" ]]; then
    previous=""
  fi
fi
api="$("${compose[@]}" ps --quiet api)"
if [[ -z "$api" || "$(docker inspect --format '{{.State.Health.Status}}' "$api")" != healthy ]]; then
  log "API 상태 확인 후 다음 주기에 다시 시도합니다."
  exit 0
fi

# PlaceJobLock과 동일한 세션 잠금을 교체 및 롤백이 끝날 때까지 유지한다.
# psql 표준 입력을 닫으면 세션 종료와 함께 잠금이 해제된다.
coproc DB {
  "${compose[@]}" exec -T postgres sh -c '
    exec psql -X -qAt -v ON_ERROR_STOP=1 -v schema="$1" -U "$POSTGRES_USER" -d "$POSTGRES_DB"
  ' sh "$schema"
}
db_pid=$DB_PID
db_in=${DB[1]}
db_out=${DB[0]}
release_lock() {
  exec {db_in}>&-
  wait "$db_pid" || log "DB 잠금 세션이 종료됐습니다."
}
trap release_lock EXIT
cat >&"$db_in" <<'SQL'
SET statement_timeout = '10s';
SET idle_session_timeout = '11min';
SELECT CASE
  WHEN (SELECT count(DISTINCT version) FROM :"schema".flyway_schema_history
        WHERE version IN ('34','35','36') AND success) <> 3 THEN 'pending'
  WHEN pg_try_advisory_lock(748614921::bigint) THEN 'locked'
  ELSE 'busy' END;
SQL
read -r -t 20 result <&"$db_out"
case "$result" in
  pending) log "V34~V36 마이그레이션 적용을 기다립니다."; exit 0 ;;
  busy) log "장소 배치 실행 중이므로 배포를 연기합니다."; exit 0 ;;
  locked) ;;
  *) log "DB 잠금 상태를 확인할 수 없습니다."; exit 1 ;;
esac

# 웹 포트가 없는 워커는 새 컨테이너의 Spring 기동 로그와 재시작 횟수를 확인한다.
start_worker() {
  local ref="$1" expected="$2" id state
  kill -0 "$db_pid" || return 1
  DATA_WORKER_IMAGE="$ref" "${compose[@]}" up -d --no-deps --no-build --pull never \
    --force-recreate data-worker || return 1
  id="$(DATA_WORKER_IMAGE="$ref" "${compose[@]}" ps --quiet data-worker)" || return 1
  [[ -n "$id" ]] || return 1
  for _ in {1..40}; do
    state="$(docker inspect --format '{{.Image}} {{.State.Status}} {{.RestartCount}}' "$id")" || return 1
    [[ "$state" == "$expected running 0" ]] || return 1
    if docker logs --tail 300 "$id" 2>&1 | grep -F 'Started DataWorkerApplication in ' >/dev/null; then
      sleep 5
      [[ "$(docker inspect --format '{{.Image}} {{.State.Status}} {{.RestartCount}}' "$id")" == "$state" ]] && return 0
      return 1
    fi
    sleep 2
  done
  return 1
}

if [[ -n "$previous" ]]; then
  docker image tag "$previous" "$rollback_tag"
fi
kill -0 "$db_pid"
if start_worker "$image" "$candidate"; then
  rm -f "$failed_image_file"
  log "워커 기동을 확인했습니다. $candidate"
  exit 0
fi

log "워커 교체에 실패했습니다."
if [[ -n "$previous" ]]; then
  if start_worker "$rollback_tag" "$previous"; then
    log "이전 워커 이미지로 복구했습니다."
  else
    log "이전 워커 복구에도 실패했습니다. 수동 확인이 필요합니다."
    exit 1
  fi
else
  log "복구할 이전 이미지가 없어 워커를 중지합니다."
  "${compose[@]}" rm --stop --force data-worker
fi
printf '%s\n' "$deployment" >"$failed_image_file"
exit 1

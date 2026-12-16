#!/usr/bin/env bash
# Docker와 DB를 대체해 실제 서비스에 접근하지 않고 배포 분기를 검증한다.
set -Eeuo pipefail
script="$(cd "$(dirname "$0")" && pwd)/deploy-worker.sh"
test_root="$(mktemp -d)"
trap 'rm -rf "$test_root"' EXIT
export TODAYIT_APP_DIR="$test_root"
mkdir "$test_root/compose"
calls="$test_root/calls"
flock() { return 0; }
sleep() { :; }

docker() {
  case "$*" in
    *'config --environment')
      echo "DATA_WORKER_AUTO_DEPLOY=$enabled"
      echo "PLACE_SCHEDULE_ENABLED=true"
      echo "DATA_WORKER_IMAGE=test:dev" ;;
    *'config --quiet'|*'pull data-worker'|'image tag '* ) ;;
    *'config --hash data-worker') echo "data-worker ${desired_hash:-current}" ;;
    'image inspect '*) echo new ;;
    *'ps --all --quiet data-worker') if [[ -n "$previous_id" ]]; then echo existing; fi ;;
    'inspect --format {{.Image}} {{.State.Status}} {{index .Config.Labels "com.docker.compose.config-hash"}} existing')
      echo "$previous_id ${current_status:-running} ${current_hash:-current}" ;;
    *'ps --quiet api') echo api ;;
    *'State.Health.Status'* ) echo "${api_health:-healthy}" ;;
    *'rm --stop --force data-worker') echo cleanup >>"$calls" ;;
    *'exec -T postgres '*)
      while IFS= read -r line; do
        if [[ "$line" == *'pg_try_advisory_lock(748614921::bigint)'* ]]; then
          echo "$db_result"
        fi
      done ;;
    *'up -d '*)
      echo "$DATA_WORKER_IMAGE" >>"$calls" ;;
    *'ps --quiet data-worker')
      if [[ "$DATA_WORKER_IMAGE" == test:dev ]]; then echo new; else echo old; fi ;;
    *'RestartCount'* ) echo "${!#} running 0" ;;
    'logs '*)
      if [[ "${!#}" == old || "$ready" == true ]]; then echo 'Started DataWorkerApplication in 2 seconds'; fi ;;
    *) echo "예상하지 못한 Docker 명령 $*" >&2; return 1 ;;
  esac
}

check_deployment() {
  local enabled="$1" previous_id="$2" db_result="$3" ready="$4" expected_status="$5" expected_calls="$6"
  : >"$calls"
  set +e
  (source "$script")
  local status=$?
  set -e
  if [[ "$status" != "$expected_status" || "$(<"$calls")" != "$expected_calls" ]]; then
    echo "배포 검증 실패 $* (status=$status, calls=$(<"$calls"))" >&2
    exit 1
  fi
}

check_deployment false old locked true 0 ''
check_deployment true new locked true 0 ''
current_status=exited check_deployment true new locked true 0 'test:dev'
current_hash=stale check_deployment true new locked true 0 'test:dev'
current_hash=stale check_deployment true new busy true 0 ''
api_health=unhealthy check_deployment true old locked true 0 ''
check_deployment true old pending true 0 ''
check_deployment true old busy true 0 ''
check_deployment true '' locked false 1 $'test:dev\ncleanup'
rm -f "$test_root/.failed-worker-image"
check_deployment true old locked true 0 'test:dev'
check_deployment true old locked false 1 $'test:dev\ntodayit-data-worker:rollback'
check_deployment true old locked true 0 ''
desired_hash=corrected check_deployment true old locked true 0 'test:dev'
current_hash=stale check_deployment true new locked false 1 $'test:dev\ncleanup'
desired_hash=corrected check_deployment true '' locked true 0 'test:dev'

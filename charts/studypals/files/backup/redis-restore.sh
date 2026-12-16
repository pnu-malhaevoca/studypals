# Redis 복원 (#100): Redis 컨테이너 안의 /tmp/restore.rdb(백업 파일)로 본 서버의 데이터를 바꾼다.
# 차트가 쓰지 않는 손 절차용 스크립트다. 실행 방법은 차트 README "백업".
#   oc exec -i deploy/studyroom-redis -- bash -s < charts/studypals/files/backup/redis-restore.sh
# 백업 파일로 임시 서버(127.0.0.1:6380)를 띄우고, 본 서버가 잠깐 그 서버의 복제본이 되어 데이터를 통째로 받는다.
# 복제가 끝나면 본 서버가 받은 데이터로 AOF를 새로 쓴다. 다 쓰기 전에 재시작하면 예전 AOF를 읽으므로 끝날 때까지 기다린다.
# 복제하는 몇 초 동안 쓰기는 거부된다.
# 중간에 실패하면 본 서버를 다시 독립 서버로 돌린다. 복제가 끝나기 전이면 원래 데이터가 그대로 남는다.
set -euo pipefail
main() { REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli "$@"; }
backup_up() { [ "$(redis-cli -p 6380 ping 2>/dev/null)" = PONG ]; }
# 복제본은 받은 RDB를 다 읽은 뒤에야 master_link_status를 up으로 바꾼다.
synced() { [[ "$(main INFO replication)" == *master_link_status:up* ]]; }
# AOF 재작성은 동기화를 마치는 그 자리에서 예약된다. 동기화 뒤 둘 다 0이면 재작성까지 끝난 것이다.
aof_rewritten() {
  local info
  info=$(main INFO persistence)
  [[ "$info" == *aof_rewrite_in_progress:0* && "$info" == *aof_rewrite_scheduled:0* ]]
}
wait_until() {
  for _ in $(seq 60); do
    if "$1"; then return 0; fi
    sleep 1
  done
  echo "60초 안에 끝나지 않았다: $1 (임시 서버 로그 /tmp/restore.log, 본 서버 로그 oc logs deploy/studyroom-redis)" >&2
  return 1
}
cleanup() {
  main REPLICAOF NO ONE > /dev/null || true
  redis-cli -p 6380 SHUTDOWN NOSAVE > /dev/null 2>&1 || true
  rm -f /tmp/restore.rdb /tmp/restore.pid
}

test -s /tmp/restore.rdb
trap cleanup EXIT
redis-server --port 6380 --bind 127.0.0.1 --dir /tmp --dbfilename restore.rdb --appendonly no --save "" \
  --daemonize yes --pidfile /tmp/restore.pid --logfile /tmp/restore.log
wait_until backup_up
keys=$(redis-cli -p 6380 DBSIZE)
echo "백업 파일의 키: ${keys}개"
# 빈 파일로 본 서버를 통째로 덮지 않는다.
if [ "$keys" -eq 0 ]; then
  echo "백업 파일에 키가 없어 복원하지 않는다" >&2
  exit 1
fi
main REPLICAOF 127.0.0.1 6380 > /dev/null
wait_until synced
main REPLICAOF NO ONE > /dev/null
wait_until aof_rewritten
if [[ "$(main INFO persistence)" != *aof_last_bgrewrite_status:ok* ]]; then
  echo "AOF 재작성 실패: 데이터는 바뀌었지만 재시작하면 예전 AOF를 읽는다 (oc logs deploy/studyroom-redis)" >&2
  exit 1
fi
trap - EXIT
cleanup
# 성공하면 임시 서버 로그도 지운다. 실패하면 원인을 보도록 남긴다.
rm -f /tmp/restore.log
echo "복원 후 키: $(main DBSIZE)개 (AOF 재작성 완료)"

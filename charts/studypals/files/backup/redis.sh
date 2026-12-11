# Redis 백업 (#100): 복제 프로토콜로 RDB 스냅샷을 받고(redis-cli --rdb), redis-check-rdb로 검사한 뒤 이름을 붙인다.
# Redis는 AOF로 저장하지만 AOF 파일을 복사하려면 Redis PVC를 같은 노드에서 마운트하고 재작성을 멈춰야 해서 RDB로 받는다.
# 비밀번호는 REDISCLI_AUTH 환경변수로 받아 명령 인수에 남기지 않는다.
set -euo pipefail
cd /backup
# 지난번에 중간에 끊긴 스냅샷은 버린다. 완성된 스냅샷만 .tmp 없는 이름을 갖는다.
rm -f redis-*.rdb.tmp
name="redis-$(date -u +%Y%m%dT%H%M%SZ).rdb"
redis-cli -h "$REDIS_HOST" -p "$REDIS_PORT" --rdb "$name.tmp"
redis-check-rdb "$name.tmp"
mv "$name.tmp" "$name"
# 최근 BACKUP_KEEP개만 남긴다. 이름이 UTC 시각 순이라 역순 정렬하면 오래된 것이 뒤로 간다.
ls -1 redis-*.rdb | sort -r | tail -n "+$((BACKUP_KEEP + 1))" | while read -r old; do rm -f -- "$old"; done
ls -l redis-*.rdb

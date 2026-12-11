# PostgreSQL 백업 (#100): pg_dump custom 형식(압축)으로 받고, pg_restore가 읽을 수 있는지 확인한 뒤 이름을 붙인다.
# 접속 정보는 PGHOST · PGPORT · PGUSER · PGPASSWORD · PGDATABASE 환경변수로 받는다.
set -euo pipefail
cd /backup
# 지난번에 중간에 끊긴 덤프는 버린다. 완성된 덤프만 .tmp 없는 이름을 갖는다.
rm -f postgres-*.dump.tmp
name="postgres-$(date -u +%Y%m%dT%H%M%SZ).dump"
pg_dump --format=custom --file="$name.tmp"
pg_restore --list "$name.tmp" > /dev/null
mv "$name.tmp" "$name"
# 최근 BACKUP_KEEP개만 남긴다. 이름이 UTC 시각 순이라 역순 정렬하면 오래된 것이 뒤로 간다.
ls -1 postgres-*.dump | sort -r | tail -n "+$((BACKUP_KEEP + 1))" | while read -r old; do rm -f -- "$old"; done
ls -l postgres-*.dump

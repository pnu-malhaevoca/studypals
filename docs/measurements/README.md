# 측정 원본 기록

`PRD.md` 2.4절(Before)과 3장(After)에 적은 수치의 원본이다. 측정 당시 실행 결과를 그대로 옮겼다 (2026-12-09, M6는 2026-12-10, 채팅 비교 · 비전 폭증은 2026-12-17 KST). 요약은 [MEASUREMENTS.md](../MEASUREMENTS.md).
클러스터 주소 · 계정 · 세션 쿠키는 넣지 않았다. 로그의 `studyroom-web:8080`은 클러스터 안 Service 이름이다.

## before/ — 중간 과제 원본 스택 (`team1` 네임스페이스, 측정 후 삭제)

| 파일 | 측정 | 내용 |
| --- | --- | --- |
| `b2-n25.log` ~ `b2-n600.log` | B2 처리 한계 | 단계별(25 · 100 · 250 · 325 · 400 · 600명) k6 결과. 325명 통과, 400명부터 실패 |
| `b3-k6.log`, `b3-probe.log` | B3 부하 중 배포 | 230명 부하 중 `oc rollout restart`. probe는 1초마다 api · web 응답 코드 (유닉스 시각) |
| `b4-k6.log`, `b4-probe.log` | B4 파드 장애 | 230명 부하 중 api 파드 삭제. probe에서 약 12초 응답 없음 |

## after/ — 고도화 스택 (`team1-dev`, 관리자 대시보드 API로 실행)

| 파일 | 측정 | 내용 |
| --- | --- | --- |
| `m1-77.tsv` | M1 배포 리드타임 | #77 머지 후 15초마다 `/api/version` 커밋 · 파이프라인 상태 |
| `m2-k6.log`, `m2-timeline.tsv`, `m2-events.json` | M2 배포 빈도 | 230명 부하 중 [무작위]로 [배포] 반복. 이벤트 기록(건너뜀 포함) |
| `m3-k6.log`, `m3-timeline.tsv` | M3 · M4 (배포) 1차 | api 8개 상태에서 [배포] |
| `m3b-k6.log`, `m3b-timeline.tsv` | M3 · M4 (배포) 2차 | api 2개에서 시작 (PRD 표에 쓴 값) |
| `m4-k6.log`, `m4-timeline.tsv` | M4 (파드 장애) | 230명 부하 중 [방 죽이기] |
| `m5-k6.log`, `m5-timeline.tsv` | M5 피크 응답 | 650명 |
| `m6-timeline.tsv` | M6 복구 시간 1차 | 잘못된 코드(#84) 머지부터 알림 · 코드 revert(#86) · 복구까지 시각 (KST) |
| `m6b-timeline.tsv` | M6 복구 시간 2차 (PRD 표에 쓴 값) | 잘못된 이미지 태그(#89) 머지부터 알림 · 태그 revert(#91) · 복구까지 시각 (KST) |
| `flyway-timeline.tsv`, `flyway-k6.log`, `flyway-start.json`, `flyway-api-crash.log`, `flyway-pipeline.txt` | M6 보강: Flyway 마이그레이션 실패 (2026-12-17 KST, UTC 10:52~11:22) | 15초마다 기록(열: 시작부터 초, UTC 시각, 단계, api 준비/원하는 수, HPA, 응답 버전, 이미지 태그별 파드 `태그:Ready/전체:r재시작`, 하트비트 p95(ms), 5xx 비율(%), 접속자, 알림 상태, #138 파이프라인, dev DB `Flyway 이력 최대 버전,실패 기록 수,probe 표 여부`), k6 결과, 시작 상태, 뜨지 못한 파드의 Flyway 로그, #138 파이프라인 단계별 결과 |
| `chat-poll-*`, `chat-ws-*`, `chat-switch-*` | 채팅 폴링 vs 웹소켓 (2026-12-17 KST, UTC 12-16 21:10~21:35) | 각 `-timeline.tsv`(15초마다 서버 지표), `-k6.log`(k6 결과), `-start.json`(시작 시 api 파드 · HPA · 버전) |
| `chat-prom.json` | 채팅 비교의 구간별 서버 지표 | `chat-prom.py`가 Prometheus에서 읽은 카운터 증가분 · 힙 · CPU |
| `vision-timeline.tsv`, `vision-pods.tsv`, `vision-k6.log`, `vision-start.json` | 비전 폭증 vision HPA (S3-7, 2026-12-17 KST, UTC 09:14:56~09:26:42) | 15초마다 vision 파드 수 · HPA · CPU(부하가 끝난 뒤 1파드로 돌아올 때까지), 파드가 가장 많을 때 파드별 생성 · Ready 시각, k6 결과, 시작 상태 |
| `vision-prom.tsv` | 비전 폭증의 서버 지표 | `vision-prom.py`가 Prometheus에서 읽은 15초 간격 판정 처리량 · p95 · 메모리(RSS) · 파드별 처리량 |

`*-timeline.tsv` 열: 시작부터 초, UTC 시각, api 준비/원하는 수, HPA 현재(최소-최대), HPA CPU %, 서버 하트비트 p95(ms), 5xx 비율(%), (M2만) 배포 진행 여부. 채팅 비교(`chat-*`)는 여기에 전송 방식, 동시 접속자, 웹소켓 연결 수, 비정상 끊김(건/분)이 더해진다. 값이 없으면(Prometheus에 아직 샘플이 없는 시작 구간) `None`이다.
서버 하트비트 p95와 5xx 비율은 관리자 대시보드가 Prometheus에서 읽는 1분 값이다.
`vision-timeline.tsv`만 열이 다르다: 시작부터 초, UTC 시각, 단계(`load` 부하 중 · `after` 부하가 끝난 뒤), vision 준비/원하는 수, HPA 현재(최소-최대), HPA CPU %.

## scripts/ — 측정에 쓴 스크립트

| 파일 | 용도 |
| --- | --- |
| `students-b2.js` | B 측정용 k6 시나리오. 차트의 `files/k6/students.js`에 단계 태그(ramp · hold)와 임계값을 더한 사본 |
| `b2-job.sh`, `b2-stage.sh` | B2: 원본 스택 네임스페이스에 k6 Job을 띄워 단계별로 실행 |
| `b34.sh` | B3 · B4: 부하 중 1초 probe를 띄우고 재시작 · 삭제 |
| `m-run.sh` | M3 · M4 · M5: 관리자 API로 [접속 폭증]을 시작하고 정해진 시각에 [배포] 또는 [방 죽이기] |
| `m2-run.sh` | M2: [접속 폭증] 후 [무작위]([배포]만) |
| `flyway-run.sh` | M6 보강: [접속 폭증]을 걸고 정한 시각에 일부러 실패하는 마이그레이션 PR을 머지해, 15초마다 api 파드 · 응답 버전 · 알림 · 파이프라인 · dev DB 상태를 기록 (`gh` 로그인과 Prometheus port-forward도 필요) |
| `chat-run.sh` | 채팅 비교: 관리자 API로 전송 방식(폴링 · 웹소켓 · 전환)을 정하고 [채팅 폭증]을 시작해 15초마다 서버 지표를 기록 |
| `chat-prom.py` | 채팅 비교: 측정 구간의 서버 지표(웹소켓 메시지 · 바이트, 전달 건수, 힙, CPU, 하트비트 p95)를 Prometheus에서 읽음 (읽기 전용, `oc port-forward svc/studypals-prometheus`로 연결) |
| `vision-run.sh` | 비전 폭증: vision이 최소 파드 수일 때 관리자 API로 [비전 폭증]을 시작해 15초마다 파드 수 · HPA · CPU를 기록하고, 부하가 끝난 뒤 최소 파드 수로 돌아올 때까지 이어서 기록 |
| `vision-prom.py` | 비전 폭증: 측정 구간의 판정 처리량 · p95 · 메모리 · 파드별 처리량을 Prometheus에서 읽음 (읽기 전용, 연결은 `chat-prom.py`와 같음) |

실행하려면 `oc` 로그인, `ADMIN_URL`(관리자 화면이 있는 Route 주소)이 필요하다. 결과는 `OUT_DIR`(기본 현재 폴더)에 쓴다.

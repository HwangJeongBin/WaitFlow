# Slot Cache 포화 부하 측정 — 2026-10-15

## 목적

요청마다 1초씩 대기한 기존 측정은 처리량이 약 50 req/s로 제한돼 Redis Cache의
효과를 판단하기 어려웠다. 이번 실험은 think time을 제거해 같은 Slot을 연속 조회하고,
HTTP 성능과 PostgreSQL 조회 감소를 함께 확인한다.

## 조건

| 항목 | 값 |
| --- | --- |
| 측정 대상 Commit | `4e61706` + `READ_SLEEP_SECONDS` 실험 변경 |
| API | `GET /api/v1/slots/1` |
| VU / Duration | 20 / 15초 |
| Think time | 0초 |
| 반복 | 설정별 워밍업 1회 후 5회 |
| 비교 변수 | `WAITFLOW_SLOT_CACHE_ENABLED=false` / `true` |
| 고정 변수 | Atomic UPDATE ON, Notification MQ OFF |
| 배치 | 애플리케이션, PostgreSQL, Redis, k6를 같은 개발 장비에서 실행 |

각 측정 전에 PostgreSQL 통계를 초기화했고, 종료 후 `pg_stat_user_tables`의 `slots`
`seq_scan`과 `idx_scan`을 확인했다. Cache ON은 Redis DB를 비운 뒤 5초 동안 동일한
부하로 워밍업했다. 원본 k6 Summary는 [`results/`](results/)에 보관한다.

## 실행별 결과

| Cache | Run | 요청 수 | 처리량 | p50 | p95 | p99 | 최대 | Slot seq/index scan | 오류율 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| OFF | 1 | 2,954 | 194.18 req/s | 93.70ms | 162.31ms | 207.50ms | 487.12ms | 0 / 2,888 | 0% |
| OFF | 2 | 3,079 | 202.86 req/s | 89.04ms | 158.58ms | 197.38ms | 628.43ms | 0 / 3,047 | 0% |
| OFF | 3 | 4,096 | 271.25 req/s | 66.41ms | 127.75ms | 165.43ms | 234.47ms | 0 / 4,003 | 0% |
| OFF | 4 | 6,734 | 447.42 req/s | 41.20ms | 71.16ms | 98.39ms | 175.39ms | 0 / 6,510 | 0% |
| OFF | 5 | 5,491 | 364.55 req/s | 51.66ms | 82.17ms | 101.65ms | 182.43ms | 0 / 5,632 | 0% |
| ON | 1 | 4,261 | 282.45 req/s | 65.67ms | 107.50ms | 149.75ms | 310.82ms | 0 / 0 | 0% |
| ON | 2 | 4,100 | 271.64 req/s | 66.16ms | 127.19ms | 171.74ms | 283.02ms | 0 / 0 | 0% |
| ON | 3 | 4,237 | 280.29 req/s | 61.98ms | 132.55ms | 193.36ms | 360.29ms | 0 / 0 | 0% |
| ON | 4 | 3,127 | 207.35 req/s | 59.56ms | 337.97ms | 617.77ms | 1,272.51ms | 0 / 0 | 0% |
| ON | 5 | 2,024 | 133.98 req/s | 112.09ms | 329.30ms | 753.20ms | 1,485.81ms | 0 / 0 | 0% |

PostgreSQL 통계는 backend별 flush 시점의 영향을 받아 Cache OFF의 scan 수와 HTTP 요청
수가 정확히 일치하지 않는다. 따라서 scan 수는 정밀한 요청별 비율보다 DB 접근 유무와
규모를 확인하는 지표로 사용한다.

## 5회 Median

| Cache | 처리량 | p50 | p95 | p99 | Slot index scan |
| --- | ---: | ---: | ---: | ---: | ---: |
| OFF | 271.25 req/s | 66.41ms | 127.75ms | 165.43ms | 4,003 |
| ON | 271.64 req/s | 65.67ms | 132.55ms | 193.36ms | 0 |

Cache ON은 OFF 대비 처리량이 약 0.1% 높고 p50이 약 1.1% 낮아 사실상 같은 수준이다.
반면 p95는 약 3.8%, p99는 약 16.9% 높았다. 따라서 이 로컬 환경에서는 Cache ON이
항상 더 느리다고 할 수 없지만, 응답시간이나 최대 처리량을 개선했다는 근거도 없다.

명확한 효과는 PostgreSQL 조회 제거다. Cache OFF에서는 실행당 수천 번의 Slot 인덱스
조회가 발생했고 Cache ON에서는 5회 모두 0회였다. 현재 Cache의 가치는 단일 개발 장비의
응답속도 향상보다 DB 부하 격리와 반복 SQL 제거에 있다.

## 한계와 다음 검증

- 두 설정을 순차 실행했고 run 간 편차가 커서 작은 HTTP 차이는 유의미하지 않다.
- 애플리케이션과 두 저장소가 같은 호스트에 있어 운영 환경의 네트워크 지연을 반영하지
  못한다.
- Cache hit에도 HTTP 처리, JSON 역직렬화, Redis round trip과 read-only Transaction
  경계가 남는다.
- 후속 실험은 독립 부하 발생기와 원격 PostgreSQL 조건에서 설정 순서를 교차하고,
  Hikari active connection, DB CPU, Redis latency, JVM GC pause를 함께 수집해야 한다.

Cache hit의 DB Connection 사용 여부와 Cache 내부 지연을 분리한 후속 진단은
[`SLOT_CACHE_CONNECTION_ANALYSIS_2026-10-15.md`](SLOT_CACHE_CONNECTION_ANALYSIS_2026-10-15.md)에
기록한다.


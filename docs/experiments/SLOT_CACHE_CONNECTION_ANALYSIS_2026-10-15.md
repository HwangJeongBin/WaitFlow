# Slot Cache DB Connection 분석 — 2026-10-15

## 질문

`SlotService`에는 class-level `@Transactional(readOnly = true)`가 있다. Redis Cache가
적중해 Repository를 호출하지 않더라도 이 경계 때문에 PostgreSQL Connection과 실제
트랜잭션을 요청마다 사용하는지 확인한다.

## 조건

| 항목 | 값 |
| --- | --- |
| 측정 대상 Commit | `07ebbfe` |
| API | `GET /api/v1/slots/1` |
| VU / Duration | 20 / 5초 |
| Think time | 0초 |
| 반복 | 설정별 워밍업 후 3회 |
| 비교 변수 | `WAITFLOW_SLOT_CACHE_ENABLED=true` / `false` |
| DB 지표 | 실행 전후 `pg_stat_database.xact_commit` 차이 |

Cache ON은 측정 전에 Redis를 비우고 동일 API로 Cache를 채웠다. Cache OFF도 측정과
같은 부하로 워밍업한 뒤 결과를 수집했다. 원본 k6 Summary는
[`results/`](results/)에 보관한다.

## 실행별 결과

| Cache | Run | 요청 수 | 처리량 | p50 | p95 | p99 | `xact_commit` 증가 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| ON | 1 | 3,565 | 703.09 req/s | 22.99ms | 56.91ms | 97.24ms | 4 |
| ON | 2 | 3,486 | 693.67 req/s | 27.12ms | 44.00ms | 56.49ms | 4 |
| ON | 3 | 4,976 | 986.26 req/s | 18.76ms | 29.52ms | 36.09ms | 4 |
| OFF | 1 | 3,269 | 649.56 req/s | 27.90ms | 49.63ms | 61.57ms | 3,351 |
| OFF | 2 | 3,393 | 672.66 req/s | 27.76ms | 42.07ms | 57.14ms | 3,383 |
| OFF | 3 | 3,343 | 662.41 req/s | 28.14ms | 44.67ms | 52.50ms | 3,293 |

PostgreSQL 통계는 backend별 flush 시점과 측정용 `psql` 연결의 영향을 받으므로 요청
수와 정확히 일치하지 않는다. 하지만 ON은 요청이 수천 건이어도 고정적인 측정 제어
오버헤드 4건만 증가했고, OFF는 요청 수와 같은 규모로 증가해 차이가 명확하다.

## Median

| Cache | 처리량 | p50 | p95 | p99 | `xact_commit` 증가 |
| --- | ---: | ---: | ---: | ---: | ---: |
| ON | 703.09 req/s | 22.99ms | 44.00ms | 56.49ms | 4 |
| OFF | 662.41 req/s | 27.90ms | 44.67ms | 57.14ms | 3,351 |

이번 짧은 진단 실행에서는 Cache ON 처리량이 약 6.1% 높고 p50은 약 17.6% 낮았지만,
p95와 p99는 사실상 같은 수준이다. 실행별 편차가 있으므로 이 HTTP 차이를 일반화하지
않는다.

Cache ON의 Micrometer 누적값은 hit 12,066건, 평균 약 8.27ms, 최대 151.53ms였다.
Histogram에서 95% 지점은 16.78ms 이하 bucket에 위치했다. HTTP 지연의 상당 부분은
Redis 호출 밖의 Servlet·직렬화·네트워크 구간에서도 발생한다.

## 결론

Spring의 read-only 트랜잭션 경계는 Cache hit 경로에 논리적으로 적용되지만, Hibernate가
Repository를 사용하지 않으면 DB Connection을 지연 획득하므로 실제 PostgreSQL
트랜잭션은 열리지 않는다. 따라서 Cache hit를 Transaction 밖으로 옮기기 위한 별도
Service 분리는 현재 측정으로 정당화되지 않는다.

이 결과는 기존 포화 부하 결론과 모순되지 않는다. 장시간 로컬 실행의 tail latency는
run 순서와 호스트 상태에 크게 흔들렸고, Cache의 일관된 효과는 DB query와 transaction
부하 제거다. 운영 판단에서는 Cache hit ratio, Cache get p95, Hikari active connection을
함께 관찰한다.


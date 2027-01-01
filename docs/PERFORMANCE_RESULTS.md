# WaitFlow 검증 및 성능 결과

## 목적

WaitFlow에서 발견한 문제, 적용한 해결책, 재측정 결과를 한 문서에서 확인할 수 있도록
핵심 실험을 요약한다. 상세 실행 조건과 원본 결과는 각 링크의 실험 문서에 보존한다.
모든 수치는 로컬 개발 장비에서 측정한 결과이며 운영 환경의 성능 보장이 아니다.

## 1. 동시 예약 정합성

capacity가 1인 동일 Slot에 서로 다른 사용자 100명이 동시에 예약을 요청했다.

| 전략 | 생성 | 충돌 | 활성 예약 | `reserved_count` | 정합성 |
| --- | ---: | ---: | ---: | ---: | --- |
| Baseline | 10 | 90 | 10 | 1 | 위반 |
| Pessimistic Lock | 1 | 99 | 1 | 1 | 유지 |
| Optimistic Lock + Retry | 1 | 99 | 1 | 1 | 유지 |
| Atomic Conditional UPDATE | 1 | 99 | 1 | 1 | 유지 |

Baseline은 활성 예약 수와 Slot count가 불일치하는 Race Condition을 재현했다. 일반
실행은 가장 작은 복잡도로 조건 판정과 증가를 하나의 SQL에서 처리하는 Atomic
Conditional UPDATE를 기본값으로 사용한다.

- 결정: [ADR 001](decisions/001-default-reservation-concurrency-strategy.md)
- 재현: [Baseline Race Condition](experiments/BASELINE_RACE_CONDITION.md)
- 비교: [Pessimistic](experiments/PESSIMISTIC_LOCK.md),
  [Optimistic](experiments/OPTIMISTIC_LOCK.md), [Atomic](experiments/ATOMIC_UPDATE.md)

## 2. 운영 Waitlist Query

기존 운영 로직은 Slot 지정 대기와 조건 대기를 `OR`로 조회해 데이터 증가 시
`Seq Scan + Sort`가 발생했다. 두 Query를 분리하고 각각 100행으로 제한한 뒤
애플리케이션에서 FIFO로 병합했다.

| Waitlist 행 수 | 기존 OR Query | 분리 Query 합계 | 실행 계획 변화 | 개선 배수 |
| ---: | ---: | ---: | --- | ---: |
| 1,000 | 0.608ms | 0.269ms | Seq Scan + Sort → Index Scan | 약 2.3배 |
| 100,000 | 44.154ms | 0.311ms | Seq Scan + Sort → Index Scan | 약 142.0배 |
| 1,000,000 | 238.809ms | 0.329ms | Seq Scan + Sort → Index Scan | 약 725.9배 |

100만 행에서도 Slot 지정 Query와 조건 Query가 각각 전용 Index를 사용했고 별도 Sort가
발생하지 않았다. 상세 데이터 분포와 Query Plan은
[운영 Query 실험](experiments/OPERATIONAL_WAITLIST_QUERY.md)에 기록한다.

## 3. Redis Slot Cache

### 사용자 think time 포함

50 VU, 30초, 요청 후 1초 대기 조건을 설정별 5회 반복했다.

| Cache | 처리량 Median | p50 | p95 | p99 |
| --- | ---: | ---: | ---: | ---: |
| OFF | 45.91 req/s | 47.38ms | 215.79ms | 374.28ms |
| ON | 46.02 req/s | 37.55ms | 246.52ms | 400.65ms |

think time이 처리량을 약 50 req/s로 제한해 Cache의 최대 처리량 효과를 판단할 수
없었다. Cache ON은 p50을 낮췄지만 tail latency 개선 근거는 없었다.

### Think time 없는 포화 부하

20 VU, 15초 조건을 설정별 5회 반복했다.

| Cache | 처리량 Median | p50 | p95 | p99 | Slot index scan Median |
| --- | ---: | ---: | ---: | ---: | ---: |
| OFF | 271.25 req/s | 66.41ms | 127.75ms | 165.43ms | 4,003 |
| ON | 271.64 req/s | 65.67ms | 132.55ms | 193.36ms | 0 |

로컬 HTTP 성능은 사실상 같은 수준이지만 Cache는 반복 PostgreSQL 조회를 제거했다.
추가 진단에서는 Cache hit 수천 건 동안 PostgreSQL commit 증가가 측정 제어 오버헤드
4건에 그쳐, read-only Service 경계도 hit마다 DB Connection을 획득하지 않음을
확인했다.

### 조회와 예약 혼합 부하

예약을 초당 20건으로 고정하고 조회를 초당 100/300/600건으로 바꿔 끔/켬 5쌍씩 쟀다. 측정 전에 정한
기준(5쌍 중 4쌍 이상에서 예약 p95가 20% 넘게 감소)을 넘은 조회량은 없어 **효용 없음**으로 판정했다.
600건에서 Cache를 켠 5회 중 4회는 목표 부하에 못 미쳤다. 조건과 전체 회차는
[혼합 부하 측정](experiments/SLOT_CACHE_MIXED_LOAD.md)에 있다.

- 반복 결과: [k6 5회 측정](experiments/K6_REPEATED_RESULTS_2026-10-15.md)
- 포화 부하: [Cache 포화 부하](experiments/SLOT_CACHE_SATURATION_2026-10-15.md)
- Connection 진단:
  [Cache DB Connection 분석](experiments/SLOT_CACHE_CONNECTION_ANALYSIS_2026-10-15.md)

## 4. 취소 슬롯 예약 Spike

capacity 1인 Slot에 서로 다른 사용자 100명이 동시에 예약을 요청하는 시나리오를
5회 반복했다.

| 항목 | 5회 결과 / Median |
| --- | ---: |
| 성공 | 매 실행 1건 |
| 예상된 `409 Conflict` | 매 실행 99건 |
| 예상 외 응답 | 0건 |
| 예약 p50 | 104.67ms |
| 예약 p95 | 149.10ms |
| 예약 p99 | 161.29ms |

5회 모두 `reserved_count=1`, 활성 예약 1건으로 두 정합성 조건을 유지했다. 상세 실행별
결과는 [k6 반복 측정](experiments/K6_REPEATED_RESULTS_2026-10-15.md)에 기록한다.

## 5. 장애와 전달 보장

| 장애 또는 경계 | 검증 결과 |
| --- | --- |
| Redis 중단 | Slot 조회는 DB fallback, 예약·취소 정합성 유지 |
| Redis 중단 중 Hold 생성 | fail-closed, `503 HOLD_SERVICE_UNAVAILABLE` |
| RabbitMQ 중단 | 취소는 `204`, Outbox는 `PENDING`으로 보존 |
| 중복 메시지 | 최초 처리만 `NOTIFIED`, 시각·Metric 중복 변경 없음 |
| Hold TTL/확정 경쟁 | 예약 0건 또는 1건, Slot count와 항상 일치 |
| Backend 2대 중 1대 강제 종료 | 로그인 유지, 초과 예약 0건, 처리 중이던 요청 0~6건 실패, 알림 중복 최대 4건 |
| Backend 2대 중 1대 정상 종료 | 실패 0건 |

직접 MQ 발행에서 재현한 dual-write 유실 구간은 Transactional Outbox로 제거했다.
전달 의미는 at-least-once이며 Consumer가 상태 기반 멱등성을 보장한다.

Outbox 발행을 DB Transaction 밖으로 옮긴 뒤 같은 조건으로 다시 측정했다(5회 중앙값).

| 항목 | 수정 전 | 수정 후 |
| --- | ---: | ---: |
| 100건 묶음의 Transaction 유지, 브로커 지연 500ms | 50,448ms | 10.1ms |
| 1,000건 발행 완료, 브로커 지연 500ms | 514,400ms | 14,954ms |
| 60초 중단 뒤 1,000건 알림 처리 완료 | 32,184ms | 28,862ms |
| 확인 유실 시 두 번 발행된 이벤트(10건 중) | 1건 | 10건 |

유실과 업무 결과 중복은 전후 모두 0건이다. 늘어난 중복 발행은 Inbox가 건너뛰었다.

- [장애 및 경계 테스트](FAILURE_TESTS.md)
- [Backend 2대 전후 측정](experiments/BACKEND_HA.md)
- [Transactional Outbox](TRANSACTIONAL_OUTBOX.md)
- [Outbox 발행 분리 전후 측정](experiments/OUTBOX_CLAIM_PUBLISH.md)
- [ADR 003](decisions/003-vacancy-notification-delivery.md)

## 6. 자동 검증 범위

2026-12-27 `master`(`a609a9a`)의 CI에서 Backend 회귀 테스트 280개가 통과했다(2026-11-07에는 131개).
수동 성능 실험은 일반 회귀와 분리하며, Docker와 Testcontainers를 사용해 필요한 인프라를 격리한다.

- 도메인 규칙과 API Integration
- 핵심 예약·취소·알림·재예약 E2E
- Redis/RabbitMQ 실제 중단
- Outbox retry와 중복 Consumer
- Delivery 원자 생성, Lease claim/recovery, Webhook retry/최종 실패
- RabbitMQ 수신부터 실제 HTTP Webhook 호출까지의 E2E
- Flyway 기존 V5 Schema와 신규 Database의 V12 전환 및 예약 수 불변식 보정
- Prometheus Delivery Metric과 Actuator Endpoint
- Cache hit/miss/fallback Metric
- Hold TTL과 확정 경쟁
- 데모 일정 14일 보충과 중복 방지

## 해석 원칙과 남은 한계

- 단일 최고값이 아니라 같은 조건의 반복 Median을 대표값으로 사용한다.
- 통제 조건이 깨진 실행은 삭제하지 않고 무효 사유와 원본을 보존한다.
- Query 실험은 절대 시간보다 실행 계획 변화에 의미를 둔다.
- 로컬 단일 호스트 결과이므로 원격 DB/Redis 네트워크와 운영 트래픽을 반영하지 않는다.
- 독립 부하 발생기와 운영 유사 인프라에서 JVM GC, DB CPU, Redis latency를 함께
  수집하는 검증은 배포 환경이 정해진 뒤 수행한다.

재현 규칙은 [성능 실험 프로토콜](experiments/EXPERIMENT_PROTOCOL.md), 원본 k6 JSON은
[`experiments/results/`](experiments/results/)에서 확인할 수 있다.


# k6 Spike Traffic

## 목적

평상시 Slot 조회 트래픽과 취소 슬롯 알림 직후 동일 Slot에 집중되는 예약 요청을
재현한다. 같은 시나리오로 예약 동시성 전략과 Redis Cache 적용 전후를 비교한다.

## 시나리오

`spike-traffic.js`는 다음 세 구간을 실행한다.

1. Phase A: 50 VU까지 증가해 Slot 조회를 유지한다.
2. Phase B: 시작 15초 후 100 VU가 3초 이내 동일 Slot에 각 1회 예약한다.
3. Phase C: Slot 조회를 10 VU까지 낮춘 뒤 0 VU로 종료한다.

`K6_SPIKE_VUS`는 1~500 범위에서 변경할 수 있다. 예약 사용자는 1000번부터 각 요청에
고유하게 할당된다.

## 사전 준비

PostgreSQL과 Redis를 시작하고 애플리케이션을 별도 터미널에서 실행한다.

```shell
docker compose up -d postgres redis
docker compose exec postgres psql -U waitflow -d waitflow -f /load-tests/prepare-spike.sql
docker compose exec redis redis-cli DEL slot:1
```

예약 부하 시험의 사용자도 로그인해야 한다. Backend를 `WAITFLOW_DEMO_USER_PASSWORD`와 함께 먼저
실행한 뒤 위 SQL을 실행하고, k6에도 같은 값을 전달한다. 설정 방법은
[사용자 로그인](../USER_LOGIN.md#데모-계정)에 있다. 로그인은 `setup`에서 끝내므로 예약 요청의
응답 시간에는 포함되지 않는다.

일반 실행에서는 원자적 조건부 UPDATE가 기본적으로 활성화된다.

```text
WAITFLOW_ATOMIC_UPDATE_ENABLED=true
```

## Slot 조회 Cache 비교

애플리케이션의 `WAITFLOW_SLOT_CACHE_ENABLED`를 `false`, `true`로 각각 설정해
재시작하고 동일한 명령을 실행한다.

```shell
docker compose --profile load-test run --rm k6 run /scripts/slot-read.js
```

기본값은 50 VU, 30초이며 `K6_READ_VUS`, `K6_READ_DURATION`으로 변경할 수 있다.
요청 간 대기시간은 `K6_READ_SLEEP_SECONDS`로 조정하며 기본값은 1초다. 처리량 한계를
확인하는 별도 실험에서는 0으로 설정할 수 있다.

## Spike 실행

```shell
docker compose --profile load-test run --rm k6 run /scripts/spike-traffic.js
```

예를 들어 500 VU로 실행하려면 다음처럼 Compose 환경변수를 지정한다.

```text
K6_SPIKE_VUS=500
```

Baseline의 Race Condition을 관찰할 때만 애플리케이션을
`WAITFLOW_ATOMIC_UPDATE_ENABLED=false`로 재시작하고,
`K6_EXPECT_SINGLE_WINNER=false`로 설정한다. 정합성 전략을 사용하는 일반 실행에서는
두 값의 기본값을 유지해 성공 예약이 정확히 1개인지 k6 threshold로 검증한다.

## 사후 정합성 확인

```shell
docker compose exec postgres psql -U waitflow -d waitflow -f /load-tests/verify-spike.sql
```

다음 조건이 모두 참이어야 한다.

- `reserved_count <= capacity`
- `reserved_count = active_reservations`
- capacity 1인 기본 Slot에서는 `reserved_count = 1`

## 기록 항목

k6 기본 Summary와 Custom Counter에서 다음 값을 기록한다.

- 조회 및 예약 TPS
- `http_req_duration` p50, p95, p99
- `successful_reservations`
- `reservation_conflicts`
- `unexpected_reservation_responses`
- HTTP Error Rate
- 사후 `reserved_count`와 활성 Reservation 수

## 2026-10-14 로컬 측정 결과

Windows Docker Desktop에서 PostgreSQL 17, Redis 7, 애플리케이션을 한 호스트에
실행해 각 조건을 한 번씩 측정했다. 결과는 절대 성능 기준이 아니라 설정 간 동작과
정합성을 확인하는 초기 비교값이다.

### Slot 조회

50 VU가 각 요청 후 1초씩 대기하며 30초 동안 `GET /api/v1/slots/1`을 호출했다.
각 실행 전에 애플리케이션을 해당 설정으로 재시작했고, setup 요청으로 캐시를
워밍업했다. Cache ON 실행 후 Redis의 `slot:1` 키가 존재하는 것도 확인했다.

| Cache | 요청 수 | 처리량 | p50 | p95 | p99 | 오류율 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| OFF | 1,435 | 45.47 req/s | 43.55 ms | 165.27 ms | 237.82 ms | 0% |
| ON | 1,421 | 43.03 req/s | 41.35 ms | 168.52 ms | 293.70 ms | 0% |

이번 단일 로컬 실행에서는 Redis Cache가 p50을 소폭 낮췄지만 처리량과 tail latency를
개선하지 못했다. PostgreSQL과 Redis가 모두 로컬에 있고, 1초 think time 때문에 최대
처리량이 약 50 req/s로 제한된 조건이다. 따라서 Cache 효과를 일반화하려면 원격 DB
지연을 포함한 환경에서 think time을 제거하고 여러 번 반복 측정해야 한다.

### 동일 Slot 예약 Spike

capacity가 1인 Slot에 서로 다른 사용자 100명이 동시에 한 번씩 예약했다. 조회
트래픽도 함께 유지했으며 HTTP 201과 예상된 409는 성공 응답으로 집계했다.

| 전략 | 요청 | Spike 완료 | 추정 Burst TPS | 성공 | 409 | 예약 p50 | p95 | p99 | HTTP 오류 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Baseline | 100 | 2.2 s | 약 45.5 req/s | 10 | 90 | 1.62 s | 1.82 s | 1.98 s | 0% |
| Atomic UPDATE + Cache | 100 | 1.1 s | 약 90.9 req/s | 1 | 99 | 707.18 ms | 768.57 ms | 778.83 ms | 0% |

`reservation_requests`가 출력하는 rate는 전체 테스트 시간으로 나눈 값이어서 각각
3.00 req/s와 2.93 req/s였다. 위 Burst TPS는 예약 시나리오의 실제 완료 시간으로
`100 / 완료 초`를 계산한 근삿값이다.

사후 SQL 검증 결과는 다음과 같다.

| 전략 | capacity | `reserved_count` | 활성 Reservation | 정원 준수 | 개수 일치 |
| --- | ---: | ---: | ---: | --- | --- |
| Baseline | 1 | 1 | 10 | 통과 | 실패 |
| Atomic UPDATE + Cache | 1 | 1 | 1 | 통과 | 통과 |

Baseline은 lost update로 활성 예약 10건을 생성하면서 카운트는 1로 남았다. 원자적
조건부 UPDATE는 성공 요청을 정확히 1건으로 제한하고 두 정합성 조건을 모두 지켰다.
이번 수치는 단일 개발 장비의 1회 결과이므로 회귀 기준값으로 고정하지 않는다.

## 2026-10-15 반복 측정

동일 시나리오를 5회 반복해 Median을 계산했다.

- Slot 조회 Cache OFF/ON: 45.91 / 46.02 req/s
- Slot 조회 p95 Cache OFF/ON: 215.79 / 246.52ms
- Atomic 예약 Spike: 매 실행 `201=1`, `409=99`, 정합성 통과
- Atomic 예약 지연 Median: p50 104.67ms, p95 149.10ms, p99 161.29ms

실행별 결과, 환경, 무효 실행 처리와 원본 JSON 위치는
[`K6_REPEATED_RESULTS_2026-10-15.md`](K6_REPEATED_RESULTS_2026-10-15.md)에 기록한다.

think time을 제거한 20 VU 포화 부하에서는 Cache OFF/ON 처리량 Median이
271.25/271.64 req/s로 사실상 같았고, p99는 165.43/193.36ms였다. 반면 PostgreSQL
Slot index scan Median은 4,003회에서 0회로 감소했다. 상세 결과와 한계는
[`SLOT_CACHE_SATURATION_2026-10-15.md`](SLOT_CACHE_SATURATION_2026-10-15.md)에 기록한다.

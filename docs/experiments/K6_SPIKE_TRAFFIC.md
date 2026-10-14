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

정합성 확보 전략을 검증할 때는 애플리케이션 실행 전에 원자적 조건부 UPDATE를
활성화한다.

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

## Spike 실행

```shell
docker compose --profile load-test run --rm k6 run /scripts/spike-traffic.js
```

예를 들어 500 VU로 실행하려면 다음처럼 Compose 환경변수를 지정한다.

```text
K6_SPIKE_VUS=500
```

Baseline의 Race Condition을 관찰할 때는 `K6_EXPECT_SINGLE_WINNER=false`로 설정한다.
정합성 전략을 활성화한 비교에서는 기본값을 유지해 성공 예약이 정확히 1개인지
k6 threshold로 검증한다.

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

실제 측정 전에는 결과값을 작성하지 않는다.

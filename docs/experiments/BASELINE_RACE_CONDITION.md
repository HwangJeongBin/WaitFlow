# Baseline Race Condition 실험

## 목적

동시성 제어가 없는 Baseline 예약 흐름에서 정원 초과 예약과 다음 정합성 위반을 실제로
재현한다.

```text
Slot.reservedCount = status가 RESERVED인 Reservation 수
```

## 조건

- PostgreSQL 17 Testcontainers
- Slot capacity: 1
- 초기 reservedCount: 0
- 서로 다른 사용자: 100명
- 동시 HTTP 요청: 100개
- API: `POST /api/v1/slots/1/reservations`
- Redis, Lock, Retry, 원자적 조건부 UPDATE: 사용하지 않음

## 실행

```shell
./mvnw.cmd -Dtest=ConcurrentReservationRaceConditionExperiment test
```

## 측정 결과

실행 시각: 2026-10-14 10:29 KST

| 항목 | 측정값 |
|---|---:|
| 동시 요청 | 100 |
| `201 Created` | 10 |
| `409 Conflict` | 90 |
| 활성 Reservation | 10 |
| Slot capacity | 1 |
| Slot reservedCount | 1 |
| 요청 완료 시간 | 2,283 ms |

출력 원문:

```text
RACE_CONDITION_RESULT requests=100 created=10 conflicts=90 activeReservations=10 reservedCount=1 capacity=1 elapsedMs=2283
```

## 분석

동시에 시작한 요청 중 10개가 갱신 전 `reservedCount = 0`을 읽고 예약 가능하다고
판단했다. 각 트랜잭션은 같은 값을 기준으로 `reservedCount`를 1로 저장했지만 서로 다른
사용자의 Reservation은 모두 생성되었다.

그 결과 capacity가 1인데 활성 Reservation은 10개가 되었고 다음 invariant가 깨졌다.

```text
Slot.reservedCount (1) != RESERVED Reservation 수 (10)
```

Baseline에서 동시성 제어가 필요하다는 근거를 확보했으며, 이 단계에서는 문제를
해결하지 않는다. 이후 Pessimistic Lock, Optimistic Lock + Retry, Atomic Conditional
Update를 각각 적용하고 같은 조건으로 정합성과 성능을 비교한다.

# Optimistic Lock + Retry 동시 예약 실험

## 목적

실험 전용 Slot 매핑의 `version` 컬럼과 `@Version`을 사용해 충돌을 감지하고, 새
트랜잭션에서 제한적으로 재시도하여 정원 초과 예약을 방지하는지 확인한다.

## 조건

- PostgreSQL 17 Testcontainers
- Slot capacity: 1
- 초기 reservedCount/version: 0
- 서로 다른 사용자: 100명
- 동시 HTTP 요청: 100개
- API: `POST /api/v1/slots/1/reservations`
- 최대 시도 횟수: 3회
- `waitflow.reservation.optimistic-lock-enabled=true`

## 실행

```shell
./mvnw.cmd -Dtest=OptimisticLockReservationConcurrencyExperiment test
```

## 측정 결과

실행 시각: 2026-10-14 10:43 KST

| 항목 | Baseline | Pessimistic Lock | Optimistic Lock + Retry |
|---|---:|---:|---:|
| 동시 요청 | 100 | 100 | 100 |
| `201 Created` | 10 | 1 | 1 |
| `409 Conflict` | 90 | 99 | 99 |
| 활성 Reservation | 10 | 1 | 1 |
| Slot capacity | 1 | 1 | 1 |
| Slot reservedCount | 1 | 1 | 1 |
| 낙관적 락 재시도 | - | - | 9 |
| 요청 완료 시간 | 2,283 ms | 3,105 ms | 2,707 ms |

출력 원문:

```text
OPTIMISTIC_LOCK_RESULT requests=100 created=1 conflicts=99 retries=9 activeReservations=1 reservedCount=1 capacity=1 elapsedMs=2707
```

## 분석

동시에 같은 version을 읽은 요청 중 하나만 Slot 갱신에 성공했다. 나머지 충돌 요청은
새 트랜잭션에서 다시 조회했으며, 이미 정원이 찬 것을 확인해 `409 Conflict`로
종료되었다.

```text
Slot.reservedCount (1) = RESERVED Reservation 수 (1)
```

실제 낙관적 락 충돌로 발생한 재시도는 9회였다. 이번 한 차례의 로컬 실행에서 전체
요청 완료 시간은 Baseline보다 424ms 길고 비관적 락보다 398ms 짧았다. 이는 각각 약
19% 증가, 약 13% 감소한 값이지만 단일 실행 결과이므로 일반적인 성능 결론으로
사용하지 않는다.

재시도 트랜잭션은 `REQUIRES_NEW`로 실행한다. 예약 진입점 자체는 DB 커넥션을 점유하지
않고 전략별 트랜잭션 서비스로 위임하여, 바깥 트랜잭션과 새 트랜잭션이 서로 커넥션을
기다리는 풀 고갈을 피한다.

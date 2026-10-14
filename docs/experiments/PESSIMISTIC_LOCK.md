# Pessimistic Lock 동시 예약 실험

## 목적

예약 트랜잭션이 Slot을 조회할 때 `PESSIMISTIC_WRITE` 락을 획득하여 동일 슬롯의 동시
요청을 직렬화하고, 정원 초과 예약과 카운트 불일치를 방지하는지 확인한다.

## 조건

- PostgreSQL 17 Testcontainers
- Slot capacity: 1
- 초기 reservedCount: 0
- 서로 다른 사용자: 100명
- 동시 HTTP 요청: 100개
- API: `POST /api/v1/slots/1/reservations`
- `waitflow.reservation.pessimistic-lock-enabled=true`

## 실행

```shell
./mvnw.cmd -Dtest=PessimisticLockReservationConcurrencyExperiment test
```

## 측정 결과

실행 시각: 2026-10-14 10:34 KST

| 항목 | Baseline | Pessimistic Lock |
|---|---:|---:|
| 동시 요청 | 100 | 100 |
| `201 Created` | 10 | 1 |
| `409 Conflict` | 90 | 99 |
| 활성 Reservation | 10 | 1 |
| Slot capacity | 1 | 1 |
| Slot reservedCount | 1 | 1 |
| 요청 완료 시간 | 2,283 ms | 3,105 ms |

출력 원문:

```text
PESSIMISTIC_LOCK_RESULT requests=100 created=1 conflicts=99 activeReservations=1 reservedCount=1 capacity=1 elapsedMs=3105
```

## 분석

동일 Slot을 조회하는 트랜잭션이 `PESSIMISTIC_WRITE` 락을 획득하면서 예약 가능 여부
확인이 직렬화되었다. 최초 요청 1개만 예약에 성공했고, 이후 요청은 갱신된
`reservedCount = 1`을 확인해 `409 Conflict`로 종료되었다.

```text
Slot.reservedCount (1) = RESERVED Reservation 수 (1)
```

이번 한 차례의 로컬 실행에서는 정합성이 회복된 대신 전체 요청 완료 시간이
2,283ms에서 3,105ms로 822ms 증가했다. 이는 약 36% 증가한 값이지만 단일 로컬 실행
결과이므로 일반적인 성능 결론으로 사용하지 않는다. 이후 다른 전략도 같은 조건으로
반복 측정해 비교한다.

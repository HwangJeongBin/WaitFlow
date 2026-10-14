# Atomic Conditional UPDATE 동시 예약 실험

## 목적

예약 가능 여부 확인과 `reserved_count` 증가를 PostgreSQL의 단일 조건부 UPDATE로
수행하여 정원 초과 예약을 방지하는지 확인한다.

```sql
UPDATE slots
SET reserved_count = reserved_count + 1,
    version = version + 1
WHERE id = :slotId
  AND reserved_count < capacity;
```

영향받은 행이 1개면 예약을 생성하고, 0개면 슬롯 존재 여부를 구분한 뒤
`SLOT_NOT_FOUND` 또는 `SLOT_FULL`로 처리한다.

## 조건

- PostgreSQL 17 Testcontainers
- Slot capacity: 1
- 초기 reservedCount/version: 0
- 서로 다른 사용자: 100명
- 동시 HTTP 요청: 100개
- API: `POST /api/v1/slots/1/reservations`
- `waitflow.reservation.atomic-update-enabled=true`

## 실행

```shell
./mvnw.cmd -Dtest=AtomicUpdateReservationConcurrencyExperiment test
```

## 측정 결과

실행 시각: 2026-10-14 12:09 KST

| 항목 | Baseline | Pessimistic | Optimistic + Retry | Atomic UPDATE |
|---|---:|---:|---:|---:|
| 동시 요청 | 100 | 100 | 100 | 100 |
| `201 Created` | 10 | 1 | 1 | 1 |
| `409 Conflict` | 90 | 99 | 99 | 99 |
| 활성 Reservation | 10 | 1 | 1 | 1 |
| Slot capacity | 1 | 1 | 1 | 1 |
| Slot reservedCount | 1 | 1 | 1 | 1 |
| 낙관적 락 재시도 | - | - | 9 | - |
| 요청 완료 시간 | 2,283 ms | 3,105 ms | 2,707 ms | 3,836 ms |

출력 원문:

```text
ATOMIC_UPDATE_RESULT requests=100 created=1 conflicts=99 activeReservations=1 reservedCount=1 capacity=1 elapsedMs=3836
```

## 분석

PostgreSQL이 조건 검사와 증가를 하나의 UPDATE 문장으로 처리하여 한 요청만
`reserved_count`를 0에서 1로 변경했다. 나머지 요청은 영향받은 행이 0개임을 확인하고
`409 Conflict`로 종료되었다.

```text
Slot.reservedCount (1) = RESERVED Reservation 수 (1)
```

원자적 UPDATE는 별도의 락 조회나 애플리케이션 재시도 없이 정합성을 확보했다. 다만
이번 실행의 3,836ms는 앞선 전략보다 느렸으며, 실행 시점의 로컬 환경 상태가 달라
단일 측정값만으로 성능 우열을 결론 내릴 수 없다. 동일 프로세스 워밍업, 반복 횟수,
백분위 지연 시간을 통제한 k6 벤치마크에서 다시 비교해야 한다.

# ADR 001: 기본 예약 동시성 전략

## 상태

채택

## 배경

WaitFlow는 capacity가 1인 동일 Slot에 100개 요청을 동시에 보내는 실험으로
동시성 제어가 없는 read-check-write 흐름의 Race Condition을 재현했다. Baseline은
활성 예약 10건을 생성하면서 `reserved_count`는 1로 남아 다음 불변식을 위반했다.

```text
reserved_count <= capacity
reserved_count = 활성 RESERVED Reservation 수
```

Baseline은 문제 재현용으로 보존하지만 일반 실행의 기본 전략으로 사용할 수 없다.

## 결정

일반 실행은 PostgreSQL 원자적 조건부 UPDATE를 기본으로 사용한다.

```sql
UPDATE slots
SET reserved_count = reserved_count + 1
WHERE id = :slotId
  AND reserved_count < capacity;
```

영향받은 행이 1개일 때만 Reservation을 생성하고, 0개이면 `409 Conflict`를 반환한다.
Baseline, 비관적 락, 낙관적 락은 비교 실험에서 각 설정을 명시적으로 선택한다.

## 근거

동일 조건의 100개 동시 요청 실험 결과는 다음과 같다.

| 전략 | 생성 | 충돌 | 활성 예약 | reserved_count | 정합성 |
| --- | ---: | ---: | ---: | ---: | --- |
| Baseline | 10 | 90 | 10 | 1 | 위반 |
| Pessimistic Lock | 1 | 99 | 1 | 1 | 유지 |
| Optimistic Lock + Retry | 1 | 99 | 1 | 1 | 유지 |
| Atomic Conditional UPDATE | 1 | 99 | 1 | 1 | 유지 |

원자적 UPDATE는 단일 SQL의 조건 판정과 증가로 정합성을 보장하고, 애플리케이션 락
범위나 충돌 재시도 정책에 덜 의존한다. 현재의 단순 capacity 차감 모델에 가장 작은
복잡도로 맞는 전략이다.

## 결과와 트레이드오프

- 별도 설정 없이 실행해도 초과 예약을 허용하지 않는다.
- Baseline Race Condition 실험은 원자적 UPDATE를 명시적으로 꺼야 한다.
- 복잡한 좌석 배정이나 여러 Aggregate를 함께 갱신해야 한다면 이 전략만으로 충분하지
  않을 수 있다.
- `reserved_count` 갱신과 Reservation 생성은 같은 Transaction 안에서 처리해야 한다.

## 설정

```text
# 일반 실행과 Atomic 실험
WAITFLOW_ATOMIC_UPDATE_ENABLED=true

# Baseline, Pessimistic, Optimistic 비교 실험
WAITFLOW_ATOMIC_UPDATE_ENABLED=false
```

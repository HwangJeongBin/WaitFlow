# 운영 Waitlist 알림 Query 튜닝

## 문제

기존 Waitlist 성능 실험은 Slot 지정 대기만 조회했다.

```sql
WHERE slot_id = ?
  AND status = 'WAITING'
ORDER BY created_at
LIMIT 100
```

하지만 실제 알림 로직은 Slot 지정 대기와 조건 대기를 `OR`로 합쳐 조회했으며
`LIMIT`도 없었다. 따라서 기존 실험 결과만으로는 운영 조회의 성능이나 메모리 사용량을
설명할 수 없었다.

## 변경 전 운영 Query

아래는 기존 Repository Query와 같은 조건에 측정용 `LIMIT 100`만 적용한 SQL이다.
`LIMIT`이 있어도 두 종류의 후보를 합친 뒤 정렬해야 한다.

```sql
SELECT *
FROM waitlists
WHERE status = 'WAITING'
  AND (
    slot_id = :slotId
    OR (
      waitlist_type = 'CONDITION'
      AND lower(service_name) = lower(:serviceName)
      AND available_from <= :slotStart
      AND available_until >= :slotEnd
    )
  )
ORDER BY created_at
LIMIT 100;
```

## 변경한 조회 방식

운영 코드는 다음 두 Query를 각각 최대 100행으로 제한해 조회한다.

1. `(slot_id, status, created_at)` 인덱스를 사용하는 Slot 지정 대기 조회
2. 조건 대기 전용 부분 인덱스를 사용하는 조건 대기 조회

두 결과는 애플리케이션에서 `created_at` 기준으로 병합하고 가장 오래된 100개만
알림 처리한다. 각 Query에서 100개보다 많은 Entity를 메모리에 올리지 않으면서 전체
후보에 대한 FIFO 정책을 유지한다.

조건 대기 인덱스는 다음 순서로 구성했다.

```sql
CREATE INDEX idx_waitlists_condition_notification
    ON waitlists (
        lower(service_name),
        status,
        created_at,
        available_from,
        available_until
    )
    WHERE waitlist_type = 'CONDITION';
```

- `lower(service_name)`, `status`: 동등 조건이므로 선두에 둔다.
- `created_at`: `ORDER BY ... LIMIT 100`을 인덱스 순서로 바로 처리하도록 범위 조건보다
  앞에 둔다.
- `available_from`, `available_until`: 시간 포함 여부를 인덱스 단계에서 필터링한다.
- `waitlist_type = 'CONDITION'`: 부분 인덱스로 Slot 지정 대기 행을 제외한다.

시간 범위 컬럼을 `created_at`보다 앞에 두면 범위 조건 이후의 컬럼은 정렬 최적화에
사용하기 어렵다. 이 Query에서는 전체 매칭 건수보다 오래된 100건을 빠르게 찾는 것이
목표이므로 `created_at`을 먼저 배치했다.

## 실험 조건

- 측정일: 2026-10-14 KST
- PostgreSQL: 17, Testcontainers
- 데이터: Slot 지정 대기 50%, 조건 대기 50%
- 상태: 모두 `WAITING`
- 조건 대기: 모두 `Premium Wash`, 측정 Slot 시간을 포함
- 규모: 1,000 / 100,000 / 1,000,000행
- 각 규모에서 `ANALYZE waitlists` 실행
- 각 Query 1회 워밍업 후 측정
- `EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)` 사용
- 두 분리 Query는 애플리케이션과 동일하게 순차 실행하며 실행 시간 합계를 비교

실행 명령:

```shell
./mvnw.cmd -Dtest=OperationalWaitlistQueryPlanExperiment test
```

## 측정 결과

| 행 수 | 기존 OR Query | 실행 계획 | 분리 Query 합계 | Slot Scan | 조건 Scan | 개선 배수 |
| ---: | ---: | --- | ---: | --- | --- | ---: |
| 1,000 | 0.608ms | Seq Scan + Sort | 0.269ms | Index Scan | Index Scan | 약 2.3배 |
| 100,000 | 44.154ms | Seq Scan + Sort | 0.311ms | Index Scan | Index Scan | 약 142.0배 |
| 1,000,000 | 238.809ms | Seq Scan + Sort | 0.329ms | Index Scan | Index Scan | 약 725.9배 |

분리 후 Slot 조회는 `idx_waitlists_slot_status_created_at`, 조건 조회는
`idx_waitlists_condition_notification`을 사용했고 별도 Sort가 발생하지 않았다.

## 해석과 한계

- 기존 `OR` Query는 두 후보 집합을 합친 뒤 정렬하면서 세 규모 모두 Seq Scan을
  선택했다.
- 분리 Query는 데이터가 1천 행에서 100만 행으로 증가해도 합계 0.269~0.329ms를
  유지했다.
- 애플리케이션에서 최대 200개 Entity를 병합하는 시간과 알림 처리 시간은 위 DB 실행
  시간에 포함하지 않았다.
- 모든 조건 대기가 측정 Slot과 일치하는 Hot 조건 데이터다. 매칭률이 낮거나 데이터
  분포가 다른 환경에서는 `available_from`, `available_until` 필터로 더 많은 인덱스
  항목을 읽을 수 있다.
- 로컬 단일 실행 결과이므로 운영 지연시간의 보장이 아니다. 이 실험의 결론은 절대
  수치보다 실행 계획이 `Seq Scan + Sort`에서 제한된 `Index Scan`으로 바뀌었다는 데
  있다.


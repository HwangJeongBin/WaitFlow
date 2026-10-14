# Waitlist 조회 Baseline Query Plan

## 목적

Waitlist 데이터 증가에 따라 다음 조회의 실행 계획과 시간이 어떻게 변하는지 복합
인덱스 적용 전에 측정한다.

```sql
SELECT *
FROM waitlists
WHERE slot_id = 1
  AND status = 'WAITING'
ORDER BY created_at
LIMIT 100;
```

## 조건

- PostgreSQL 17 Testcontainers
- 데이터 규모: 1,000 / 100,000 / 1,000,000행
- 모든 실험 행의 `slot_id = 1`, `status = 'WAITING'`
- `ANALYZE waitlists` 실행
- 각 규모에서 1회 워밍업 후 측정
- `EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)` 사용
- `(slot_id, status, created_at)` 복합 인덱스 없음
- 기존 활성 대기 중복 방지 인덱스 `(user_id, slot_id)`만 유지

## 실행

```shell
./mvnw.cmd -Dtest=WaitlistQueryPlanExperiment test
```

## 측정 결과

2026-10-14(KST)에 로컬 Docker 환경에서 측정했다. 시간과 버퍼 값은 실행 환경에
따라 달라질 수 있으므로 절대 성능이 아니라 동일 환경의 인덱스 적용 후 결과와
비교하기 위한 기준값으로 사용한다.

| 행 수 | Scan | Planning (ms) | Execution (ms) | Total Cost | 반환 행 | Filter 제거 행 | Shared Hit | Shared Read |
| ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1,000 | Seq Scan | 0.205 | 0.685 | 62.47 | 100 | 0 | 9 | 0 |
| 100,000 | Seq Scan | 0.178 | 23.536 | 6,156.18 | 100 | 0 | 834 | 0 |
| 1,000,000 | Seq Scan | 0.206 | 151.557 | 31,520.40 | 100 | 0 | 5,290 | 3,118 |

## 해석

- 세 규모 모두 `Seq Scan`이 선택되었고, 데이터가 증가할수록 실행 시간과 비용,
  접근한 버퍼가 함께 증가했다.
- `LIMIT 100`이 있어도 조건 검색과 `created_at` 정렬을 함께 지원하는 인덱스가
  없으므로 PostgreSQL은 먼저 대상 행을 스캔하고 정렬해야 한다.
- 모든 실험 행이 `slot_id = 1`, `status = 'WAITING'` 조건을 만족하므로
  `Rows Removed by Filter`는 0이다. 이 값은 적은 행만 반환되었다는 뜻이지 적은
  행만 읽었다는 뜻은 아니다.
- 기존 부분 유니크 인덱스의 선두 컬럼은 `user_id`이므로 `slot_id`, `status`,
  `created_at` 기준의 이 조회를 지원하지 못한다.

이 측정에서는 비교 기준을 보존하기 위해 `(slot_id, status, created_at)` 복합
인덱스를 추가하지 않았다. 적용 후 결과와 비교는
[`WAITLIST_QUERY_COMPOSITE_INDEX.md`](WAITLIST_QUERY_COMPOSITE_INDEX.md)에 기록한다.

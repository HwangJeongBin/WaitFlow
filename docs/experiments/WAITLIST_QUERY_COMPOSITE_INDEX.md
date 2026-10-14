# Waitlist 조회 Composite Index Query Plan

## 목적

`(slot_id, status, created_at)` 복합 인덱스를 적용한 뒤 인덱스 적용 전과 동일한
Waitlist 조회의 실행 계획과 성능을 비교한다.

```sql
SELECT *
FROM waitlists
WHERE slot_id = 1
  AND status = 'WAITING'
ORDER BY created_at
LIMIT 100;
```

## 적용 인덱스

```sql
CREATE INDEX IF NOT EXISTS idx_waitlists_slot_status_created_at
    ON waitlists (slot_id, status, created_at);
```

## 조건

- PostgreSQL 17 Testcontainers
- 데이터 규모: 1,000 / 100,000 / 1,000,000행
- 모든 실험 행의 `slot_id = 1`, `status = 'WAITING'`
- `ANALYZE waitlists` 실행
- 각 규모에서 1회 워밍업 후 측정
- `EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)` 사용

## 실행

```shell
./mvnw.cmd -Dtest=WaitlistQueryPlanExperiment test
```

## 측정 결과

2026-10-14(KST)에 인덱스 적용 전 기준과 같은 로컬 Docker 환경에서 측정했다.
시간과 버퍼 값은 실행 환경에 따라 달라질 수 있으므로 실행 계획과 규모별 변화에
초점을 둔다.

| 행 수 | Scan | Planning (ms) | Execution (ms) | Total Cost | 반환 행 | Filter 제거 행 | Shared Hit | Shared Read |
| ---: | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1,000 | Index Scan | 0.330 | 0.238 | 7.33 | 100 | 0 | 3 | 0 |
| 100,000 | Index Scan | 0.192 | 0.164 | 6.34 | 100 | 0 | 4 | 0 |
| 1,000,000 | Index Scan | 0.238 | 0.187 | 6.34 | 100 | 0 | 4 | 0 |

세 규모 모두 `idx_waitlists_slot_status_created_at` 인덱스를 사용했다.

## 적용 전후 비교

| 행 수 | 적용 전 실행 시간 (ms) | 적용 후 실행 시간 (ms) | 개선 배수 | 적용 전 Scan | 적용 후 Scan |
| ---: | ---: | ---: | ---: | --- | --- |
| 1,000 | 0.685 | 0.238 | 약 2.9배 | Seq Scan | Index Scan |
| 100,000 | 23.536 | 0.164 | 약 143.5배 | Seq Scan | Index Scan |
| 1,000,000 | 151.557 | 0.187 | 약 810.5배 | Seq Scan | Index Scan |

## 해석

- 인덱스가 `slot_id`, `status` 조건과 `created_at` 정렬 순서를 모두 지원하므로
  별도 전체 스캔과 정렬 없이 인덱스 선두의 100행을 바로 반환한다.
- 데이터가 1천 행에서 100만 행으로 증가해도 실행 시간은 0.164~0.238ms 범위에
  머물렀고, 루트 노드 비용도 6.34~7.33으로 유지됐다.
- 100만 행에서 접근한 공유 버퍼는 적용 전 8,408블록에서 적용 후 4블록으로
  줄었다.
- 측정값은 로컬 단일 실행 결과이므로 운영 지연 시간의 보장은 아니다. 다만
  실행 계획과 읽기 범위 변화는 이 조회 패턴에 복합 인덱스가 적합함을 보여준다.

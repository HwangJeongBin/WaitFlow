# k6 반복 측정 결과 — 2026-10-15

## 목적

기존 2026-10-14 단일 실행 결과를 가장 좋은 값으로 일반화하지 않기 위해 같은 조건을
5회 반복하고 실행별 결과와 Median을 기록한다. 측정 절차는
[`EXPERIMENT_PROTOCOL.md`](EXPERIMENT_PROTOCOL.md)를 따른다.

## 환경

| 항목 | 값 |
| --- | --- |
| 측정 대상 Commit | `8a6865a` |
| OS | Windows 11 Pro 10.0.26200 |
| CPU | Intel Core i5-1335U, 10 cores / 12 logical processors |
| RAM | 15.72 GiB |
| Java | 21.0.9 |
| Spring Boot | 3.5.16 |
| Docker Engine / Compose | 29.5.2 / v5.1.3 |
| PostgreSQL / Redis / k6 | 17-alpine / 7-alpine / 0.54.0 |
| JVM·Hikari 설정 | 별도 튜닝 없음 |
| 배치 | 애플리케이션과 Docker Desktop을 같은 호스트에서 실행 |

RabbitMQ와 관측성 Stack은 이번 측정에 사용하지 않았다. 원본 k6 Summary JSON은
[`results/`](results/)에 보관한다.

## Slot 조회 Cache OFF/ON

공통 조건은 50 VU, 30초, 요청 후 1초 sleep이다. 각 설정에서 애플리케이션을
재시작하고 setup 요청으로 Slot을 한 번 조회한 뒤 측정했다.

### 실행별 결과

| Cache | Run | 요청 수 | 처리량 | p50 | p95 | p99 | 오류율 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| OFF | 1 | 1,299 | 40.00 req/s | 58.05ms | 780.18ms | 1,458.71ms | 0% |
| OFF | 2 | 1,423 | 45.85 req/s | 48.88ms | 215.79ms | 374.28ms | 0% |
| OFF | 3 | 1,431 | 46.07 req/s | 47.38ms | 160.78ms | 229.00ms | 0% |
| OFF | 4 | 1,438 | 46.37 req/s | 31.46ms | 210.38ms | 304.00ms | 0% |
| OFF | 5 | 1,422 | 45.91 req/s | 34.88ms | 290.14ms | 462.37ms | 0% |
| ON | 1 | 1,292 | 38.05 req/s | 54.15ms | 976.27ms | 1,176.39ms | 0% |
| ON | 2 | 1,431 | 46.06 req/s | 37.55ms | 255.87ms | 473.17ms | 0% |
| ON | 3 | 1,431 | 46.15 req/s | 49.16ms | 162.72ms | 205.63ms | 0% |
| ON | 4 | 1,429 | 46.02 req/s | 32.56ms | 225.66ms | 322.18ms | 0% |
| ON | 6 | 1,453 | 40.82 req/s | 4.61ms | 246.52ms | 400.65ms | 0% |

### 5회 Median

| Cache | 요청 수 | 처리량 | p50 | p95 | p99 | 오류율 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| OFF | 1,423 | 45.91 req/s | 47.38ms | 215.79ms | 374.28ms | 0% |
| ON | 1,431 | 46.02 req/s | 37.55ms | 246.52ms | 400.65ms | 0% |

Cache ON은 Median p50을 약 20.7% 낮췄지만 처리량 차이는 약 0.2%에 불과했고, p95와
p99는 각각 약 14.2%, 7.0% 높았다. 이 조건에서는 Redis가 tail latency나 처리량을
개선했다고 결론 내릴 수 없다.

PostgreSQL과 Redis가 모두 같은 로컬 Docker Desktop에 있고, 요청마다 1초 sleep이 있어
처리량 상한이 약 50 req/s로 제한된다. 또한 Cache hit에서도 HTTP 처리와 Spring의
read-only Transaction 경계는 남는다. Cache의 목적은 현재 측정에서 응답 속도 향상보다
반복 조회 SQL 감소와 DB 부하 분산에 가깝지만, 이를 입증하려면 think time 제거와 원격
DB 지연 조건에서 DB Query 수·Connection 사용량을 함께 측정해야 한다.

### 무효 실행 보존

Cache ON run 5 도중 호스트가 suspend되면서 Hikari가 `Thread starvation or clock leap`를
기록했고 PostgreSQL Connection이 닫혔다. 이 실행은 p99 377,595.90ms, 오류율 0.216%로
통제 조건을 위반했으므로 성능 Median에서는 제외하고 run 6으로 대체했다. 실패 사실과
원본 JSON은 삭제하지 않았다.

## Atomic UPDATE 예약 Spike

공통 조건은 Cache ON, Atomic Conditional UPDATE, capacity 1, 서로 다른 사용자 100명,
3초 Spike다. 각 실행 전 준비 SQL과 Cache 삭제를 수행하고 실행 후 정합성 SQL을
확인했다.

| Run | 요청 | 201 | 409 | p50 | p95 | p99 | 최대 | 예상 외 응답 |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 1 | 100 | 1 | 99 | 603.80ms | 672.19ms | 675.19ms | 677.25ms | 0 |
| 2 | 100 | 1 | 99 | 101.44ms | 125.36ms | 137.74ms | 150.33ms | 0 |
| 3 | 100 | 1 | 99 | 104.67ms | 149.10ms | 153.11ms | 153.24ms | 0 |
| 4 | 100 | 1 | 99 | 691.84ms | 1,495.83ms | 1,507.75ms | 1,514.48ms | 0 |
| 5 | 100 | 1 | 99 | 95.27ms | 125.44ms | 161.29ms | 163.16ms | 0 |
| **Median** | **100** | **1** | **99** | **104.67ms** | **149.10ms** | **161.29ms** | **163.16ms** | **0** |

5회 모두 다음 결과를 만족했다.

```text
capacity = 1
reserved_count = 1
active RESERVED reservations = 1
capacity_valid = true
count_consistent = true
```

Atomic UPDATE는 지연 편차가 있는 로컬 환경에서도 성공자를 정확히 한 명으로 제한했다.
이번 Summary의 `reservation_requests` rate는 33초짜리 전체 시나리오 시간으로 나눈
값이므로 Burst TPS로 해석하지 않았다. 정확한 Burst TPS가 필요하면 예약 Scenario의
시작·종료 시각을 별도로 기록하도록 k6 Script를 확장해야 한다.

## 결론

- Atomic Conditional UPDATE의 정합성 선택 근거는 5회 반복에서도 유지됐다.
- 로컬 50 VU 조회에서는 Redis Cache의 처리량·tail latency 개선 근거가 없다.
- 단일 실행값보다 Median이 안정적이지만 환경 중단과 run 간 편차는 여전히 명시해야 한다.
- 다음 성능 실험은 think time을 제거한 읽기 한계 측정과 DB Query/Connection 감소량을
  함께 수집해야 한다.

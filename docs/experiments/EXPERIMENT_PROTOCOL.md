# 성능 실험 프로토콜

## 목적

WaitFlow의 성능 결과를 가장 좋은 단일 실행이 아니라 동일 조건의 반복 측정으로
비교하기 위한 공통 규약이다. 기존 문서의 2026-10-14 수치는 초기 단일 실행 결과로
유지하되, 이후 재측정부터 이 프로토콜을 적용한다.

## 1. 실행 단위 식별

각 결과에는 최소한 다음 정보를 함께 기록한다.

```text
runId, 측정 시각, Git commit SHA
OS, CPU, 논리 Core 수, RAM
Java와 JVM 옵션
Spring Boot, PostgreSQL, Redis, RabbitMQ, k6 버전
Docker Desktop/Engine과 Compose 버전
HikariCP 설정
활성 WaitFlow 환경 변수
```

Windows 참고 명령:

```powershell
git rev-parse HEAD
java -version
docker version
docker compose version
Get-CimInstance Win32_OperatingSystem | Select-Object Caption,Version,TotalVisibleMemorySize
Get-CimInstance Win32_Processor | Select-Object Name,NumberOfCores,NumberOfLogicalProcessors
```

이미지는 `compose.yaml`, 애플리케이션 버전은 `pom.xml`을 기준으로 고정한다. 측정 중
코드, JVM 옵션, Container 자원 제한을 바꾸면 별도 실험으로 취급한다.

## 2. 공통 반복 규칙

1. 다른 고부하 작업과 자동 업데이트를 중지한다.
2. 측정할 설정으로 애플리케이션을 재시작한다.
3. 준비 SQL로 데이터를 같은 초기 상태로 만든다.
4. 측정과 동일한 요청으로 1회 워밍업하되 결과에서 제외한다.
5. 같은 조건을 5회 측정한다.
6. 각 실행 사이에 DB와 Cache를 다시 초기화한다.
7. 대표값은 5회 결과의 Median으로 통일한다.
8. 가장 좋은 실행만 선택하지 않고 모든 원본 결과와 실패를 보존한다.

Average가 필요한 처리량 합산에도 Median과 혼용하지 말고 사용 이유를 별도로 적는다.

호스트 suspend, clock leap, Container 재시작처럼 통제 조건 자체가 깨진 실행은 원본을
삭제하지 않고 `invalid` 사유를 기록한 뒤 대체 실행을 추가한다. 단순히 결과가 나쁘다는
이유로 제외해서는 안 된다.

## 3. k6 데이터 초기화

```powershell
docker compose up -d postgres redis
docker compose exec postgres psql -U waitflow -d waitflow -f /load-tests/prepare-spike.sql
docker compose exec redis redis-cli DEL slot:1
```

Cache OFF/ON 비교는 각 조건마다 애플리케이션을 재시작한다. Cache ON은 측정 전에 Slot을
한 번 조회하고 `slot:1` 키 존재를 확인한다. 예약 Spike는 실행마다 준비 SQL을 다시
적용하고 종료 후 반드시 정합성 SQL을 실행한다.

```powershell
docker compose exec postgres psql -U waitflow -d waitflow -f /load-tests/verify-spike.sql
```

## 4. 시나리오별 고정 조건

### Slot 조회 Cache

```text
API: GET /api/v1/slots/1
VU: 50
Duration: 30s
비교 변수: WAITFLOW_SLOT_CACHE_ENABLED만 OFF/ON 변경
```

```powershell
docker compose --profile load-test run --rm k6 run /scripts/slot-read.js
```

기본 `READ_SLEEP_SECONDS=1`은 사용자 think time을 포함한 지속 부하 시나리오다. Cache가
최대 처리량과 DB 접근량에 미치는 영향을 별도로 볼 때는 think time을 0으로 설정한다.

```powershell
docker compose --profile load-test run --rm `
  -e READ_VUS=20 -e READ_DURATION=15s -e READ_SLEEP_SECONDS=0 `
  k6 run /scripts/slot-read.js
```

포화 부하 실험은 지속 부하 결과와 별도 표로 기록하고, 각 실행의 Slot table
`seq_scan`·`idx_scan`, `pg_stat_database.xact_commit` 차이와 가능하면 Hikari connection
사용량을 함께 수집한다. Cache hit에서도 Service에 선언된 Transaction이 실제 DB
Connection을 사용하는지는 annotation 유무가 아니라 DB transaction 증가량으로 확인한다.

원본 Summary를 보존할 때는 Compose의 `/results` 마운트를 사용한다.

```powershell
docker compose --profile load-test run --rm k6 run --quiet `
  --summary-export=/results/YYYY-MM-DD_slot-read_cache-on_run-1.json `
  /scripts/slot-read.js
```

원격 DB 지연이나 think time을 바꾸는 추가 실험은 기존 결과와 같은 표에 섞지 않는다.

### 동일 Slot 예약 Spike

```text
Slot capacity: 1
서로 다른 User: 100명(확장 실험은 최대 500명)
Spike window: 3s
Atomic 비교 시 WAITFLOW_ATOMIC_UPDATE_ENABLED=true
Baseline 재현 시에만 false, K6_EXPECT_SINGLE_WINNER=false
```

```powershell
docker compose --profile load-test run --rm k6 run /scripts/spike-traffic.js
```

`201` 한 건과 예상된 `409`는 정상 경쟁 결과로 분리 집계하고, 5xx와 예상하지 못한
응답만 오류로 집계한다.

### Waitlist Query Plan

```text
행 수: 1,000 / 100,000 / 1,000,000
분포: Slot 지정 50%, 조건 지정 50%
상태: WAITING
각 규모에서 ANALYZE 실행
같은 Parameter로 1회 워밍업 후 측정
```

```powershell
.\mvnw.cmd '-Dtest=OperationalWaitlistQueryPlanExperiment' test
```

`EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)` 원문과 함께 Scan 종류, Index 이름,
Execution Time, Actual Rows, Rows Removed by Filter, Sort 여부와 Buffer를 기록한다.

## 5. 기록 지표

| 구분 | 필수 지표 |
| --- | --- |
| HTTP | 요청 수, req/s, p50, p95, p99, 최대 지연, 오류율 |
| 예약 경쟁 | 201, 409, 5xx, 활성 Reservation, reservedCount, capacity |
| PostgreSQL | Query Plan, 실행시간, 읽은 행, Filter 제거 행, Buffer, Lock wait |
| Redis | Cache hit 확인, 장애 시 DB fallback, 측정 설정 |
| JVM/Pool | Heap, Hikari active/max, 가능하면 GC pause |

전체 `http_req_duration`만 기록하지 말고 Slot 조회와 예약 요청을 Scenario/Tag별로
분리한다. 결과 표에는 Median을 쓰고 각 실행의 p50/p95/p99 원문도 남긴다.

## 6. 결과 템플릿

```text
Experiment:
Commit:
Environment:
Controlled variables:
Changed variable:
Warm-up:
Measured runs: 5
Aggregation: median

Run | req/s | p50 | p95 | p99 | errors | invariant
1   |       |     |     |     |        |
2   |       |     |     |     |        |
3   |       |     |     |     |        |
4   |       |     |     |     |        |
5   |       |     |     |     |        |

Median:
Interpretation:
Limitations:
Raw output location:
```

성능 차이가 작으면 개선이라고 단정하지 않는다. 정합성 위반 여부를 먼저 확인하고,
측정 편차와 실행 계획 변화가 결과를 설명하는지 함께 기록한다.

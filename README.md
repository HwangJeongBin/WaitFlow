# WaitFlow

예약 취소로 생긴 슬롯을 대기 사용자에게 알리고, 동일 슬롯에 요청이 집중되는 상황의 데이터 정합성과 성능을 실험하는 Spring Boot 프로젝트다.

## Baseline 기술 구성

- Java 21
- Spring Boot 3.5.16
- Spring Web / Spring Data JPA / Validation
- PostgreSQL 17
- JUnit 5 / Testcontainers
- Swagger UI

현재 구현된 API:

```http
GET /api/v1/slots/{slotId}
POST /api/v1/slots/{slotId}/reservations
DELETE /api/v1/reservations/{reservationId}
POST /api/v1/slots/{slotId}/waitlists
DELETE /api/v1/waitlists/{waitlistId}
GET /api/v1/users/{userId}/waitlists
```

Baseline에는 Redis, Lock, 원자적 조건부 UPDATE, 메시지 큐를 적용하지 않는다.

예약 취소가 커밋되면 해당 슬롯의 `WAITING` 대기자를 조회해 로그로 빈자리 알림을
시뮬레이션하고 상태를 `NOTIFIED`로 변경한다. 알림 처리는 별도 트랜잭션에서 실행되어
실패하더라도 예약 취소 결과에 영향을 주지 않는다.

## 로컬 실행 준비

```shell
docker compose up -d postgres
./mvnw spring-boot:run
```

Windows PowerShell에서는 `./mvnw.cmd spring-boot:run`을 사용한다.

- API: `http://localhost:8080`
- Swagger UI: `http://localhost:8080/swagger-ui.html`
- PostgreSQL: `localhost:5432/waitflow`

## Baseline Race Condition 실험

정원 1개인 동일 슬롯에 서로 다른 사용자 100명이 동시에 예약을 요청하는 수동 실험이다.
일반 회귀 테스트에서는 실행되지 않으며 다음 명령으로만 실행한다.

```shell
./mvnw.cmd -Dtest=ConcurrentReservationRaceConditionExperiment test
```

이 실험은 동시성 제어가 없는 Baseline에서 `Slot.reservedCount`와 활성 Reservation 수의
불일치를 실제로 재현하기 위한 것이다. 재현 결과는
[`docs/experiments/BASELINE_RACE_CONDITION.md`](docs/experiments/BASELINE_RACE_CONDITION.md)에 기록한다.

### Pessimistic Lock 비교 실험

Baseline과 같은 조건에서 Slot 조회에 `PESSIMISTIC_WRITE` 락을 적용하는 수동 실험이다.

```shell
./mvnw.cmd -Dtest=PessimisticLockReservationConcurrencyExperiment test
```

기본 설정에서는 락이 비활성화되어 Baseline 동작을 유지한다. 실험 결과는
[`docs/experiments/PESSIMISTIC_LOCK.md`](docs/experiments/PESSIMISTIC_LOCK.md)에 기록한다.

### Optimistic Lock + Retry 비교 실험

Baseline과 같은 조건에서 실험 전용 `@Version` 매핑과 최대 3회의 시도를 적용한다.

```shell
./mvnw.cmd -Dtest=OptimisticLockReservationConcurrencyExperiment test
```

기본 Slot Entity에는 `@Version`을 붙이지 않으므로 Baseline과 비관적 락 실험을 계속
독립적으로 재현할 수 있다. 결과는
[`docs/experiments/OPTIMISTIC_LOCK.md`](docs/experiments/OPTIMISTIC_LOCK.md)에 기록한다.

### Atomic Conditional UPDATE 비교 실험

PostgreSQL이 `reserved_count < capacity` 조건과 증가를 하나의 UPDATE로 처리한다.

```shell
./mvnw.cmd -Dtest=AtomicUpdateReservationConcurrencyExperiment test
```

영향받은 행이 1개인 요청만 예약을 생성하고, 0개인 요청은 `409 Conflict`로 종료한다.
결과는 [`docs/experiments/ATOMIC_UPDATE.md`](docs/experiments/ATOMIC_UPDATE.md)에 기록한다.

## Waitlist 조회 성능 실험

1천·10만·100만 행에서 복합 인덱스 적용 전후의 대기자 조회 Query Plan을 측정한다.

```shell
./mvnw.cmd -Dtest=WaitlistQueryPlanExperiment test
```

각 규모에서 한 번 워밍업한 뒤 `EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)` 결과를
수집한다. 적용 전 기준은
[`docs/experiments/WAITLIST_QUERY_BASELINE.md`](docs/experiments/WAITLIST_QUERY_BASELINE.md),
복합 인덱스 적용 결과는
[`docs/experiments/WAITLIST_QUERY_COMPOSITE_INDEX.md`](docs/experiments/WAITLIST_QUERY_COMPOSITE_INDEX.md)에 기록한다.

환경변수는 [.env.example](.env.example)을 참고한다.

## 문서

- [데이터 분석](docs/DATA_ANALYSIS.md)

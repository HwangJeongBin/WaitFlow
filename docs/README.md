# WaitFlow 문서 안내

이 디렉터리는 WaitFlow의 설계 결정, 기능 동작, 실험 결과와 운영 절차를 보관한다.
처음 읽는 사람은 모든 문서를 순서대로 볼 필요가 없다. 아래 읽기 순서에서 목적에 맞는
경로를 선택하면 된다.

## 가장 먼저 읽기

| 순서 | 문서 | 확인할 내용 |
| ---: | --- | --- |
| 1 | [프로젝트 README](../README.md) | 실행 방법, 구현 범위, 핵심 결과 |
| 2 | [아키텍처](ARCHITECTURE.md) | 시스템 경계, 데이터 권한, 핵심 불변식 |
| 3 | [검증 및 성능 결과](PERFORMANCE_RESULTS.md) | Before/After와 장애 검증 요약 |
| 4 | [핵심 예약 여정 E2E](E2E_TEST.md) | 예약부터 취소·대기·재예약까지의 연결 |

## 주제별 문서

### 설계와 데이터

- [아키텍처와 현재 한계](ARCHITECTURE.md)
- [Database Migration 운영 규칙](DATABASE_MIGRATIONS.md)
- [경량 작업 흐름](WORKFLOW.md)

### 예약과 대기

- [예약 생성 Idempotency](IDEMPOTENCY.md)
- [Redis TTL 예약 Hold](RESERVATION_HOLD.md)
- [사용자 로그인](USER_LOGIN.md)
- [조건 기반 Waitlist](CONDITIONAL_WAITLIST.md)
- [Waitlist 재예약 연결](WAITLIST_RESERVATION.md)

### 알림과 장애 복구

- [RabbitMQ 비동기 빈자리 알림](ASYNC_NOTIFICATION.md)
- [Transactional Outbox](TRANSACTIONAL_OUTBOX.md)
- [Outbox 발행 분리 설계](tasks/outbox-claim-publish.md)
- [Outbox 발행 분리 전후 측정](experiments/OUTBOX_CLAIM_PUBLISH.md)
- [DLQ 확인 및 안전한 재처리](DLQ_OPERATIONS.md)
- [장애 및 경계 테스트](FAILURE_TESTS.md)

### 관측과 검증

- [운영 Analytics](OPERATIONAL_ANALYTICS.md)
- [Prometheus / Grafana 관측성](OBSERVABILITY.md)
- [검증 및 성능 결과](PERFORMANCE_RESULTS.md)
- [핵심 예약 여정 E2E](E2E_TEST.md)

## Architecture Decision Records

ADR은 최종 선택뿐 아니라 선택 이유와 트레이드오프를 기록한다.

| ADR | 결정 |
| --- | --- |
| [001](decisions/001-default-reservation-concurrency-strategy.md) | 기본 예약 동시성 전략으로 Atomic Conditional UPDATE 사용 |
| [002](decisions/002-postgresql-source-of-truth.md) | PostgreSQL을 최종 데이터 권한으로 유지 |
| [003](decisions/003-vacancy-notification-delivery.md) | Transactional Outbox와 RabbitMQ로 알림 전달 |
| [004](decisions/004-versioned-database-migrations.md) | Flyway Versioned Migration 사용 |
| [005](decisions/005-transactional-reservation-reschedule.md) | 예약 일정 변경의 Transaction과 Lock 순서 |
| [006](decisions/006-login-attempt-limit.md) | 비밀번호 반복 대입을 IP와 아이디 기준으로 제한 |
| [007](decisions/007-shared-login-state-for-two-backends.md) | Backend 2대 운영과 PostgreSQL 기반 로그인 상태 공유 |

## 성능 실험

실험을 재현할 때는 먼저 [성능 실험 프로토콜](experiments/EXPERIMENT_PROTOCOL.md)을
읽는다. 요약 수치는 [검증 및 성능 결과](PERFORMANCE_RESULTS.md), 세부 조건과 원본 값은
각 실험 문서와 `experiments/results/`에서 확인한다.

### 동시성

- [Baseline Race Condition](experiments/BASELINE_RACE_CONDITION.md)
- [Pessimistic Lock](experiments/PESSIMISTIC_LOCK.md)
- [Optimistic Lock + Retry](experiments/OPTIMISTIC_LOCK.md)
- [Atomic Conditional UPDATE](experiments/ATOMIC_UPDATE.md)

### Query와 Cache

- [Waitlist Baseline Query Plan](experiments/WAITLIST_QUERY_BASELINE.md)
- [Waitlist Composite Index](experiments/WAITLIST_QUERY_COMPOSITE_INDEX.md)
- [운영 Waitlist Query 튜닝](experiments/OPERATIONAL_WAITLIST_QUERY.md)
- [Slot Redis Cache](experiments/SLOT_REDIS_CACHE.md)
- [Cache 포화 부하](experiments/SLOT_CACHE_SATURATION_2026-10-15.md)
- [DB Connection 분석](experiments/SLOT_CACHE_CONNECTION_ANALYSIS_2026-10-15.md)
- [조회와 예약 혼합 부하에서 Cache 효용](experiments/SLOT_CACHE_MIXED_LOAD.md)

### 부하 결과

- [k6 Spike Traffic](experiments/K6_SPIKE_TRAFFIC.md)
- [k6 반복 측정 결과](experiments/K6_REPEATED_RESULTS_2026-10-15.md)
- [장애 자동 대응 부하 검증](experiments/INCIDENT_LOAD.md)
- [로그인 시도 제한 전후 측정](experiments/LOGIN_ATTEMPT_LIMIT.md)
- [Backend 2대 전후 측정](experiments/BACKEND_HA.md)
- [원본 결과 안내](experiments/results/README.md)

## 문서 작성 원칙

- 코드와 문서가 다르면 실제 구현을 기준으로 문서를 갱신한다.
- 측정하지 않은 성능 수치나 보장하지 않는 동작을 추측해 적지 않는다.
- 계획은 계획으로, 검증된 결과는 결과로 명확히 구분한다.
- 같은 설명을 여러 문서에 복사하지 않고 대표 문서에 연결한다.
- 영구적인 기술 선택은 ADR, 재현 가능한 측정은 실험 문서에 기록한다.
- 작은 변경은 별도 보고서를 만들지 않는다. 중간 이상 규모 작업만
  [작업 문서 템플릿](templates/TASK_TEMPLATE.md)을 사용한다.

## 보관 문서

구현 전 분석과 완료된 구현 계획은 현재 문서와 섞이지 않도록 [archive](archive/README.md)에
보존한다. 보관 문서는 당시 판단 과정을 이해하기 위한 자료이며 현재 동작의 기준이 아니다.


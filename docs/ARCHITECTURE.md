# WaitFlow 아키텍처

## 시스템 경계

WaitFlow는 예약 플랫폼 전체가 아니라 취소 슬롯 회수와 재예약 경쟁을 다루는 Modular
Monolith다. 회원, 결제, 실제 Push 전송은 범위 밖이며 User는 Seed 데이터로 존재한다고
가정한다.

```text
Client / k6
    |
    v
Spring Boot Modular Monolith
    |-- Slot / Reservation / Waitlist
    |-- Notification / Transactional Outbox
    |-- Metrics / Error handling
    |
    +--> PostgreSQL 17  (도메인 상태의 Source of Truth)
    +--> Redis 7        (조회 Cache, 만료되는 예약 시도권)
    +--> RabbitMQ 4     (선택적 비동기 알림 전달)
    +--> Prometheus     (Metric 수집과 Rule 평가)
             |
             +--> Alertmanager (Grouping, Inhibition, 외부 Webhook)
```

하나의 애플리케이션 안에서도 도메인별 패키지 경계를 유지한다. 예약·대기 상태처럼 함께
커밋돼야 하는 변경은 로컬 DB Transaction으로 처리하고, 외부 인프라와의 경계는 실패
정책을 명시한다.

관리자 일정·예약·대기 변경은 도메인 변경과 같은 PostgreSQL Transaction에서 append-only
감사 로그를 저장한다. 따라서 실패하거나 Rollback된 변경은 운영 이력에 남지 않으며,
최근 이력 API는 Entity 대신 별도 Response DTO로 최대 50건을 제공한다.

## 목표 Business Invariant

일반 실행은 다음 조건을 항상 만족해야 한다.

```text
0 <= Slot.reservedCount <= Slot.capacity
Slot.reservedCount = 해당 Slot의 활성 RESERVED Reservation 수
동일 User + Slot의 활성 Reservation은 최대 1개
예약 취소와 Slot count 감소는 하나의 Transaction
```

동시성 제어가 없는 Baseline은 첫 두 조건이 어떻게 깨지는지 보여주는 실험 전용
구현이다. 일반 실행은 PostgreSQL 원자적 조건부 UPDATE를 기본으로 사용한다.

## 핵심 흐름

### 예약

```text
POST Reservation
  -> PostgreSQL 조건부 UPDATE(reserved_count < capacity)
  -> 영향받은 행이 1개일 때만 Reservation 생성
  -> 같은 Transaction COMMIT
  -> Slot Cache 무효화
```

선택적인 Idempotency Key와 Waitlist 연결도 Reservation 생성과 같은 Transaction에서
완료된다. 최종 capacity 판정은 Redis나 Client가 아니라 PostgreSQL이 수행한다.

### 취소와 빈자리 알림

기본 설정에서는 취소 커밋 이후 같은 프로세스에서 알림을 시뮬레이션한다. MQ 옵션을
켜면 취소와 Outbox row를 같은 Transaction에 저장하고 Poller가 RabbitMQ Publisher
Confirm을 받을 때까지 재시도한다. Poller는 짧은 Transaction으로 작업을 임대하고, 발행과
확인 대기는 Transaction 밖에서 하며, 임대 token이 일치할 때만 결과를 기록한다.

```text
Reservation CANCELED + Slot count 감소 + Outbox PENDING
                         |
                         v
              Poller -> RabbitMQ -> Consumer
                                      |
                                      v
                              WAITING -> NOTIFIED
                                      + Delivery PENDING
                                              |
                                              v
                                    Lease Worker -> Webhook
```

Outbox 전달 의미는 at-least-once다. 발행 성공과 `PUBLISHED` 커밋 사이의 장애는 중복
메시지를 만들 수 있으므로 Consumer는 UUID Event ID를 PostgreSQL Inbox에 원자적으로
선점한다. 같은 Event는 한 번만 후보를 선정하고, 같은 Slot의 서로 다른 Event는
transaction advisory lock으로 직렬화한다.

`WAITFLOW_NOTIFICATION_DELIVERY_ENABLED=true`이면 선정된 Waitlist를 `NOTIFIED`로
변경하는 Transaction 안에서 수신자별 Delivery Ledger도 `PENDING`으로 생성한다.
Event·Waitlist·Channel 조합의 unique constraint가 중복 작업을 방어하며, Claim token과
lease를 포함한 Worker가 `PENDING` 작업을 짧은 Transaction에서 선점한다. HTTP 호출은
Transaction 밖에서 실행하고, 결과는 token이 일치할 때만 `SENT`, 재시도 또는 `FAILED`로
반영한다. 만료 lease는 회수하며 Webhook에는 Delivery ID 기반 `Idempotency-Key`를
전달한다.

### 예약 일정 변경

```text
PATCH Reservation Slot
  -> Reservation FOR UPDATE
  -> source / target Slot을 ID 오름차순 FOR UPDATE
  -> target 정원 증가 + source 정원 감소 + Reservation 이동
  -> 같은 Transaction COMMIT
  -> source 빈자리 알림 + source / target Slot Cache 무효화
```

도착 Slot이 만석·마감 상태이거나 중복 예약이면 전체 Transaction을 롤백해 원래 예약을
보존한다. 단일 Slot 예약 생성은 원자적 조건부 UPDATE를 사용하지만, 두 Slot과 예약을 함께
바꾸는 일정 변경은 고정된 순서의 비관적 잠금을 사용한다.

## 데이터와 인프라의 권한

| 구성요소 | 책임 | 장애 정책 | 보장하지 않는 것 |
| --- | --- | --- | --- |
| PostgreSQL | 예약·Slot·Waitlist·Outbox 최종 상태, 로그인 Session과 시도 횟수 | 핵심 요청 실패 | 외부 메시지의 exactly-once |
| Flyway | PostgreSQL Schema Version과 Seed 적용 | Migration 실패 시 시작 중단 | 자동 Down Migration |
| Redis Slot Cache (기본 꺼짐) | 조회 부하 감소 | fail-open, DB fallback | 예약 가능 여부 결정 |
| Redis Hold | TTL이 있는 예약 시도권 | fail-closed, `503` | 확정 전 capacity 보장 |
| RabbitMQ | 알림 작업 분리, retry/DLQ | Outbox에 보존 후 재시도 | DB와 MQ의 단일 Transaction |
| Prometheus/Grafana | 실험 관찰과 시각화 | 핵심 기능과 분리 | 장기 Metric 보관 |
| Alertmanager | 경보 Grouping·Inhibition·Webhook 전달 | 핵심 기능과 분리 | 외부 Receiver 가용성 |

세부 결정은 다음 ADR에 기록한다.

- [ADR 001: 기본 예약 동시성 전략](decisions/001-default-reservation-concurrency-strategy.md)
- [ADR 002: PostgreSQL Source of Truth와 Redis 경계](decisions/002-postgresql-source-of-truth.md)
- [ADR 003: 빈자리 알림 전달과 Transactional Outbox](decisions/003-vacancy-notification-delivery.md)
- [ADR 004: Flyway 기반 Versioned Database Migration](decisions/004-versioned-database-migrations.md)
- [ADR 005: 예약 일정 변경의 Transaction과 Lock 순서](decisions/005-transactional-reservation-reschedule.md)
- [ADR 006: 비밀번호 반복 대입 제한](decisions/006-login-attempt-limit.md)
- [ADR 007: Backend 2대와 로그인 상태 공유](decisions/007-shared-login-state-for-two-backends.md)

Database Schema는 V1부터 순서가 고정된 Flyway Migration으로 관리한다. 기존
`schema.sql` 기반 Database는 운영자의 명시적인 1회 설정으로 현재 Schema에 해당하는
V5에 Baseline하고 이후 Version만 적용한다. 자동 Baseline은 기본 비활성화한다.
Hibernate는 Schema 생성 대신 `ddl-auto=validate`로 Mapping 불일치를 시작 시점에
차단한다. 세부 운영 규칙은 [Database Migration](DATABASE_MIGRATIONS.md)에 기록한다.

## Backend 2대

nginx가 `backend-1`, `backend-2`에 번갈아 보낸다. 로그인 Session과 로그인 시도 횟수는 PostgreSQL에 있어
어느 서버가 받아도 같다. 백그라운드 작업은 서버마다 돌지만 행 Lock, 임대 시간, advisory lock으로 한 건을
한 서버만 처리한다. 연결하지 못한 요청은 다른 서버로 넘기고, 이미 전달한 `POST`는 두 번 처리될 수 있어
넘기지 않는다. 장애 때의 실측은 [Backend 2대 전후 측정](experiments/BACKEND_HA.md)에 있다.

## Query와 Index 결정

운영 알림은 Slot 지정 대기와 조건 대기를 하나의 `OR` Query로 읽지 않는다. 두 Query를
각각 100행으로 제한하고 애플리케이션에서 FIFO 순서로 병합한다.

- Slot 지정: `(slot_id, status, created_at)`
- 조건 대기: `(lower(service_name), status, created_at, available_from, available_until)`
  부분 Index

동등 조건을 앞에, `ORDER BY ... LIMIT`에 필요한 `created_at`을 범위 조건보다 앞에 둔다.
100만 행 실험에서 기존 `Seq Scan + Sort`가 두 개의 제한된 `Index Scan`으로 바뀐 것이
선택 근거다. 상세 실행 계획은
[운영 Waitlist Query 실험](experiments/OPERATIONAL_WAITLIST_QUERY.md)에 기록한다.

## 왜 Modular Monolith인가

현재 문제는 Slot, Reservation, Waitlist 상태를 하나의 PostgreSQL Transaction으로
일관되게 변경하는 것이 핵심이다. 서비스 분리는 이 작은 범위에 네트워크 실패, 분산
Transaction, 배포·관측 복잡도를 추가하지만 독립 확장 이점은 아직 작다. 따라서 코드
경계는 패키지로 유지하고 실제 부하나 조직 경계가 분리를 요구할 때만 재평가한다.

## 현재 한계

- Redis Hold는 capacity를 보장하는 좌석 Hold가 아니라 예약 시도권이다.
- 외부 Webhook URL의 발급·순환과 전달 SLO는 배포 환경에서 결정해야 한다.
- DLQ 재처리는 원인 확인 후 운영자가 실행하는 수동 절차가 기본이다. 자동 재처리는 기본 꺼짐이며
  일시적 장애만 대상으로 메시지별 횟수를 제한한다.
- 일반 사용자 API는 서버 Session의 사용자만 사용한다. 자세한 내용은
  [사용자 로그인](USER_LOGIN.md)에 정리한다.
- Backend만 2대다. nginx, PostgreSQL, Redis, RabbitMQ는 1대이며 멈추면 그 기능도 멈춘다. 모두 한 PC에서
  돌기 때문에 PC가 멈추는 경우는 막지 못한다.
- Actuator 접근 제어와 Grafana 비밀번호 정책은 배포 환경에서 추가해야 한다.
- 성능 수치는 로컬 단일 장비 결과이며 운영 성능 보장이 아니다.
- 포트폴리오용 Seed가 V6에 포함되어 있어 실제 회원 시스템 연결 시 분리가 필요하다.

성능 수치의 재현과 비교 방식은
[실험 프로토콜](experiments/EXPERIMENT_PROTOCOL.md)을 기준으로 한다.

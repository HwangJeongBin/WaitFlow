# 실제 알림 전달 파이프라인 설계

> **보관 문서**: 실제 알림 전달 기능의 구현 전 설계와 단계별 계획을 보존한다. 현재 운영
> 동작은 [비동기 알림](../ASYNC_NOTIFICATION.md),
> [Transactional Outbox](../TRANSACTIONAL_OUTBOX.md),
> [관측성](../OBSERVABILITY.md)을 우선한다.
>
> 구현 상태 (2026-10-19): Event 계약, Consumer Inbox, Delivery Ledger, Lease Worker,
> Webhook Provider, 관측성과 전체 E2E까지 네 단계 구현을 완료했다.

## 1. 목적

현재 WaitFlow는 예약 취소 이벤트를 Transactional Outbox와 RabbitMQ로 전달하고,
Consumer가 대상 Waitlist를 `WAITING -> NOTIFIED`로 변경한 뒤 로그로 알림을
시뮬레이션한다.

다음 구현은 이 흐름 뒤에 실제 HTTP Webhook 전달을 추가한다. 목표는 단순 HTTP 호출이
아니라 다음 상태와 실패 경계를 코드와 PostgreSQL에 명시하는 것이다.

```text
Vacancy Event
  -> 중복 Event 차단
  -> Waitlist NOTIFIED + Delivery PENDING 원자 저장
  -> Delivery Worker가 작업 선점
  -> DB Transaction 밖에서 Webhook 호출
  -> SENT / 재시도 / FAILED 기록
```

## 2. 설계 시작 시점의 문제

### 2.1 외부 알림이 없다

`NotificationService`는 대상 Waitlist를 `NOTIFIED`로 바꾸고 로그만 기록한다. 실제 외부
시스템 호출 결과, 시도 횟수, 최종 실패 상태는 남지 않는다.

### 2.2 동시 중복 Message의 처리 효과가 한 번이라고 보장되지 않았다

순차적으로 같은 RabbitMQ Message를 처리하면 첫 처리 후 Waitlist가 `NOTIFIED`가 되어
다음 조회에서 제외된다. 하지만 두 Consumer Transaction이 동시에 시작하면 둘 다 같은
`WAITING` 행을 조회할 수 있다. 현재 Candidate Query에는 Event 단위 중복 방지나 Slot
단위 직렬화가 없었다. 1단계 구현에서 `notification_inbox`와 PostgreSQL advisory
transaction lock을 추가해 이 문제를 해결했다.

### 2.3 외부 HTTP 호출을 Waitlist Transaction 안에서 수행하면 안 된다

Webhook 응답을 기다리는 동안 Waitlist Transaction과 DB Connection을 유지하면 외부
시스템 지연이 내부 Transaction 시간을 늘린다. Provider 성공 뒤 DB Commit이 실패하면
호출 결과를 복구할 근거도 부족하다.

## 3. 범위

### 포함

- Vacancy Event 식별자
- Consumer Inbox 기반 Event 중복 처리 방지
- 같은 Slot의 서로 다른 Vacancy Event 직렬화
- Waitlist 상태 변경과 Notification Delivery 생성의 원자적 저장
- PostgreSQL 기반 Delivery 상태와 재시도
- 짧은 Claim/Lease Transaction
- HTTP Webhook Provider
- 중복 전송에 대비한 Provider Idempotency Key
- Metric, Dashboard, Alert
- 실제 HTTP Server를 사용한 통합 테스트

### 제외

- SMS, 이메일, 모바일 Push 업체 직접 연동
- User 연락처 관리
- 외부 Provider와 PostgreSQL 사이의 exactly-once 보장
- 관리자 UI
- 자동 FAILED 재처리 API
- 여러 Channel 우선순위와 사용자 수신 설정

현재 단계에서는 Channel 필드를 두되 `WEBHOOK` 하나만 구현한다.

## 4. 핵심 설계 결정

### 4.1 Cancellation마다 UUID Event ID를 생성한다

`ReservationCanceledEvent`에 `eventId`, `slotId`, `occurredAt`을 포함한다.

```text
ReservationService.cancel
  -> ReservationCanceledEvent(UUID eventId, long slotId, OffsetDateTime occurredAt)
```

같은 Event ID를 다음 경계 전체에서 유지한다.

```text
Spring Transaction Event
  -> notification_outbox.event_id
  -> RabbitMQ Message.eventId
  -> notification_inbox.event_id
  -> notification_deliveries.event_id
```

Outbox의 auto-increment PK를 Message ID로 직접 쓰지 않는 이유는 MQ가 꺼진 동기 모드도
동일한 Event 계약을 사용하기 위해서다. UUID는 예약 취소 Transaction에서 생성하고
Outbox row와 함께 Commit된다.

### 4.2 RabbitMQ Payload를 Versioned JSON으로 변경한다

현재 `slotId` 문자열 대신 다음 Message를 사용한다.

```json
{
  "version": 1,
  "eventId": "56eb5cc8-4253-4c53-9bbc-86f9d9303b72",
  "slotId": 1,
  "occurredAt": "2026-10-19T04:30:00Z"
}
```

- AMQP `messageId`에도 `eventId` 문자열을 설정한다.
- Content-Type은 `application/json`이다.
- Consumer가 지원하지 않는 version을 받으면 처리하지 않고 예외를 발생시켜 기존
  retry/DLQ 정책에 맡긴다.
- `eventId`는 Consumer idempotency key이고 `slotId`는 처리 대상이다.

### 4.3 Consumer Inbox를 같은 DB Transaction에 저장한다

새 테이블 `notification_inbox`의 PK를 `event_id`로 둔다.

```sql
INSERT INTO notification_inbox (event_id, slot_id, processed_at)
VALUES (:eventId, :slotId, CURRENT_TIMESTAMP)
ON CONFLICT (event_id) DO NOTHING;
```

처리 순서:

1. `insertIfAbsent` 결과가 1이면 최초 처리다.
2. 결과가 0이면 기존 row의 `slot_id`를 확인한다.
3. 같은 `eventId + slotId`면 이미 완료한 Event이므로 아무 상태도 바꾸지 않고 성공
   반환한다.
4. 같은 Event ID인데 Slot이 다르면 잘못된 Message로 보고 예외를 발생시킨다.

Inbox INSERT, Waitlist 전이, Delivery INSERT는 하나의 Transaction이다. 중간 실패 시
Inbox row도 Rollback되므로 Rabbit retry가 Event를 다시 처리할 수 있다. 별도
`PROCESSING` 상태와 정리 Job은 필요하지 않다.

동시에 같은 Event를 처리하면 unique constraint에서 한 Transaction이 먼저 Commit한다.
다른 Transaction은 conflict 결과를 받은 뒤 duplicate로 종료한다.

### 4.4 같은 Slot의 서로 다른 Event는 PostgreSQL Advisory Lock으로 직렬화한다

Event ID가 다르더라도 같은 Slot의 두 취소가 동시에 소비되면 현재 Query가 같은
`WAITING` 후보를 선택할 수 있다. 이를 막기 위해 Inbox 선점 후 다음 transaction-level
lock을 획득한다.

```sql
SELECT 1 FROM pg_advisory_xact_lock(
    hashtextextended('waitflow:vacancy-notification:' || :slotId, 0)
);
```

- 같은 Slot Event만 직렬화한다.
- 서로 다른 Slot은 동시에 처리할 수 있다.
- 두 번째 Event는 첫 Transaction Commit 후 최신 `WAITING` 후보를 다시 조회한다.
- Transaction 종료 시 PostgreSQL이 lock을 자동 해제한다.
- Hold 확정용 advisory lock과 prefix가 달라 lock namespace 충돌 가능성을 낮춘다.

Candidate Query 전체를 `FOR UPDATE SKIP LOCKED`로 바꾸지 않는 이유는 Slot 후보와 조건
후보를 각각 조회한 뒤 전역 FIFO로 병합하는 현재 구조를 유지하기 위해서다. 두 Query에서
최대 200행을 잠그고 최종 100행만 선택하는 부작용도 피한다.

### 4.5 Waitlist 전이와 Delivery 생성은 같은 Transaction이다

최초 Event 처리 Transaction에서 각 선정 대상에 대해 다음 두 변경을 수행한다.

```text
Waitlist: WAITING -> NOTIFIED
NotificationDelivery: 없음 -> PENDING
```

둘 중 하나라도 실패하면 전체가 Rollback된다. 이를 통해 `NOTIFIED`인데 전달 작업이 없는
상태를 만들지 않는다.

Delivery에는 다음 unique constraint를 둔다.

```text
UNIQUE (event_id, waitlist_id, channel)
```

Inbox가 Event 전체 중복을 막고 이 constraint가 수신자별 중복 작업을 한 번 더 방어한다.

### 4.6 Webhook은 Delivery Transaction 밖에서 호출한다

Worker는 다음 세 단계로 나눈다.

```text
1. 짧은 DB Transaction: PENDING 작업을 PROCESSING으로 Claim
2. Transaction 밖: HTTP Webhook 호출
3. 짧은 DB Transaction: SENT 또는 retry/FAILED 기록
```

Provider 지연 동안 row lock이나 DB Connection을 유지하지 않는다.
Claim한 배치는 Java 21 virtual thread로 병렬 호출해 앞선 느린 요청 때문에 뒤쪽 작업의
lease가 호출 시작 전에 만료되지 않도록 한다.

### 4.7 Claim Token과 Lease를 사용한다

Worker가 작업을 Claim할 때 `claim_token`과 `lease_until`을 저장한다.

```text
PENDING
  -> PROCESSING(attempts + 1, claimToken, leaseUntil)
```

결과 반영 SQL은 `id + PROCESSING + claim_token`이 모두 일치할 때만 상태를 변경한다.
Worker가 중단되어 lease가 만료되면 Recovery Job이 작업을 다시 `PENDING`으로 돌리고
token을 제거한다. 늦게 돌아온 이전 Worker는 token이 달라 결과를 덮어쓸 수 없다.

외부 Provider가 성공했지만 Worker가 `SENT`를 Commit하기 전에 중단되면 재호출 가능성이
남는다. 따라서 Webhook 요청에 다음 header를 보낸다.

```http
Idempotency-Key: waitflow-notification-{deliveryId}
```

WaitFlow는 at-least-once 호출을 제공한다. 최종 외부 효과를 한 번으로 만들려면 Provider가
이 키를 기준으로 중복 요청을 흡수해야 한다.

## 5. 목표 처리 흐름

### 5.1 MQ 활성화 경로

```text
DELETE Reservation
  -> ReservationService.cancel
  -> ReservationCanceledEvent(eventId, slotId, occurredAt)
  -> BEFORE_COMMIT NotificationOutboxEvent PENDING
  -> PostgreSQL COMMIT

NotificationOutboxPublisher
  -> RabbitMQ JSON Message(eventId, slotId, occurredAt)
  -> Publisher Confirm
  -> Outbox PUBLISHED

RabbitVacancyNotificationConsumer
  -> NotificationService.notifyWaitingUsers(message)
  -> Inbox INSERT-if-absent
  -> Slot advisory transaction lock
  -> Slot/Condition Candidate 조회와 FIFO 병합
  -> Waitlist NOTIFIED
  -> NotificationDelivery PENDING
  -> COMMIT
  -> Rabbit Listener ACK

NotificationDeliveryJob
  -> Delivery Claim(PROCESSING + token + lease)
  -> COMMIT
  -> WebhookNotificationProvider.send
  -> 성공: SENT
  -> 재시도 가능 실패: PENDING + nextAttemptAt
  -> 최종/비재시도 실패: FAILED
```

### 5.2 MQ 비활성화 경로

```text
Reservation cancel COMMIT
  -> AFTER_COMMIT SynchronousVacancyNotificationDispatcher
  -> 동일 NotificationService(eventId, slotId)
  -> Inbox + Waitlist NOTIFIED + Delivery PENDING
  -> Delivery Worker
```

MQ 사용 여부와 관계없이 Waitlist 선정 이후 흐름은 동일하다.

## 6. 데이터 모델

### 6.1 `notification_outbox` 변경

| 컬럼 | 타입 | 규칙 | 목적 |
|---|---|---|---|
| `event_id` | UUID | NOT NULL, UNIQUE | 동기/MQ 공통 Vacancy Event ID |

기존 row가 있을 수 있으므로 Migration은 기존 row에 UUID를 backfill한 뒤 NOT NULL과
unique constraint를 적용한다. 신규 Entity는 애플리케이션에서 생성한 Event ID를 항상
전달한다.

### 6.2 `notification_inbox`

| 컬럼 | 타입 | 규칙 | 목적 |
|---|---|---|---|
| `event_id` | UUID | PK | Consumer 중복 방지 |
| `slot_id` | BIGINT | NOT NULL, FK slots | payload 일치 검증 |
| `processed_at` | TIMESTAMPTZ | NOT NULL | 처리 이력 |

Inbox row는 Consumer의 영구 idempotency 근거이므로 Outbox cleanup과 연결된 FK를 두지
않는다. 초기 구현에서는 자동 정리하지 않는다. 보존 정책은 Event 재전달 가능 기간을
정한 뒤 별도 Migration/Job으로 추가한다.

### 6.3 `notification_deliveries`

| 컬럼 | 타입 | 규칙 | 목적 |
|---|---|---|---|
| `id` | BIGINT | PK, identity | Delivery 및 Provider idempotency ID |
| `event_id` | UUID | NOT NULL | 원인 Vacancy Event |
| `waitlist_id` | BIGINT | NOT NULL, FK waitlists | 알림 대상 대기 등록 |
| `user_id` | BIGINT | NOT NULL, FK users | 수신 사용자 snapshot |
| `slot_id` | BIGINT | NOT NULL, FK slots | 빈자리 Slot snapshot |
| `channel` | VARCHAR(20) | `WEBHOOK` | 전달 Channel |
| `status` | VARCHAR(20) | PENDING/PROCESSING/SENT/FAILED | 현재 상태 |
| `attempts` | INTEGER | >= 0 | 실제 Provider 호출 시작 횟수 |
| `next_attempt_at` | TIMESTAMPTZ | NOT NULL | 다음 Claim 가능 시각 |
| `claim_token` | UUID | PROCESSING에서만 값 존재 | 오래된 Worker 결과 차단 |
| `lease_until` | TIMESTAMPTZ | PROCESSING에서만 값 존재 | Worker 장애 회수 시각 |
| `occurred_at` | TIMESTAMPTZ | NOT NULL | Webhook에 전달할 Event 발생 시각 snapshot |
| `created_at` | TIMESTAMPTZ | NOT NULL | 작업 생성 시각 |
| `sent_at` | TIMESTAMPTZ | SENT에서만 값 존재 | 전달 성공 시각 |
| `failed_at` | TIMESTAMPTZ | FAILED에서만 값 존재 | 최종 실패 시각 |
| `last_error` | VARCHAR(500) | nullable | 마지막 실패 원인 |

Constraint:

```text
UNIQUE (event_id, waitlist_id, channel)
attempts >= 0
PROCESSING <-> claim_token/lease_until 존재
SENT <-> sent_at 존재
FAILED <-> failed_at 존재
```

Index:

```sql
-- Claim 대상
(next_attempt_at, created_at, id) WHERE status = 'PENDING'

-- 만료 Lease 회수
(lease_until, id) WHERE status = 'PROCESSING'

-- 사용자/Waitlist 전달 이력 조회를 위한 기반
(waitlist_id, created_at DESC)
```

첫 구현에는 Delivery 조회 API를 추가하지 않지만 운영 확인과 향후 API를 위해 마지막
Index를 둔다.

## 7. 상태 머신

```text
PENDING
  -> PROCESSING                Worker Claim, attempts + 1

PROCESSING
  -> SENT                      Provider 2xx
  -> PENDING                   재시도 가능한 실패 + backoff
  -> FAILED                    비재시도 실패 또는 max attempts 도달
  -> PENDING                   lease 만료 Recovery
```

허용하지 않는 전이:

- `SENT -> PENDING`
- `FAILED -> PENDING` 자동 전이
- token이 다른 Worker의 `PROCESSING -> *`

FAILED 수동 재처리는 이번 범위 밖이다. 상태와 실패 원인은 보존한다.

## 8. Retry 정책

초기 기본값:

```text
batch-size: 50
poll-interval: 1s
lease-duration: 30s
max-attempts: 5
retry-base-delay: 1s
retry-max-delay: 1m
connect-timeout: 1s
read-timeout: 3s
```

분류:

| 결과 | 처리 |
|---|---|
| HTTP 2xx | `SENT` |
| timeout / 연결 오류 | 재시도, max attempts 뒤 `FAILED` |
| HTTP 408 / 429 | 재시도 |
| HTTP 5xx | 재시도 |
| 그 외 HTTP 4xx | 즉시 `FAILED` |
| 응답 파싱/내부 예상 외 오류 | 재시도, max attempts 뒤 `FAILED` |

Backoff는 기존 Outbox와 같은 지수 증가 방식을 사용하고 최대 1분으로 제한한다. 첫
구현에서는 jitter와 `Retry-After` 해석을 넣지 않는다.

## 9. Webhook 계약

Request:

```http
POST {configuredWebhookUrl}
Content-Type: application/json
Idempotency-Key: waitflow-notification-1001
X-WaitFlow-Event-Id: 56eb5cc8-4253-4c53-9bbc-86f9d9303b72
```

```json
{
  "version": 1,
  "type": "VACANCY_AVAILABLE",
  "deliveryId": 1001,
  "eventId": "56eb5cc8-4253-4c53-9bbc-86f9d9303b72",
  "waitlistId": 21,
  "userId": 7,
  "slotId": 1,
  "occurredAt": "2026-10-19T04:30:00Z"
}
```

Provider의 response body는 해석하지 않고 status code만 사용한다. URL과 optional auth
token은 환경변수로 받으며 로그에 출력하지 않는다.

```text
WAITFLOW_NOTIFICATION_DELIVERY_ENABLED=false
WAITFLOW_NOTIFICATION_DELIVERY_SCHEDULING_ENABLED=true
WAITFLOW_NOTIFICATION_WEBHOOK_URL=
WAITFLOW_NOTIFICATION_WEBHOOK_TOKEN=
```

기본값은 `false`로 두어 외부 URL이 없는 현재 로컬 실행과 테스트를 깨뜨리지 않는다.
Delivery 기능이 비활성화된 경우 기존 simulation log 동작을 유지하고 Delivery row를
생성하지 않는다. 활성화된 경우에만 PENDING 저장과 Worker가 함께 활성화되어, 처리되지
않는 PENDING row가 기본 설정에서 쌓이지 않게 한다.

## 10. 클래스 책임

새 클래스 이름은 구현 시 다음 경계를 따른다.

| 클래스 | 책임 |
|---|---|
| `VacancyNotificationMessage` | RabbitMQ JSON 계약 |
| `NotificationInbox` / `NotificationInboxRepository` | Event 중복 처리 방지와 payload 검증 |
| `NotificationSlotLock` | Slot 단위 advisory transaction lock |
| `NotificationDelivery` / `NotificationDeliveryStatus` | Delivery 상태 머신 |
| `NotificationDeliveryRepository` | PENDING Claim, 결과 반영, lease recovery |
| `NotificationDeliveryCreationService` | Waitlist 대상별 PENDING 생성 |
| `NotificationDeliveryClaimService` | 짧은 Claim Transaction |
| `NotificationDeliveryResultService` | SENT/retry/FAILED의 짧은 Transaction |
| `NotificationDeliveryJob` | Claim → 외부 호출 → 결과 기록 orchestration |
| `NotificationProvider` | 외부 전달 port |
| `WebhookNotificationProvider` | HTTP 구현 |
| `NotificationDeliveryMetrics` | counter/timer/gauge |

`NotificationService`는 다음까지만 책임진다.

```text
Inbox 선점
-> Slot lock
-> 후보 선정
-> Waitlist NOTIFIED
-> Delivery PENDING 생성
```

외부 HTTP, retry, lease는 담당하지 않는다.

## 11. Transaction 경계

### T1. 예약 취소

```text
Reservation CANCELED
+ Slot count 감소
+ Outbox PENDING(MQ ON)
COMMIT
```

변경 없음. Event ID만 함께 저장한다.

### T2. Vacancy Event 처리

```text
Inbox INSERT
+ Slot advisory lock
+ Waitlist NOTIFIED
+ Delivery PENDING(기능 ON)
COMMIT
```

이 Transaction이 성공한 뒤 Rabbit Listener가 ACK한다.

### T3. Delivery Claim

```text
PENDING -> PROCESSING
+ attempts
+ claimToken
+ leaseUntil
COMMIT
```

### Transaction 없음. Provider 호출

```text
HTTP POST Webhook
```

### T4. Delivery 결과

```text
WHERE id = ? AND status = PROCESSING AND claim_token = ?
-> SENT / PENDING / FAILED
COMMIT
```

### T5. Lease Recovery

```text
만료 PROCESSING
-> PENDING 또는 max attempts이면 FAILED
claimToken/leaseUntil 제거
COMMIT
```

## 12. 동시성과 장애별 결과

| 상황 | 기대 결과 |
|---|---|
| 같은 Rabbit Message 순차 중복 | Inbox conflict, 두 번째는 no-op |
| 같은 Rabbit Message 동시 중복 | Inbox PK가 한 Transaction만 통과시킴 |
| 같은 Slot의 다른 Event 동시 처리 | Slot advisory lock으로 FIFO 후보 선정 직렬화 |
| Consumer가 Waitlist 변경 중 실패 | Inbox/Waitlist/Delivery 전부 Rollback, Rabbit retry |
| Provider timeout | Delivery 재시도 예약, Waitlist는 NOTIFIED 유지 |
| Provider 400 | Delivery FAILED, 자동 재시도 없음 |
| Provider 500 | 지수 backoff, max attempts 뒤 FAILED |
| Worker가 Claim 뒤 종료 | lease 만료 후 Recovery |
| Provider 성공 뒤 Worker 종료 | 같은 Delivery가 재호출될 수 있음; Idempotency-Key로 downstream 중복 억제 |
| 결과 기록이 늦은 기존 Worker | claim token 불일치로 최신 상태를 덮어쓰지 못함 |
| Redis 장애 | Delivery 흐름과 무관; 기존 Cache/Hold 정책 유지 |
| RabbitMQ 장애 | Outbox PENDING 유지; Delivery는 Message 도착 전 생성되지 않음 |

## 13. Metric과 Alert

### Metric

```text
waitflow.notification.delivery.attempts{outcome=sent|retry|failed,reason=...}
waitflow.notification.delivery.duration{outcome=sent|retry|failed}
waitflow.notification.delivery.pending
waitflow.notification.delivery.processing
waitflow.notification.delivery.oldest.pending.age.seconds
```

`reason`은 `timeout`, `connection`, `http_4xx`, `http_5xx`, `internal`처럼 종류가 제한된
값만 사용한다. URL, User ID, Slot ID, Delivery ID는 tag에 넣지 않는다.

### 초기 Alert

```text
pending > 100 for 10m                   warning
oldest pending age > 300s for 5m        critical
expired PROCESSING lease 발견           warning
FAILED 증가량 > 0 for 5m                warning
```

정확한 임계값은 로컬 실패/부하 테스트 결과를 보고 조정한다. 기존 Outbox Alert와 같은
`component=notification-delivery` label을 사용해 별도 component로 구분한다.

## 14. 테스트 설계

### Domain Unit

- 허용된 상태 전이
- SENT/FAILED terminal 상태
- retry delay와 max attempts
- error message 500자 제한
- token 불일치 결과 반영 거부

### PostgreSQL Integration

- 같은 Event의 순차 중복이 Waitlist/Delivery를 추가 변경하지 않음
- 같은 Event의 동시 중복이 Delivery 한 건으로 수렴
- 같은 Slot의 서로 다른 Event가 같은 Waitlist를 중복 선택하지 않음
- Waitlist NOTIFIED와 Delivery PENDING 중 하나가 실패하면 함께 Rollback
- 여러 Worker가 `SKIP LOCKED` Claim 시 같은 Delivery를 가져가지 않음
- lease 만료 작업 회수
- 오래된 Worker token으로 상태 변경 불가

### Webhook Integration

JDK의 로컬 `HttpServer`를 사용해 별도 외부 서비스나 유료 Provider 없이 검증한다.

- 2xx -> SENT
- 500, 500, 204 -> attempts 3, 최종 SENT
- timeout -> retry
- 400 -> 즉시 FAILED
- 같은 Delivery retry에서 `Idempotency-Key`가 동일함
- body의 event/waitlist/user/slot ID가 저장된 작업과 일치함

### Failure / E2E

- RabbitMQ duplicate delivery를 실제 queue에 두 번 넣어 Inbox 검증
- Provider 중단 중에도 Consumer는 ACK하고 Delivery PENDING을 보존
- Provider 복구 뒤 Worker가 SENT로 전환
- 취소 -> Outbox -> RabbitMQ -> Waitlist -> Delivery -> Webhook 전체 여정

## 15. Migration과 기존 데이터

구현 커밋 경계와 이미 적용된 Migration의 불변성을 맞추기 위해 두 Version으로 나눈다.

```text
V7__add_notification_event_inbox.sql
V8__add_notification_delivery_jobs.sql
```

V7은 다음을 수행한다.

1. `notification_outbox.event_id` 추가와 기존 row backfill
2. `notification_outbox.occurred_at` 추가와 기존 `created_at` backfill
3. NOT NULL + UNIQUE 적용
4. `notification_inbox` 생성

V8은 Delivery Ledger 구현 시 다음을 수행한다.

1. `notification_deliveries` 생성
2. 상태 check와 수신자별 unique constraint 생성
3. Claim, lease recovery, Waitlist history index 생성

이미 배포된 Migration은 수정하지 않는다. PostgreSQL 17에서 Fresh DB와 V5 baseline
Upgrade 경로를 `FlywayMigrationIntegrationTest`로 검증한다.

## 16. 구현 순서와 커밋 경계

### Commit 1. Event 계약과 Consumer Inbox

- Event ID 생성 및 Outbox 저장
- JSON Rabbit Message
- Inbox table/repository
- Slot advisory lock
- 순차/동시 duplicate test

완료 조건:

```text
같은 Event가 순차·동시에 전달되어도 Waitlist 상태와 알림 대상 집계가 한 번만 변경된다.
```

권장 커밋 메시지:

```text
feat: make vacancy notification consumption idempotent
```

### Commit 2. Delivery Ledger

- Delivery entity/status/repository
- Waitlist NOTIFIED와 PENDING 원자 저장
- 상태 머신과 constraint test

완료 조건:

```text
Delivery 기능 ON에서 NOTIFIED Waitlist마다 PENDING 작업이 정확히 하나 존재한다.
```

권장 커밋 메시지:

```text
feat: persist notification delivery jobs atomically
```

### Commit 3. Lease Worker와 Webhook Provider

- Claim/result/recovery service
- scheduler
- HTTP Provider
- retry 분류와 integration test

완료 조건:

```text
Provider 2xx/4xx/5xx/timeout과 Worker 중단 경계가 상태 머신대로 수렴한다.
```

권장 커밋 메시지:

```text
feat: deliver vacancy notifications through webhooks
```

### Commit 4. Observability와 전체 E2E

- Metric/Grafana/Prometheus Alert
- RabbitMQ + Webhook E2E
- README와 운영 문서

완료 조건:

```text
전달 적체·실패를 Dashboard와 Alert에서 확인하고 전체 흐름을 자동 검증한다.
```

권장 커밋 메시지:

```text
feat: observe notification delivery health
```

## 17. 구현 중 지켜야 할 불변식

```text
한 eventId는 최대 한 번만 Waitlist 후보 선정을 수행한다.

Delivery 기능 ON에서는:
NOTIFIED로 전환된 각 대상
  <-> 같은 Event의 PENDING/PROCESSING/SENT/FAILED Delivery 정확히 한 건

Provider HTTP 호출 중에는 PostgreSQL Transaction을 열어 두지 않는다.

SENT와 FAILED는 자동으로 다른 상태로 전이하지 않는다.

Worker 결과는 자신이 보유한 claimToken으로만 반영한다.

외부 전달은 at-least-once이며 exactly-once라고 표현하지 않는다.
```

## 18. 구현 시작 전 최종 선택

이 설계는 다음 기본값을 채택한다.

- 실제 Channel: Webhook 하나
- 외부 전달: 기본 비활성화
- Event 중복 방지: PostgreSQL Inbox
- 같은 Slot Event 경쟁: PostgreSQL advisory transaction lock
- Provider 호출: DB Transaction 밖
- Worker 장애 회수: claim token + lease
- 외부 전달 의미: at-least-once
- Provider 중복 방지 계약: `Idempotency-Key`

Commit 1부터 Commit 4까지 구현되어 Consumer 중복, Delivery 원자 저장, 외부 전달,
Worker 장애 회수, 적체·실패 관측과 전체 E2E 경계가 닫혔다.

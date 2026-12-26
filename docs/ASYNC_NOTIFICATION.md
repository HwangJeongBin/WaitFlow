# RabbitMQ 비동기 빈자리 알림

## 목적

예약 취소 응답과 대기자 알림 처리를 분리하되, PostgreSQL 커밋과 RabbitMQ 발행 사이의
이벤트 유실 구간을 Transactional Outbox로 제거한다.

기본값은 `WAITFLOW_NOTIFICATION_MQ_ENABLED=false`다. 이때는 예약 취소 커밋 뒤 기존
동기 시뮬레이션을 실행하므로 RabbitMQ 없이도 애플리케이션을 사용할 수 있다. 값을
`true`로 바꾸면 취소 Transaction 안에서 Outbox row를 저장하고 별도 Poller가 이를
RabbitMQ에 발행한다.

## 메시지 흐름

```text
예약 취소 Transaction
  -> Reservation/Slot 변경
  -> ReservationCanceledEvent
  -> notification_outbox PENDING 저장(BEFORE_COMMIT)
  -> 같은 PostgreSQL Transaction COMMIT

Outbox Poller
  -> 짧은 Transaction: 만기 PENDING row 선점(FOR UPDATE SKIP LOCKED)
     -> PUBLISHING + claim_token + lease_until
  -> DB Transaction 밖에서 RabbitMQ 발행 + 메시지별 Publisher Confirm
  -> 짧은 Transaction: claim_token이 일치할 때만 결과 기록
     -> 성공: PUBLISHED
     -> 실패: PENDING + 지수 Backoff

RabbitMQ Consumer
  -> NotificationService(REQUIRES_NEW)
  -> WAITING -> NOTIFIED + Delivery PENDING

Delivery Worker
  -> PENDING 작업 Claim + lease 저장
  -> DB Transaction 밖에서 Webhook 호출
  -> 2xx: SENT
  -> 408/429/5xx/연결 실패: 지수 Backoff 재시도
  -> 그 외 4xx 또는 최대 시도: FAILED
```

고객 Frontend는 활성 화면에서 15초 간격, Window Focus와 문서 Visible 복귀 시 사용자 Waitlist를
다시 조회한다. `WAITING → NOTIFIED` 전환을 관찰하면 `지금 예약 가능` 안내와 예약 동작을 표시한다.
이 화면 동기화는 RabbitMQ·Webhook 전달 성공 여부와 분리되며 PostgreSQL의 현재 상태를 조회한다.

Consumer에서 예외가 발생하면 500ms 간격을 시작으로 최대 3회 재시도한다. 이후에도
실패한 메시지는 `waitflow.notification.dlx` exchange를 거쳐
`waitflow.notification.vacancy.dlq`에 보관한다. Consumer는 UUID Event ID를
`notification_inbox`에 먼저 저장한다. 같은 Event ID의 순차·동시 중복은 Inbox primary
key로 한 번만 후보 선정까지 진행한다. 같은 Slot의 서로 다른 Event는 PostgreSQL
transaction advisory lock으로 직렬화한다.

실제 Webhook 전달은 별도 기능 플래그로 활성화한다. Worker는 claim token이 일치하는
결과만 반영하고, 만료된 lease를 회수한다. 외부 효과는 at-least-once이며 동일 Delivery의
재호출에는 같은 `Idempotency-Key`를 사용한다. Outbox Poller와 Delivery Worker가 서로를
막지 않도록 Spring Scheduler pool 기본 크기는 2다.

DLQ 재처리는 기본 비활성화된 `notificationdlq` Actuator Endpoint로 운영자가 소량씩
실행한다. 원래 Queue 재발행이 Confirm된 뒤에만 DLQ 메시지를 ACK한다. 상세 확인 및
복구 절차는 [`DLQ_OPERATIONS.md`](DLQ_OPERATIONS.md)에 기록한다.

## 로컬 실행

```powershell
docker compose up -d postgres redis rabbitmq
$env:WAITFLOW_NOTIFICATION_MQ_ENABLED='true'
$env:WAITFLOW_NOTIFICATION_DELIVERY_ENABLED='true'
$env:WAITFLOW_NOTIFICATION_WEBHOOK_URL='https://receiver.example/waitflow'
.\mvnw.cmd spring-boot:run
```

RabbitMQ Management UI는 `http://localhost:15672`이며 로컬 기본 계정은
`waitflow` / `waitflow`다.

## 전달 보장 경계

Broker가 중단돼도 예약 취소와 `PENDING` Outbox row는 같은 DB Transaction에
커밋된다. Poller는 발행이 확인될 때까지 재시도하므로 이전 직접 발행 구조의 이벤트
유실 구간이 사라진다.

다만 RabbitMQ 발행은 성공했지만 `PUBLISHED` 상태 커밋 전에 프로세스가 중단되면 같은
이벤트가 다시 발행될 수 있다. 따라서 전달 의미는 exactly-once가 아니라
at-least-once다. Consumer Inbox가 같은 Event의 중복 전달 부작용을 막는다.

구현 세부사항과 운영 설정은
[`TRANSACTIONAL_OUTBOX.md`](TRANSACTIONAL_OUTBOX.md)에 기록한다.

## 검증

- `RabbitVacancyNotificationIntegrationTest`: 실제 PostgreSQL/RabbitMQ를 거친 비동기 알림
- `DeadLetterReplayServiceTest`: Confirm 뒤 ACK, 실패 시 requeue, 최대 Batch 제한
- `RabbitMqFailureIntegrationTest`: Broker 중단 시 취소 커밋과 `PENDING` row 보존
- `NotificationOutboxIntegrationTest`: Transaction 원자성, 실패 Backoff, 재시도 성공
- `NotificationOutboxLeaseIntegrationTest`: 발행 중 종료, 임대 상실, 동시 실행, 라우팅 실패
- `NotificationServiceIntegrationTest`: 중복 소비의 멱등성
- `NotificationDeliveryWorkerIntegrationTest`: Claim/결과 Transaction과 만료 lease 회수
- `WebhookNotificationProviderTest`: HTTP 계약과 2xx/4xx/5xx/timeout 분류
- `RabbitVacancyNotificationIntegrationTest`: 취소부터 RabbitMQ와 실제 로컬 Webhook까지 E2E

전체 장애 시나리오는 [`FAILURE_TESTS.md`](FAILURE_TESTS.md)에 기록한다.

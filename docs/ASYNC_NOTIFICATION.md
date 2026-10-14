# RabbitMQ 비동기 빈자리 알림

## 목적

예약 취소 Transaction의 응답 시간과 대기자 알림 처리를 분리한다. 예약 취소가
커밋된 뒤 슬롯 ID를 RabbitMQ에 발행하고, 별도 Consumer가 `WAITING` 대기자를
`NOTIFIED`로 변경한다.

기본값은 `WAITFLOW_NOTIFICATION_MQ_ENABLED=false`다. 이때는 기존 동기 시뮬레이션을
유지하므로 RabbitMQ 없이도 애플리케이션을 실행할 수 있다. 값을 `true`로 바꾸면 같은
이벤트 리스너가 RabbitMQ Dispatcher를 선택한다.

## 메시지 흐름

```text
예약 취소 Transaction COMMIT
  -> ReservationCanceledEventListener(AFTER_COMMIT)
  -> waitflow.notification exchange (routing key: vacancy)
  -> waitflow.notification.vacancy queue
  -> RabbitVacancyNotificationConsumer
  -> NotificationService(REQUIRES_NEW)
  -> WAITING -> NOTIFIED
```

Consumer에서 예외가 발생하면 500ms 간격을 시작으로 최대 3회 재시도한다. 재시도 후에도
실패한 메시지는 `waitflow.notification.dlx` exchange를 거쳐
`waitflow.notification.vacancy.dlq`에 보관한다. 재처리 시 이미 `NOTIFIED`인 행은
조회 대상에서 제외되므로 동일 슬롯 메시지의 중복 소비에도 상태 변경은 멱등적이다.

## 로컬 실행

```powershell
docker compose up -d postgres redis rabbitmq
$env:WAITFLOW_NOTIFICATION_MQ_ENABLED='true'
.\mvnw.cmd spring-boot:run
```

RabbitMQ Management UI는 `http://localhost:15672`이며 로컬 기본 계정은
`waitflow` / `waitflow`다.

## 전달 보장 경계

현재 발행은 DB 커밋 이후 RabbitMQ에 직접 수행한다. 따라서 예약 취소는 알림 발행
실패와 독립적이지만, 커밋 직후 Broker가 중단되면 해당 이벤트는 로그만 남고 자동
복구되지 않는다. DB 변경과 메시지 발행 사이의 유실 구간을 제거하려면 다음 단계에서
Transactional Outbox와 재발행 Worker를 도입해야 한다.

Consumer 측은 메시지를 성공적으로 처리한 뒤 ACK하고, 처리 Transaction 실패 시
재시도/DLQ 정책을 적용한다.

## 검증

`RabbitVacancyNotificationIntegrationTest`가 PostgreSQL과 RabbitMQ Testcontainer를
기동해 다음을 검증한다.

- 예약 취소 API가 정상 커밋된다.
- 취소 이벤트가 RabbitMQ를 통해 소비된다.
- 대기 상태가 비동기로 `NOTIFIED`로 바뀌고 알림 시각이 기록된다.

# Transactional Outbox

## 해결하는 문제

기존 구조는 예약 취소 DB Transaction을 커밋한 뒤 RabbitMQ에 직접 발행했다. 두 작업
사이에 Broker가 중단되면 취소는 반영되지만 빈자리 이벤트는 복구할 근거 없이
사라졌다. Outbox는 도메인 변경과 발행할 이벤트를 PostgreSQL의 같은 Transaction에
기록해 이 dual-write 구간을 제거한다.

## 저장 모델과 상태 전이

`notification_outbox`는 이벤트 종류, 슬롯 ID, 시도 횟수, 다음 시도 시각, 마지막 오류를
보관한다.

```text
PENDING --발행/Confirm 성공--> PUBLISHED
   |
   +--실패--> PENDING(attempts + 1, nextAttemptAt 갱신)
```

예약 취소 Transaction이 롤백되면 Outbox row도 함께 롤백된다. 반대로 취소가 커밋되면
MQ 상태와 관계없이 재발행 가능한 `PENDING` row가 반드시 남는다.

## 발행과 동시성

Poller는 `next_attempt_at <= now()`인 row를 생성 순서로 읽는다. 조회 Query는
`FOR UPDATE SKIP LOCKED`를 사용하므로 여러 애플리케이션 인스턴스가 동시에 실행돼도
이미 다른 Worker가 선점한 row를 기다리지 않고 다음 작업을 처리한다.

발행 후 RabbitMQ Publisher Confirm을 받은 경우에만 `PUBLISHED`로 바꾼다. 실패하면
`1초 * 2^(attempts-1)` 지수 Backoff를 적용하며 기본 최대 지연은 1분이다.

## 완료 이벤트 정리

`PUBLISHED` 이벤트는 기본 7일 동안 보존한 뒤 1시간 간격으로 정리한다. 한 번의
Transaction에서 오래된 순서로 최대 1,000건만 삭제해 대량 삭제가 DB를 오래 점유하지
않도록 한다. 정리 Query도 `FOR UPDATE SKIP LOCKED`를 사용하므로 여러 인스턴스가
동시에 실행될 때 이미 선택된 row를 기다리지 않는다. `PENDING` 이벤트와 보존 기간이
지나지 않은 완료 이벤트는 삭제 대상이 아니다.

## 적체 관측

MQ 모드에서는 현재 `PENDING` 건수와 가장 오래된 `PENDING` 이벤트의 경과 시간을
Prometheus Gauge로 노출한다. 기본 경보 규칙은 100건을 초과한 상태가 10분 지속되거나,
가장 오래된 이벤트가 5분을 초과한 상태가 5분 지속될 때 발생한다. 일시적인 Broker
재연결과 지속적인 전달 정체를 구분하기 위해 즉시 경보하지 않는다.

## 전달 의미

Outbox는 at-least-once 전달이다. 발행 성공 직후 DB 커밋 전에 프로세스가 중단되면
`PENDING` row가 남아 중복 발행될 수 있다. Message의 UUID Event ID는 Consumer의
`notification_inbox` primary key로 선점되므로 같은 이벤트의 순차·동시 재처리가
Waitlist 상태와 Metric을 다시 변경하지 않는다.

## 설정

| 환경 변수 | 기본값 | 설명 |
| --- | --- | --- |
| `WAITFLOW_NOTIFICATION_MQ_ENABLED` | `false` | Outbox/RabbitMQ 경로 활성화 |
| `WAITFLOW_NOTIFICATION_OUTBOX_SCHEDULING_ENABLED` | `true` | Poller 실행 여부 |
| `WAITFLOW_NOTIFICATION_OUTBOX_BATCH_SIZE` | `100` | 한 Transaction의 최대 처리 건수 |
| `WAITFLOW_NOTIFICATION_OUTBOX_POLL_INTERVAL` | `1s` | Poll 간격 |
| `WAITFLOW_NOTIFICATION_OUTBOX_RETRY_BASE_DELAY` | `1s` | 첫 재시도 지연 |
| `WAITFLOW_NOTIFICATION_OUTBOX_RETRY_MAX_DELAY` | `1m` | 최대 재시도 지연 |
| `WAITFLOW_NOTIFICATION_OUTBOX_RETENTION` | `7d` | 완료 이벤트 보존 기간 |
| `WAITFLOW_NOTIFICATION_OUTBOX_CLEANUP_INTERVAL` | `1h` | 완료 이벤트 정리 간격 |
| `WAITFLOW_NOTIFICATION_OUTBOX_CLEANUP_BATCH_SIZE` | `1000` | 한 번에 삭제할 최대 건수 |

Outbox 적체 경보는 Alertmanager로 전달되며, 배포 환경에서 파일 Secret 기반 외부
Webhook을 선택적으로 활성화한다. DLQ는 반복 실패를 막기 위해 자동 재처리하지 않고
제한된 운영 Endpoint를 사용한다.

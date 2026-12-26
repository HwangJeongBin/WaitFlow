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
PENDING --가져오기--> PUBLISHING(claim_token, lease_until)
                          |
                          +--Confirm 성공----> PUBLISHED
                          +--발행 실패-------> PENDING(attempts + 1, next_attempt_at 갱신)
                          +--보내지 않음-----> PENDING(attempts 유지, 바로 처리 가능)
                          +--임대 만료-------> PENDING(attempts + 1, 바로 처리 가능)
```

예약 취소 Transaction이 롤백되면 Outbox row도 함께 롤백된다. 반대로 취소가 커밋되면
MQ 상태와 관계없이 재발행 가능한 `PENDING` row가 반드시 남는다.

## 발행과 동시성

Poller는 한 번의 실행을 세 단계로 나눈다.

1. **가져오기 Transaction.** 만료된 임대를 회수하고, `next_attempt_at <= now()`인 row를
   생성 순서로 최대 100건 선점해 `claim_token`과 `lease_until`을 기록한 뒤 커밋한다.
2. **발행.** Transaction 없이 채널 하나로 모두 보내고, 메시지별 Publisher Confirm을 공통
   기한 5초까지 기다린다.
3. **결과 기록 Transaction.** `claim_token`이 일치하는 row만 갱신한다.

조회 Query는 `FOR UPDATE SKIP LOCKED`를 사용하므로 여러 인스턴스가 동시에 실행돼도 이미
다른 Worker가 선점한 row를 기다리지 않는다. 브로커가 느려져도 DB 연결과 row 잠금은
가져오기와 결과 기록 동안에만 사용한다.

Confirm을 받고 반송되지 않은 메시지만 `PUBLISHED`로 바꾼다. Exchange에는 도착했지만
Queue로 라우팅되지 않은 메시지는 `mandatory` 반송으로 구분해 실패로 처리한다. 실패하면
`1초 * 2^(attempts-1)` 지수 Backoff를 적용하며 기본 최대 지연은 1분이다. 전송 예외가 나면
뒤의 메시지는 보내지 않고 바로 반납한다.

임대는 기본 3분이다. 작업자가 결과를 남기지 못하고 종료되면 임대가 끝난 뒤 다시
처리한다. 임대를 잃은 작업자가 늦게 남기는 결과는 `claim_token`이 달라 무시된다. 선택
이유는 [설계 문서](tasks/outbox-claim-publish.md)에 있다.

## 완료 이벤트 정리

`PUBLISHED` 이벤트는 기본 7일 동안 보존한 뒤 1시간 간격으로 정리한다. 한 번의
Transaction에서 오래된 순서로 최대 1,000건만 삭제해 대량 삭제가 DB를 오래 점유하지
않도록 한다. 정리 Query도 `FOR UPDATE SKIP LOCKED`를 사용하므로 여러 인스턴스가
동시에 실행될 때 이미 선택된 row를 기다리지 않는다. `PENDING`과 `PUBLISHING` 이벤트,
보존 기간이 지나지 않은 완료 이벤트는 삭제 대상이 아니다.

## 적체 관측

MQ 모드에서는 아직 발행되지 않은(`PENDING`과 `PUBLISHING`) 건수와 그중 가장 오래된
이벤트의 경과 시간을 Prometheus Gauge로 노출한다. `PUBLISHING`을 빼면 가져간 작업이
멈췄을 때 적체가 줄어든 것처럼 보이기 때문이다. `PUBLISHING` 건수는 따로도 노출하고,
처리 결과와 만료 임대 회수는 `waitflow.notification.outbox.events` Counter로 센다.

기본 경보 규칙은 100건을 초과한 상태가 10분 지속되거나, 가장 오래된 이벤트가 5분을 초과한 상태가 5분 지속될 때 발생한다. 일시적인 Broker
재연결과 지속적인 전달 정체를 구분하기 위해 즉시 경보하지 않는다.

## 전달 의미

Outbox는 at-least-once 전달이다. 브로커가 받은 뒤 확인이 유실되거나, 결과 기록 전에
프로세스가 중단되면 다시 발행한다. 메시지를 묶어서 보내므로 이때 중복은 **최대 배치
크기(기본 100건)**까지 생길 수 있다. Message의 UUID Event ID는 Consumer의
`notification_inbox` primary key로 선점되므로 같은 이벤트의 순차·동시 재처리가
Waitlist 상태와 Metric을 다시 변경하지 않는다.

## 설정

| 환경 변수 | 기본값 | 설명 |
| --- | --- | --- |
| `WAITFLOW_NOTIFICATION_MQ_ENABLED` | `false` | Outbox/RabbitMQ 경로 활성화 |
| `WAITFLOW_NOTIFICATION_OUTBOX_SCHEDULING_ENABLED` | `true` | Poller 실행 여부 |
| `WAITFLOW_NOTIFICATION_OUTBOX_BATCH_SIZE` | `100` | 한 번에 가져와 발행할 최대 건수 |
| `WAITFLOW_NOTIFICATION_OUTBOX_LEASE_DURATION` | `3m` | 가져간 작업의 임대 시간. 확인 시간의 2배보다 길어야 하며 아니면 시작하지 않는다 |
| `WAITFLOW_NOTIFICATION_OUTBOX_CONFIRM_TIMEOUT` | `5s` | 전송을 마친 묶음 전체의 확인 대기 시간 |
| `WAITFLOW_NOTIFICATION_OUTBOX_POLL_INTERVAL` | `1s` | Poll 간격 |
| `WAITFLOW_NOTIFICATION_OUTBOX_RETRY_BASE_DELAY` | `1s` | 첫 재시도 지연 |
| `WAITFLOW_NOTIFICATION_OUTBOX_RETRY_MAX_DELAY` | `1m` | 최대 재시도 지연 |
| `WAITFLOW_NOTIFICATION_OUTBOX_RETENTION` | `7d` | 완료 이벤트 보존 기간 |
| `WAITFLOW_NOTIFICATION_OUTBOX_CLEANUP_INTERVAL` | `1h` | 완료 이벤트 정리 간격 |
| `WAITFLOW_NOTIFICATION_OUTBOX_CLEANUP_BATCH_SIZE` | `1000` | 한 번에 삭제할 최대 건수 |

Outbox 적체 경보는 Alertmanager로 전달되며, 배포 환경에서 파일 Secret 기반 외부
Webhook을 선택적으로 활성화한다. DLQ는 반복 실패를 막기 위해 자동 재처리하지 않고
제한된 운영 Endpoint를 사용한다.

## 이전 버전으로 되돌리기

이전 버전은 `PUBLISHING` 상태를 모른다. 모든 인스턴스를 멈춘 뒤 아래 SQL로 가져간 작업을
반납하고 이전 버전을 시작한다. 열과 제약은 남겨 두어도 된다. 이미 브로커가 받은 메시지는
다시 발행될 수 있고 Inbox가 중복을 막는다.

```sql
UPDATE notification_outbox
SET status = 'PENDING', claim_token = NULL, lease_until = NULL
WHERE status = 'PUBLISHING';
```

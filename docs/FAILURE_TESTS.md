# 장애 및 경계 테스트

## 목적

WaitFlow가 외부 인프라 장애 시 무엇을 계속 보장하고 무엇을 보장하지 못하는지 실제
컨테이너 중단과 경계 경쟁으로 검증한다. PostgreSQL을 핵심 정합성의 기준으로 삼고
기능별 실패 정책을 분리한다.

## 결과 요약

| 시나리오 | API 결과 | PostgreSQL | 부가 기능 결과 |
| --- | --- | --- | --- |
| Redis 중단 후 Slot 조회 | `200 OK` | 정상 조회 | Cache read/write 실패 후 DB fallback |
| Redis 중단 후 예약/취소 | `201` / `204` | 예약 수와 Slot count 일치 | Cache eviction 실패를 로그로 기록 |
| Redis 중단 후 Hold 생성·활성 조회 | `503` | 변경 없음 | `HOLD_SERVICE_UNAVAILABLE` |
| RabbitMQ 중단 후 예약 취소 | `204` | 취소, Slot 복구, Outbox 커밋 | `PENDING`으로 보존 후 재시도 |
| 같은 알림 두 번 처리 | 내부 처리 성공 | 최초 1회만 `NOTIFIED` | 알림 시각과 Metric 중복 변경 없음 |
| Hold TTL 만료와 확정 경쟁 | `201` 또는 `410` | 0건 또는 정확히 1건 | Slot count와 활성 예약 수가 항상 일치 |

## Redis 장애

`RedisFailureIntegrationTest`는 정상 기동 후 Redis container를 중단한다. Slot Cache는
fail-open이라 PostgreSQL로 조회를 계속하고 Cache 오류만 기록한다. 예약 생성과 취소도
PostgreSQL로 완료된다. 반면 Hold의 Source of Truth는 TTL이 있는 Redis이므로
fail-closed 정책으로 `503 HOLD_SERVICE_UNAVAILABLE`을 반환한다.

## RabbitMQ 장애와 Outbox

`RabbitMqFailureIntegrationTest`는 RabbitMQ 연결이 정상인 상태에서 예약과 Waitlist를
준비한 후 Broker container를 중단하고 예약을 취소한다.

```text
Reservation: RESERVED -> CANCELED
Slot.reservedCount: 1 -> 0
HTTP: 204 No Content
Waitlist: WAITING 유지
Outbox: PENDING 유지
```

직접 발행 구조에서는 이 시나리오가 이벤트 유실을 재현했다. 현재는 취소와 Outbox row를
같은 Transaction에 저장하므로 Broker가 복구되면 Poller가 다시 발행할 수 있다.
`NotificationOutboxIntegrationTest`는 첫 발행 실패 뒤 attempts와 다음 시도 시각이
갱신되고, 재시도 성공 시 `PUBLISHED`와 `NOTIFIED`로 전이되는 것까지 검증한다.

`NotificationOutboxLeaseIntegrationTest`는 발행 과정이 중간에 끊긴 상황을 검증한다. 종료는
다음 단계를 호출하지 않고 임대 만료 시각을 과거로 옮겨 재현하며, 실제 프로세스를 죽이지는
않는다.

| 상황 | 결과 |
| --- | --- |
| 작업을 가져온 직후 종료 | 임대 만료 뒤 다시 발행하고 한 번 알림 |
| Broker가 받은 뒤 완료 표시 전 종료 | 두 번 소비, Inbox 1건, 알림 시각 불변 |
| 임대를 잃은 작업자의 늦은 결과 | 반영하지 않음 |
| 두 작업자 동시 실행 | 같은 이벤트를 함께 가져가지 않음 |
| 라우팅되지 않은 메시지 | ack가 와도 실패로 기록하고 재시도 |
| 전송 중 연결 중단 | 예외가 난 1건만 실패, 나머지는 바로 반납 |

## 중복 Consumer 처리

발행 성공과 Outbox 상태 커밋 사이에 장애가 발생하면 메시지가 중복될 수 있다. 알림
서비스는 `WAITING` 상태만 조회하므로 이미 `NOTIFIED`인 Waitlist는 후보에서 제외된다.
통합 테스트는 두 번 처리한 뒤 상태와 최초 `notifiedAt`이 유지되고 사용자 Metric이
1회만 증가하는지 확인한다.

## Hold 만료와 확정 경쟁

Redis TTL 만료와 확정 요청을 같은 경계에 배치한다. Redis 조회가 먼저 성공하면 예약이
1건 생성되고, 만료가 먼저 관찰되면 `410`으로 종료된다. 두 결과 모두 다음 불변식을
만족한다.

```text
Slot.reservedCount = 활성 RESERVED Reservation 수
활성 Reservation 수 IN (0, 1)
```

## 실행

```shell
./mvnw.cmd -Dtest=RedisFailureIntegrationTest,RabbitMqFailureIntegrationTest test
./mvnw.cmd -Dtest=NotificationOutboxIntegrationTest,NotificationOutboxLeaseIntegrationTest,NotificationServiceIntegrationTest,ReservationHoldControllerIntegrationTest test
```

Docker가 실행 중이어야 하며 Testcontainers가 필요한 인프라를 생성하고 종료한다.

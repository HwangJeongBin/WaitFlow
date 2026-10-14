# 장애 및 경계 테스트

## 목적

WaitFlow가 외부 인프라 장애 시 무엇을 계속 보장하고 무엇을 보장하지 못하는지 실제
컨테이너 중단과 경계 경쟁으로 검증한다. 장애를 모두 숨기는 것이 아니라 PostgreSQL을
기준으로 핵심 정합성을 유지하면서 기능별 실패 정책을 분리한다.

## 결과 요약

| 시나리오 | API 결과 | PostgreSQL | 부가 기능 결과 |
| --- | --- | --- | --- |
| Redis 중단 후 Slot 조회 | `200 OK` | 정상 조회 | Cache read/write 실패 후 DB fallback |
| Redis 중단 후 예약/취소 | `201` / `204` | 예약 수와 Slot count 일치 | Cache eviction 실패를 로그로 기록 |
| Redis 중단 후 Hold 생성 | `503` | 변경 없음 | `HOLD_SERVICE_UNAVAILABLE` |
| RabbitMQ 중단 후 예약 취소 | `204` | 취소와 Slot 복구 커밋 | 발행 이벤트 유실, Waitlist는 `WAITING` 유지 |
| 같은 알림 두 번 처리 | 내부 처리 성공 | 최초 1회만 `NOTIFIED` | 알림 시각과 Metric 중복 변경 없음 |
| Hold TTL 만료와 확정 경쟁 | `201` 또는 `410` | 0건 또는 정확히 1건 | Slot count와 활성 예약 수가 항상 일치 |

## Redis 장애

`RedisFailureIntegrationTest`는 정상 기동 후 Redis container를 중단한다.

Slot Cache는 fail-open 정책이다.

```text
Redis read 실패
  -> PostgreSQL 조회
  -> Redis write 실패는 로그만 기록
  -> Slot 응답 유지
```

예약 생성과 취소도 PostgreSQL만으로 완료되며 Cache eviction 실패가 Transaction 결과를
바꾸지 않는다. 반면 Hold는 활성 Hold 수와 TTL의 Source of Truth가 Redis이므로
fail-closed 정책을 사용하고 `503 HOLD_SERVICE_UNAVAILABLE`을 반환한다.

## RabbitMQ 장애와 Dual Write

`RabbitMqFailureIntegrationTest`는 RabbitMQ 연결이 정상인 상태에서 예약과 Waitlist를
준비한 후 Broker container를 중단하고 예약을 취소한다.

관찰 결과:

```text
Reservation: RESERVED -> CANCELED
Slot.reservedCount: 1 -> 0
HTTP: 204 No Content
Waitlist: WAITING 유지
RabbitMQ Message: 없음
```

DB Transaction 커밋 이후 발행이 실패하므로 취소 정합성은 유지되지만 이벤트는 자동
복구되지 않는다. 이는 현재 구조의 PostgreSQL/RabbitMQ dual-write 유실 구간을 실제로
재현한 결과다.

MQ 비동기 알림을 운영상 반드시 전달해야 한다면 다음 단계는 Transactional Outbox가
적합하다. 예약 취소와 Outbox row를 같은 DB Transaction에 저장하고 별도 Worker가
RabbitMQ 발행 성공까지 재시도해야 한다. 기본 동기 알림 설정에서는 RabbitMQ가
비활성화되므로 이 문제는 MQ 옵션을 켠 경우의 신뢰성 경계다.

## 중복 Consumer 처리

알림 서비스는 `WAITING` 상태만 조회한다. 같은 Slot 메시지를 다시 처리하면 이미
`NOTIFIED`인 Waitlist는 후보에서 제외된다. 통합 테스트는 두 번 처리한 뒤 다음을
확인한다.

- 상태는 `NOTIFIED` 유지
- 최초 `notifiedAt` 유지
- `waitflow.notification.users` Metric은 1회만 증가

이 멱등성은 동일 메시지의 중복 소비를 안전하게 하지만, 발행되지 않은 메시지를
복구하지는 않는다.

## Hold 만료와 확정 경쟁

Redis TTL 만료 시각과 확정 요청을 같은 경계에 배치한다. Redis 조회가 먼저 성공하면
PostgreSQL 예약이 1건 생성되고, 만료가 먼저 관찰되면 `410`으로 종료된다.

허용되는 두 결과 모두 다음 불변식을 만족한다.

```text
Slot.reservedCount = 활성 RESERVED Reservation 수
활성 Reservation 수 IN (0, 1)
```

즉, 시간 경계에서 사용자 응답은 경쟁 결과에 따라 달라질 수 있지만 PostgreSQL에
부분 반영되거나 capacity를 초과하는 상태는 발생하지 않는다.

## 실행

장애 테스트만 실행:

```shell
./mvnw.cmd -Dtest=RedisFailureIntegrationTest,RabbitMqFailureIntegrationTest test
```

중복 처리와 Hold 경계 테스트까지 포함:

```shell
./mvnw.cmd -Dtest=NotificationServiceIntegrationTest,ReservationHoldControllerIntegrationTest test
```

모든 테스트는 Docker가 실행 중이어야 하며 Testcontainers가 필요한 인프라를 생성하고
종료한다.


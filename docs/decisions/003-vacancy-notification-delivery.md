# ADR 003: 빈자리 알림 전달과 Transactional Outbox

## 상태

채택

## 배경

예약 취소 응답에서 알림 처리를 분리하면 응답 지연과 Consumer 재시도를 독립적으로
관리할 수 있다. 그러나 DB 커밋 후 RabbitMQ에 직접 발행하는 구조는 둘 사이에 프로세스
또는 Broker 장애가 발생할 때 취소는 반영되고 이벤트는 사라지는 dual-write 구간이
있다. 실제 Broker 중단 테스트에서 이 유실 가능성을 재현했다.

## 결정

MQ 모드에서는 예약 취소와 `notification_outbox`의 `PENDING` row를 같은 PostgreSQL
Transaction에 저장한다. Poller는 다음 원칙으로 RabbitMQ에 발행한다.

- `FOR UPDATE SKIP LOCKED`로 만기 row를 선점한다.
- Publisher Confirm을 받은 경우에만 `PUBLISHED`로 바꾼다.
- 실패 시 `PENDING`을 유지하고 지수 Backoff로 재시도한다.
- Consumer 실패는 3회 재시도 후 DLQ로 이동한다.
- DLQ는 원인 확인 후 Publisher Confirm 기반 관리 Endpoint로 제한적으로 재처리한다.
- 중복 전달에 대비해 Consumer는 `WAITING` Waitlist만 갱신한다.

기본 동기 모드는 로컬 실행과 단순 검증을 위해 유지하고, MQ 모드는 설정으로 명시적으로
활성화한다.

## RabbitMQ를 선택한 이유

알림 작업은 명령형 비동기 처리, 재시도, DLQ, Consumer 분리가 필요하며 현재 규모에서
RabbitMQ가 이를 작은 운영 복잡도로 제공한다. Kafka의 장기 Event Log와 대규모
재처리·Stream 처리 특성은 현재 요구사항에 비해 과하다.

`@Async`만 사용하면 작업이 프로세스 메모리에 머물러 재시작 시 유실되고, Broker 수준의
durability, backpressure, DLQ, 독립 Consumer 운용을 제공하지 않는다.

## 전달 의미와 트레이드오프

전달은 exactly-once가 아니라 at-least-once다. RabbitMQ 발행 성공 후 Outbox 상태 커밋
전에 장애가 나면 같은 row가 다시 발행될 수 있다. Consumer 멱등성이 이를 흡수한다.

Outbox는 DB/MQ dual-write 유실을 제거하지만 Polling 지연, 테이블 증가, 정리 정책,
적체 관측이 추가된다. `PUBLISHED` row는 기본 7일 보존 후 제한된 배치로 정리한다.
`PENDING` 건수와 가장 오래된 이벤트의 경과 시간을 계측하고 Prometheus 경보 규칙을
제공한다. 적체 경보는 Alertmanager로 전달하고 외부 Webhook URL은 파일 Secret으로
분리한다. DLQ 자동 재처리는 반복 실패와 장애 증폭 가능성이 있어 채택하지 않는다.
관리 Endpoint는 기본 비활성화하고 한 번에 처리할 수 있는 메시지 수를 제한한다.

## 검증

- Broker 중단 중에도 취소와 `PENDING` row가 커밋된다.
- Outbox 저장 Transaction이 롤백되면 row도 남지 않는다.
- 발행 실패 뒤 Backoff하고 다음 시도 성공 시 `PUBLISHED`가 된다.
- 보존 기간이 지난 `PUBLISHED` row만 제한된 배치로 삭제된다.
- `PENDING` 건수와 가장 오래된 이벤트의 경과 시간이 Prometheus에 노출된다.
- DLQ 재발행 Confirm 뒤에만 원본 메시지가 ACK되고 실패 시 requeue된다.
- 동일 메시지를 두 번 처리해도 상태, 알림 시각, Metric이 중복 변경되지 않는다.

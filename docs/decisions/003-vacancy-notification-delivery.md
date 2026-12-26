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

- 짧은 Transaction에서 `FOR UPDATE SKIP LOCKED`로 만기 row를 선점하고 `claim_token`과
  `lease_until`을 기록한다.
- 발행과 확인 대기는 Transaction 밖에서 한다.
- Publisher Confirm을 받고 반송되지 않은 메시지만, `claim_token`이 일치할 때 `PUBLISHED`로
  바꾼다.
- 실패 시 `PENDING`으로 되돌리고 지수 Backoff로 재시도한다. 임대가 끝난 작업은 다시
  처리한다.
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

처음에는 Transaction 안에서 한 건씩 발행하고 확인을 기다렸다. 브로커가 느려지면 DB
연결과 row 잠금이 오래 묶이는 것을 [측정](../experiments/OUTBOX_BROKER_FAILURE.md)하고
발행을 밖으로 분리했다. 그 대가로 `PUBLISHING` 상태와 임대 관리가 늘었고, 확인 유실 때의
중복 범위가 1건에서 최대 배치 크기로 커졌으며, 작업자가 비정상 종료되면 재처리가 임대
시간만큼 늦어진다. 대안 비교는 [설계 문서](../tasks/outbox-claim-publish.md)에 있다.

Outbox는 DB/MQ dual-write 유실을 제거하지만 Polling 지연, 테이블 증가, 정리 정책,
적체 관측이 추가된다. `PUBLISHED` row는 기본 7일 보존 후 제한된 배치로 정리한다.
발행되지 않은 건수와 가장 오래된 이벤트의 경과 시간을 계측하고 Prometheus 경보 규칙을
제공한다. 적체 경보는 Alertmanager로 전달하고 외부 Webhook URL은 파일 Secret으로
분리한다. DLQ 자동 재처리는 반복 실패와 장애 증폭 가능성이 있어 채택하지 않는다.
관리 Endpoint는 기본 비활성화하고 한 번에 처리할 수 있는 메시지 수를 제한한다.

## 검증

- Broker 중단 중에도 취소와 `PENDING` row가 커밋된다.
- Outbox 저장 Transaction이 롤백되면 row도 남지 않는다.
- 발행 실패 뒤 Backoff하고 다음 시도 성공 시 `PUBLISHED`가 된다.
- 보존 기간이 지난 `PUBLISHED` row만 제한된 배치로 삭제된다.
- 발행되지 않은 건수와 가장 오래된 이벤트의 경과 시간이 Prometheus에 노출된다.
- 발행 중에는 활성 Transaction이 없다.
- 가져온 직후, 또는 브로커가 받은 직후 작업이 중단돼도 임대 만료 뒤 다시 처리하고 업무
  결과는 한 번만 바뀐다.
- 임대를 잃은 작업자의 늦은 결과는 반영되지 않는다.
- 라우팅되지 않은 메시지는 `PUBLISHED`가 되지 않는다.
- DLQ 재발행 Confirm 뒤에만 원본 메시지가 ACK되고 실패 시 requeue된다.
- 동일 메시지를 두 번 처리해도 상태, 알림 시각, Metric이 중복 변경되지 않는다.

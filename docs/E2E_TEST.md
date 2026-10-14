# 핵심 예약 여정 E2E 테스트

## 목적

개별 API 테스트를 넘어 WaitFlow의 핵심 사용자 여정이 기본 실행 설정에서 끝까지
연결되는지 검증한다. 테스트는 실제 HTTP 포트와 PostgreSQL Testcontainer를 사용하며
Controller, Service, Transaction, Repository, DB Constraint를 모두 통과한다.

## 검증 시나리오

```text
User 10이 capacity 1인 Slot 예약
  -> User 1이 Slot 지정 Waitlist 등록
  -> User 2가 조건 기반 Waitlist 등록
  -> User 10 예약 취소
  -> 두 Waitlist가 NOTIFIED
  -> User 1과 User 2가 동시에 같은 Slot 예약 요청
  -> 정확히 한 명만 201 Created
  -> 패자는 409 SLOT_FULL 후 WAITING 복귀
  -> 승자의 예약 취소
  -> 패자가 다시 NOTIFIED
  -> 패자가 재예약에 성공하고 RESERVED 전환
```

## 확인하는 정합성

동시 요청과 복구 과정의 각 단계에서 다음을 확인한다.

```text
Slot.reservedCount = 활성 RESERVED Reservation 수 = 1
Slot.reservedCount <= Slot.capacity
동일 빈자리에 대한 동시 예약 성공 수 = 1
승자 Waitlist: NOTIFIED -> RESERVED
패자 Waitlist: NOTIFIED -> WAITING -> NOTIFIED -> RESERVED
취소한 Reservation: RESERVED -> CANCELED
```

패자의 첫 예약 실패는 `409 SLOT_FULL`이어야 하며, 실패한 요청이 Slot 카운트나 활성
Reservation을 추가하지 않는 것도 최종 정합성 검증에 포함된다.

## 실행

Docker가 실행 중인 상태에서 다음 명령을 사용한다.

```shell
./mvnw.cmd -Dtest=CoreReservationJourneyE2ETest test
```

전체 회귀 테스트에도 포함된다.

```shell
./mvnw.cmd test
```

## 테스트 경계

이 테스트는 포트폴리오 기본 설정인 PostgreSQL 원자적 조건부 UPDATE와 동기 알림
Dispatcher를 사용한다. 따라서 기본 실행만으로 안전한 핵심 흐름을 검증한다.

다음 항목은 외부 인프라의 장애·전달 특성이 다르므로 별도 테스트 범위다.

- RabbitMQ 발행 실패, 재시도, DLQ, 중복 Consumer 처리
- Redis 장애와 Cache fallback
- Redis Hold 만료와 예약 확정 경쟁
- 실제 Push Provider 전달

이 경계를 분리함으로써 핵심 도메인 E2E 실패와 외부 인프라 장애를 구분할 수 있다.


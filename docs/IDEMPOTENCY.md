# Reservation Idempotency

## 목적

네트워크 타임아웃이나 클라이언트 재시도로 동일한 예약 생성 요청이 여러 번 전달돼도
예약과 Slot 카운트 변경을 한 번만 수행한다.

## 사용법

예약 생성 요청에 최대 100자의 불투명한 키를 전달한다.

```http
POST /api/v1/slots/1/reservations
Idempotency-Key: reservation-create-20261014-0001
Content-Type: application/json

{
  "userId": 1
}
```

헤더는 선택 사항이다. 헤더가 없으면 기존 예약 생성 흐름을 그대로 사용한다.

## 동작

- 최초 요청은 키, `slotId`, `userId`, 선택적인 `waitlistId`를 PostgreSQL에 기록하고
  예약을 생성한다.
- 같은 키와 같은 요청을 다시 보내면 최초 예약의 `201 Created` 응답을 재사용한다.
- 같은 키를 다른 `slotId`, `userId` 또는 `waitlistId`에 사용하면
  `409 IDEMPOTENCY_KEY_REUSED`를 반환한다.
- 빈 키 또는 100자를 초과한 키는 `400 INVALID_IDEMPOTENCY_KEY`를 반환한다.
- 예약 생성이 실패하면 키 기록도 같은 Transaction에서 Rollback되므로 같은 키로
  수정된 요청을 재시도할 수 있다.

`reservation_idempotency_keys`의 `INSERT ... ON CONFLICT DO NOTHING`과 행 잠금으로
동일 키의 동시 요청을 직렬화한다. 따라서 여러 애플리케이션 인스턴스에서도
PostgreSQL을 기준으로 한 요청만 예약을 생성한다.

Idempotency는 요청 중복 실행 방지 기능이며 예약 동시성 제어를 대체하지 않는다.
서로 다른 키로 같은 Slot을 예약하는 경쟁은 기존 원자적 조건부 UPDATE 등의 전략이
처리한다.

## 검증 범위

통합 테스트에서 다음을 확인한다.

- 순차 재전송이 동일한 `reservationId`를 반환한다.
- 동일 키를 다른 요청에 재사용하면 거부한다.
- 동일 키 10개 동시 요청이 예약 1건과 Slot 카운트 1로 수렴한다.
- 실패 요청이 키를 점유하지 않는다.
- 최대 길이를 초과한 키는 DB 변경 없이 거부한다.

현재 키는 자동 만료시키지 않는다. 운영 환경에서는 클라이언트의 최대 재시도 기간을
기준으로 보존 기간과 정리 작업을 별도로 정의해야 한다.

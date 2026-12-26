# Waitlist 재예약 연결

## 목적

빈자리 알림을 받은 사용자의 예약 성공을 기존 Waitlist와 연결해
`WAITING -> NOTIFIED -> RESERVED` 상태 전이를 완성한다.

## 예약 요청

`waitlistId`는 선택 사항이다. 일반 예약은 본문 없이 요청한다. 예약자는 로그인한 사용자다.

```http
POST /api/v1/slots/1/reservations
Content-Type: application/json
Idempotency-Key: waitlist-reservation-20261014-0001
```

```json
{
  "waitlistId": 15
}
```

서버는 다음 조건을 모두 확인한다.

- Waitlist가 존재한다.
- 상태가 `NOTIFIED`다.
- Waitlist 사용자와 예약 사용자가 같다.
- `matchedSlotId`와 예약 대상 Slot이 같다.

상태가 아직 `WAITING`이면 `409 WAITLIST_NOT_NOTIFIED`, 사용자 또는 Slot이 다르면
`409 WAITLIST_RESERVATION_MISMATCH`를 반환한다. 검증 실패 시 Slot 카운트와 Reservation은
변경되지 않는다.

## 성공 및 경쟁 정책

예약 성공과 Waitlist의 `RESERVED` 전환은 기본 Atomic UPDATE 전략에서 같은
Transaction으로 처리한다. 같은 빈자리를 알림받은 다른 대기자는 Slot이 다시 가득 찬
경우 다음 취소 알림을 받을 수 있도록 다음 상태로 복귀한다.

```text
NOTIFIED -> WAITING
matchedSlotId -> null
notifiedAt -> null
```

Slot에 여유 Capacity가 남아 있으면 아직 예약 기회가 있으므로 다른 대기자의
`NOTIFIED` 상태를 유지한다. Waitlist를 사용하지 않은 일반 예약이 마지막 Capacity를
차지한 경우에도 해당 Slot을 알림받은 대기자를 동일하게 재대기시킨다. Hold 확정과 예약
일정 변경으로 마지막 Capacity가 찬 경우도 같으며, 예약과 같은 Transaction에서 처리한다.

## 멱등성

`waitlistId`는 멱등성 요청 payload에 포함된다. 같은 Idempotency-Key로 `userId`와
`slotId`가 같더라도 다른 `waitlistId`를 전달하거나 이를 생략하면
`409 IDEMPOTENCY_KEY_REUSED`를 반환한다.

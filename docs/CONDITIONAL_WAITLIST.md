# 조건 기반 Waitlist

## 목적

기존 Waitlist는 사용자가 특정 Slot ID를 알고 있을 때만 등록할 수 있다. 조건 기반
Waitlist는 아직 Slot을 정하지 않은 사용자가 서비스명과 예약 가능한 시간 범위를
등록하고, 이후 조건에 맞는 취소 슬롯이 발생했을 때 알림을 받을 수 있게 한다.

기존 Slot 지정 대기는 그대로 유지한다.

## 등록 API

```http
POST /api/v1/waitlists/conditions
Content-Type: application/json
```

```json
{
  "userId": 1,
  "serviceName": "Premium Wash",
  "availableFrom": "2026-10-25T18:00:00+09:00",
  "availableUntil": "2026-10-25T21:00:00+09:00"
}
```

응답의 `type`은 `CONDITION`, `slotId`는 `null`이다. 이후 실제 취소 슬롯과 매칭되어
알림이 처리되면 `matchedSlotId`에 해당 Slot ID가 기록된다.

## 매칭 규칙

다음 조건을 모두 만족하는 Slot을 매칭한다.

```text
서비스명: 대소문자를 무시하고 동일
Slot.startAt >= availableFrom
Slot.endAt <= availableUntil
Waitlist.status = WAITING
```

즉, Slot의 전체 예약 시간이 사용자가 지정한 범위 안에 포함되어야 한다.

등록 시점에 이미 예약 가능한 매칭 Slot이 있으면 기존 Waitlist 정책과 동일하게
`409 SLOT_AVAILABLE`로 거절한다. 같은 사용자가 같은 서비스명과 시간 범위로 활성
조건 대기를 중복 등록하면 `409 ALREADY_WAITING`을 반환한다.

## 알림 흐름

```text
예약 취소 COMMIT
  -> 취소 Slot 조회
  -> 해당 Slot의 직접 대기 최대 100건 조회
  -> 서비스명/시간 범위가 일치하는 조건 대기 최대 100건 조회
  -> 두 결과를 생성 순서로 병합해 가장 오래된 100건 Notification 처리
  -> WAITING -> NOTIFIED
  -> matchedSlotId 기록
```

RabbitMQ 알림이 활성화된 경우에도 Consumer 내부의 같은 매칭 로직을 사용한다.

알림을 받은 사용자가 예약 요청에 `waitlistId`를 전달하고 예약에 성공하면 조건 대기는
`RESERVED`로 전환된다. 자세한 검증 규칙과 경쟁에서 예약하지 못한 대기의 처리는
[`WAITLIST_RESERVATION.md`](WAITLIST_RESERVATION.md)를 참고한다.

## 데이터 정합성

- `waitlist_type=SLOT`이면 `slot_id`가 필수다.
- `waitlist_type=CONDITION`이면 서비스명과 유효한 시간 범위가 필수다.
- 조건 대기 중복은 부분 Unique Index로 방지한다.
- 서비스명, 상태, 생성 시각 순서의 부분 Index로 제한된 알림 대상 조회를 지원한다.
- `matchedSlotId`는 알림된 실제 Slot을 가리키며 원래 검색 조건을 덮어쓰지 않는다.

실제 운영 Query의 분리 이유와 1천·10만·100만 행 실행 계획 비교는
[`experiments/OPERATIONAL_WAITLIST_QUERY.md`](experiments/OPERATIONAL_WAITLIST_QUERY.md)에
기록한다.

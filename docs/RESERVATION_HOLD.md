# Reservation Hold with Redis TTL

## 목적

사용자가 예약을 최종 확정하기 전에 짧은 시간 동안 예약 시도권을 확보한다. Hold는
Redis TTL로 자동 만료되며 실제 예약과 Slot 카운트는 PostgreSQL에서만 확정한다.

## API

### Hold 생성

```http
POST /api/v1/slots/1/holds
Content-Type: application/json

{
  "userId": 1
}
```

```json
{
  "holdId": "dc14bed4-7254-43a8-ad34-408582203f91",
  "slotId": 1,
  "userId": 1,
  "status": "HELD",
  "expiresAt": "2026-10-14T06:00:30Z"
}
```

### Hold 확정

```http
POST /api/v1/holds/{holdId}/confirm
```

확정이 성공하면 기존 `ReservationResponse`를 `201 Created`로 반환한다. 같은 Hold의
확정 요청이 중복되거나 동시에 전달돼도 `hold_id`로 생성된 예약을 재사용한다.

### Hold 취소

```http
DELETE /api/v1/holds/{holdId}
```

## Redis 구조와 원자성

- Hold 본문: `{waitflow:hold}:data:{holdId}`
- 사용자별 중복 방지: `{waitflow:hold}:user:{slotId}:{userId}`
- Slot별 활성 Hold: `{waitflow:hold}:slot:{slotId}` Sorted Set

Lua Script가 만료된 Sorted Set 항목 정리, 사용자 중복 검사, 남은 capacity 검사,
세 키의 저장을 한 번에 수행한다. 기본 TTL은 30초이며 다음 환경변수로 변경한다.

```text
WAITFLOW_RESERVATION_HOLD_TTL=30s
```

## 정합성 경계

Hold는 Redis 기반의 임시 예약 시도권이며 확정된 예약이 아니다. Hold 생성 시점의
PostgreSQL `remainingCapacity`를 상한으로 사용하지만, 기존 직접 예약 API가 그 사이
capacity를 사용할 수 있다. 이 경우 Hold 확정은 `409 SLOT_FULL`로 종료된다.

Hold 확정은 PostgreSQL에서 다음 조건부 UPDATE를 다시 실행한다.

```sql
UPDATE slots
SET reserved_count = reserved_count + 1
WHERE id = :slotId
  AND reserved_count < capacity;
```

따라서 Redis 값만으로 예약을 성공시키지 않으며 PostgreSQL이 최종 Source of Truth다.
Redis 장애 시 Hold 생성·조회·취소는 `503 HOLD_SERVICE_UNAVAILABLE`을 반환한다. 이미
PostgreSQL에 확정된 Hold는 Redis 키가 없어도 `hold_id`로 같은 예약 응답을 재생한다.

## 오류

- `409 ALREADY_HELD`: 같은 사용자가 같은 Slot의 활성 Hold를 이미 보유
- `409 HOLD_UNAVAILABLE`: 남은 capacity만큼 Hold가 이미 생성됨
- `410 HOLD_NOT_FOUND_OR_EXPIRED`: Hold가 없거나 TTL 만료
- `503 HOLD_SERVICE_UNAVAILABLE`: Redis 작업 실패

## 검증 범위

- Hold 생성 후 Redis TTL 확인
- 남은 capacity를 초과하는 Hold 거부
- Hold 취소 후 capacity 재사용
- TTL 만료 후 PostgreSQL 미변경 확인
- Hold 생성 이후 직접 예약이 선점한 경우 PostgreSQL 확정 거부
- 동일 Hold 10개 동시 확정이 예약 1건으로 수렴
- Hold TTL 만료와 확정 요청이 경쟁해도 Slot count와 활성 예약 수가 일치
- Redis 중단 시 Hold 생성은 `503`이며 PostgreSQL은 변경되지 않음

이 구현은 결제 시간 동안 좌석을 보장하는 강한 Hold가 아니라 짧은 예약 시도권이다.
강한 보장이 필요하면 모든 예약 경로를 Hold 기반으로 통합하거나 DB에 Hold 상태를
함께 저장하고 만료 보상 작업을 추가해야 한다.

Redis 장애와 TTL 경쟁의 실제 검증 결과는
[`FAILURE_TESTS.md`](FAILURE_TESTS.md)에 기록한다.

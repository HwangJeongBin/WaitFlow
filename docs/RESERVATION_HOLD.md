# Reservation Hold with Redis TTL

## 목적

사용자가 예약을 최종 확정하기 전에 짧은 시간 동안 예약 시도권을 확보한다. Hold는
Redis TTL로 자동 만료되며 실제 예약과 Slot 카운트는 PostgreSQL에서만 확정한다.

## API

### Hold 생성

```http
POST /api/v1/slots/1/holds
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

### 사용자 활성 Hold 조회

```http
GET /api/v1/me/holds/active
```

조회 대상은 로그인한 사용자다. 활성 Hold가 있으면 Hold 응답을 `200 OK`, 없으면 `204 No Content`로 반환한다. 사용자당 활성
Hold는 하나만 허용하므로 브라우저 저장값이 없어도 이 응답으로 진행 중 흐름을 복구할 수 있다.

### Hold 취소

```http
DELETE /api/v1/holds/{holdId}
```

## Redis 구조와 원자성

- Hold 본문: `{waitflow:hold}:data:{holdId}`
- 사용자별 활성 Hold와 중복 방지: `{waitflow:hold}:user:{userId}`
- Slot별 활성 Hold: `{waitflow:hold}:slot:{slotId}` Sorted Set

Lua Script가 만료된 Sorted Set 항목 정리, 사용자 전역 중복 검사, 남은 capacity 검사,
세 키의 저장을 한 번에 수행한다. 기본 TTL은 30초이며 다음 환경변수로 변경한다.

이전 Slot별 사용자 Index는 별도 Migration 없이 기존 TTL 안에 자동 만료된다. 따라서 배포 직후
최대 TTL 동안 이전 버전에서 만든 Hold는 사용자 전역 조회에 나타나지 않을 수 있다.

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
확정 요청이 Redis에서 Hold를 찾지 못하면 `410`을 반환하기 전에 PostgreSQL을 한 번 더
조회한다. 두 조회 사이에 다른 요청이 확정을 커밋하고 Hold를 해제한 경우를 구분하기
위해서다.

## 오류

- `409 ALREADY_HELD`: 같은 사용자가 다른 Slot을 포함해 활성 Hold를 이미 보유
- `409 HOLD_UNAVAILABLE`: 남은 capacity만큼 Hold가 이미 생성됨
- `410 HOLD_NOT_FOUND_OR_EXPIRED`: Hold가 없거나 TTL 만료
- `503 HOLD_SERVICE_UNAVAILABLE`: Redis 작업 실패

## 검증 범위

- Hold 생성 후 Redis TTL 확인
- 사용자별 활성 Hold 조회와 취소 후 `204` 확인
- 같은 사용자의 서로 다른 Slot Hold 생성 거부
- 남은 capacity를 초과하는 Hold 거부
- Hold 취소 후 capacity 재사용
- TTL 만료 후 PostgreSQL 미변경 확인
- Hold 생성 이후 직접 예약이 선점한 경우 PostgreSQL 확정 거부
- 동일 Hold 10개 동시 확정이 예약 1건으로 수렴
- Hold 조회 직전에 다른 요청이 확정을 끝내도 같은 예약 응답을 재생
- Hold TTL 만료와 확정 요청이 경쟁해도 Slot count와 활성 예약 수가 일치
- Redis 중단 시 Hold 생성은 `503`이며 PostgreSQL은 변경되지 않음

이 구현은 결제 시간 동안 좌석을 보장하는 강한 Hold가 아니라 짧은 예약 시도권이다.
강한 보장이 필요하면 모든 예약 경로를 Hold 기반으로 통합하거나 DB에 Hold 상태를
함께 저장하고 만료 보상 작업을 추가해야 한다.

Redis 장애와 TTL 경쟁의 실제 검증 결과는
[`FAILURE_TESTS.md`](FAILURE_TESTS.md)에 기록한다.

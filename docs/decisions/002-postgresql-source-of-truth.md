# ADR 002: PostgreSQL Source of Truth와 Redis 경계

## 상태

채택

## 배경

Slot 조회 Cache와 TTL Hold를 Redis에 저장하지만, Redis는 만료와 장애가 가능하고
PostgreSQL Transaction과 원자적으로 커밋되지 않는다. Redis의 `available` 값이나 활성
Hold 수만으로 예약 성공을 결정하면 stale cache, TTL 경계, 직접 예약 API와의 경쟁에서
capacity를 초과할 수 있다.

## 결정

예약 가능 여부와 최종 도메인 상태는 PostgreSQL이 결정한다.

- 예약은 `reserved_count < capacity` 조건부 UPDATE 성공 여부로 판정한다.
- Reservation 생성과 Slot count 변경은 같은 DB Transaction에서 처리한다.
- `(user_id, slot_id) WHERE status = 'RESERVED'` 부분 Unique Index가 중복 활성 예약의
  마지막 방어선이다.
- Slot Cache 읽기·쓰기 실패는 DB fallback으로 처리한다.
- Hold 생성에 Redis를 사용할 수 없으면 `503`으로 종료하며 DB를 변경하지 않는다.
- Hold 확정 시 Redis 결과를 신뢰하지 않고 PostgreSQL capacity를 다시 확인한다.

## 근거

PostgreSQL은 조건 검사, 상태 변경, Unique 제약을 하나의 일관성 경계에서 제공한다.
Redis는 빠른 조회와 TTL에는 적합하지만 두 저장소의 상태를 단일 Transaction으로
만들지 않는다. 장애 테스트에서도 Redis 중단 중 직접 예약·취소는 정합성을 유지했고,
Hold 생성은 부분 성공 없이 `503`으로 종료됐다.

## 결과와 트레이드오프

- Redis가 stale하거나 중단돼도 직접 예약의 정합성은 유지된다.
- Cache는 가용성을 우선하는 fail-open, Hold는 의미 없는 토큰 발급을 막는 fail-closed다.
- Hold는 확정 전 capacity를 보장하지 않는다. 강한 Hold가 필요하면 모든 예약 경로를
  통합하거나 DB에 임시 점유 상태를 저장해야 한다.
- PostgreSQL이 예약 쓰기 병목이 될 수 있지만 현재 규모에서는 분산 정합성보다 단순하고
  검증 가능한 모델을 우선한다.

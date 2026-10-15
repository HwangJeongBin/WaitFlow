# Slot Redis Cache

## 목적

반복 호출되는 `GET /api/v1/slots/{slotId}`의 PostgreSQL 조회를 줄이기 위해 Redis
Cache Aside를 적용한다. Redis는 조회 최적화에만 사용하며 예약 가능 여부와 최종
예약 성공은 계속 PostgreSQL이 결정한다.

## 동작

```text
GET Slot
  ├─ Redis HIT  → 캐시 응답
  └─ Redis MISS → PostgreSQL 조회 → Redis 저장 → 응답
```

- Key: `slot:{slotId}`
- Value: `SlotResponse` JSON
- 기본 TTL: 5분
- Redis 읽기·쓰기 실패: PostgreSQL 조회 및 응답을 계속 진행
- 존재하지 않는 Slot: 캐시하지 않음

## 일관성

Slot의 `reservedCount`가 바뀌는 두 경로에서 캐시를 삭제한다.

- 예약 성공: 예약 Transaction이 성공한 뒤 즉시 삭제
- 예약 취소: 취소 Transaction이 커밋된 뒤 `ReservationCanceledEvent` listener에서 삭제

예약 요청은 Redis의 `available` 값을 읽지 않는다. 기존 예약 전략이 PostgreSQL에서
capacity 조건을 검사하므로 Redis 데이터가 오래되었거나 Redis가 중단되어도 예약
정합성의 Source of Truth는 PostgreSQL이다.

## 설정

```text
WAITFLOW_SLOT_CACHE_ENABLED=true
WAITFLOW_SLOT_CACHE_TTL=5m
WAITFLOW_REDIS_HOST=localhost
WAITFLOW_REDIS_PORT=6379
```

기존 Baseline과 동시성 실험에는 Maven 테스트 시스템 속성으로 캐시를 비활성화한다.
Redis 통합 테스트만 인라인 설정으로 캐시를 활성화한다.

## 검증

`SlotCacheIntegrationTest`는 PostgreSQL 17과 Redis 7 Testcontainers를 사용해 다음을
검증한다.

1. 첫 조회가 `slot:1` 키와 TTL을 생성한다.
2. PostgreSQL 값을 직접 변경한 뒤 반복 조회가 캐시 값을 반환한다.
3. 캐시 삭제 뒤 조회가 PostgreSQL 최신 값을 다시 적재한다.
4. 예약 성공 뒤 캐시가 삭제된다.
5. 예약 취소 Transaction 커밋 뒤 캐시가 삭제된다.

## 성능 검증 결과

2026-10-15 로컬 포화 부하(20 VU, 15초, think time 0초) 5회 Median에서 Cache
OFF/ON 처리량은 271.25/271.64 req/s로 사실상 같았다. p50도 66.41/65.67ms로 비슷했고,
p95와 p99는 Cache ON에서 각각 132.55ms와 193.36ms로 더 높았다.

반면 PostgreSQL Slot index scan Median은 4,003회에서 0회로 줄었다. 따라서 현재
측정에서 Cache의 입증된 이점은 로컬 응답시간 개선이 아니라 반복 DB 조회 제거다.
실행별 결과와 측정 한계는
[`SLOT_CACHE_SATURATION_2026-10-15.md`](SLOT_CACHE_SATURATION_2026-10-15.md)에 기록한다.

추가 진단에서 Cache ON은 수천 건의 hit 동안 PostgreSQL `xact_commit`이 측정 제어
오버헤드 4건만 증가했고, OFF는 요청 수와 같은 규모로 증가했다. class-level read-only
Transaction이 있어도 Cache hit는 DB Connection을 실제로 획득하지 않았다. 상세 수치는
[`SLOT_CACHE_CONNECTION_ANALYSIS_2026-10-15.md`](SLOT_CACHE_CONNECTION_ANALYSIS_2026-10-15.md)에
기록한다.

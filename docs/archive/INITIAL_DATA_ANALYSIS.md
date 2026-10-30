# WaitFlow 데이터 분석

> **보관 문서**: 애플리케이션 구현 전에 작성한 초기 데이터 설계 기준이다. 현재 구조와
> 동작은 [아키텍처](../ARCHITECTURE.md)와 실제 코드를 우선한다.

## 1. 분석 범위

현재 저장소에는 원천 데이터나 애플리케이션 코드가 없다. 따라서 이 문서는 구현 전 데이터 관점의 기준을 정한다.

- 핵심 엔터티와 관계
- 데이터 무결성 규칙
- 주요 읽기/쓰기 패턴
- Baseline에서 의도적으로 남길 성능·동시성 문제
- 이후 실험에 사용할 데이터셋

이 단계에서는 Redis, 동시성 Lock, 원자적 조건부 UPDATE, 메시지 큐를 설계에 포함하지 않는다.

## 2. 데이터 모델

```text
users 1 ── N reservations N ── 1 slots
  │
  └──── N waitlists     N ── 1 slots
```

### users

| 컬럼 | 권장 타입 | Null | 설명 |
|---|---|---:|---|
| id | bigint | N | 테스트에서 미리 생성하는 사용자 식별자 |
| name | varchar(100) | N | 표시용 이름 |

인증 시스템은 범위 밖이다. API의 `userId`는 이 테이블에 이미 존재해야 한다.

### slots

| 컬럼 | 권장 타입 | Null | 설명 |
|---|---|---:|---|
| id | bigint | N | 슬롯 식별자 |
| service_name | varchar(100) | N | 서비스명 |
| start_at | timestamptz | N | 시작 시각 |
| end_at | timestamptz | N | 종료 시각 |
| capacity | integer | N | 총 수용량 |
| reserved_count | integer | N | 활성 예약 수의 비정규화 값 |
| version | bigint | N | 향후 낙관적 Lock 실험용 값 |
| created_at | timestamptz | N | 생성 시각 |

권장 Check Constraint:

```sql
CHECK (capacity > 0)
CHECK (reserved_count >= 0 AND reserved_count <= capacity)
CHECK (start_at < end_at)
```

`version`은 Baseline부터 컬럼으로 보관하되 `@Version`을 붙이지 않는다. `@Version`을 사용하면 Baseline에 이미 낙관적 동시성 제어가 들어가 Race Condition 비교가 흐려진다.

### reservations

| 컬럼 | 권장 타입 | Null | 설명 |
|---|---|---:|---|
| id | bigint | N | 예약 식별자 |
| user_id | bigint | N | users FK |
| slot_id | bigint | N | slots FK |
| status | varchar(20) | N | `RESERVED`, `CANCELED` |
| created_at | timestamptz | N | 생성 시각 |
| canceled_at | timestamptz | Y | 취소 시각 |

상태와 취소 시각의 정합성:

```text
RESERVED -> canceled_at IS NULL
CANCELED -> canceled_at IS NOT NULL
```

같은 사용자의 동일 슬롯 활성 예약은 최대 1개다. 취소 이력을 유지해야 하므로 일반 `(user_id, slot_id)` UNIQUE는 사용할 수 없다. PostgreSQL partial unique index가 데이터 규칙에 가장 잘 맞는다.

```sql
CREATE UNIQUE INDEX uq_reservations_active_user_slot
    ON reservations (user_id, slot_id)
    WHERE status = 'RESERVED';
```

이 인덱스는 동일 사용자의 중복 예약만 막는다. 서로 다른 사용자에 의한 정원 초과는 막지 않으므로 Baseline의 핵심 Race Condition은 그대로 재현할 수 있다.

### waitlists

| 컬럼 | 권장 타입 | Null | 설명 |
|---|---|---:|---|
| id | bigint | N | 대기 식별자 |
| user_id | bigint | N | users FK |
| slot_id | bigint | N | slots FK |
| status | varchar(20) | N | `WAITING`, `NOTIFIED`, `RESERVED`, `CANCELED` |
| created_at | timestamptz | N | 등록 시각 |
| notified_at | timestamptz | Y | 알림 성공 시각 |

동일 사용자가 동일 슬롯에 활성 대기를 중복 생성하지 못하게 하려면 다음 partial unique index가 적합하다.

```sql
CREATE UNIQUE INDEX uq_waitlists_active_user_slot
    ON waitlists (user_id, slot_id)
    WHERE status IN ('WAITING', 'NOTIFIED');
```

이 인덱스의 선두 컬럼은 `user_id`이므로 대기자 조회 성능 실험의 `(slot_id, status, created_at)` 복합 인덱스를 대신하지 않는다.

## 3. 데이터 무결성의 두 층

### 처음부터 지켜야 하는 규칙

| 규칙 | 애플리케이션 검증 | DB 방어선 |
|---|---|---|
| `0 <= reserved_count <= capacity` | Slot 도메인 메서드 | Check Constraint |
| 동일 사용자 활성 예약 최대 1개 | 사전 조회 | Partial Unique Index |
| 동일 사용자 활성 대기 최대 1개 | 사전 조회 | Partial Unique Index |
| 취소와 `reserved_count - 1`의 원자성 | 하나의 `@Transactional` | 하나의 DB Transaction |
| 존재하지 않는 사용자/슬롯 참조 금지 | 조회 후 오류 | Foreign Key |
| 예약/대기 상태 값 제한 | enum | Check Constraint 또는 PostgreSQL enum 대신 varchar check |

애플리케이션의 사전 조회는 친절한 오류 코드를 만들기 위한 것이고, DB 제약은 동시 요청 사이에서도 마지막 방어선 역할을 한다.

### Baseline에서 의도적으로 보장하지 않는 규칙

Baseline 예약은 아래의 read-check-write 흐름을 Lock 없이 수행한다.

```text
Slot SELECT
-> reserved_count < capacity 검사
-> reserved_count 증가
-> Reservation INSERT
-> COMMIT
```

여러 사용자가 동시에 같은 값을 읽을 수 있으므로 다음 중 하나가 나타날 수 있다.

- 여러 Reservation이 `RESERVED`가 되었지만 `reserved_count`에는 일부 증가만 반영되는 lost update
- `reserved_count`와 실제 활성 Reservation 수 불일치
- DB Check Constraint는 통과했지만 실제 활성 예약 수가 capacity를 초과함

즉, `reserved_count <= capacity`만 검사해서는 전체 정합성을 보장할 수 없다. 아래 두 값을 함께 측정해야 한다.

```sql
SELECT reserved_count, capacity FROM slots WHERE id = :slotId;

SELECT count(*)
FROM reservations
WHERE slot_id = :slotId
  AND status = 'RESERVED';
```

## 4. 주요 데이터 접근 패턴

| 기능 | 조건/정렬 | 쓰기 |
|---|---|---|
| Slot 조회 | `slots.id` | 없음 |
| 예약 생성 | `slots.id`, 활성 `(user_id, slot_id)` | Slot 증가, Reservation 추가 |
| 예약 취소 | `reservations.id` | Reservation 취소, Slot 감소 |
| 대기 등록 | `slots.id`, 활성 `(user_id, slot_id)` | Waitlist 추가 |
| 대기 취소 | `waitlists.id` | Waitlist 취소 |
| 사용자 대기 조회 | `waitlists.user_id` | 없음 |
| 빈자리 알림 대상 | `slot_id`, `status = WAITING`, `created_at` 순 | 알림 성공 후 상태/시각 변경 |

Primary Key, Foreign Key 지원 인덱스, 두 개의 무결성용 partial unique index 외에 성능용 인덱스는 Baseline에 추가하지 않는다. 특히 아래 인덱스는 `EXPLAIN ANALYZE` 전후 비교를 위해 보류한다.

```text
(slot_id, status, created_at)
```

PostgreSQL은 Foreign Key 생성 시 참조하는 쪽 컬럼에 인덱스를 자동 생성하지 않는다. 다만 `slot_id` 단일 인덱스를 Baseline부터 넣으면 대기자 조회 실험의 Seq Scan 재현에 영향을 줄 수 있으므로, 실험 목적과 삭제 성능을 함께 보고 단계적으로 추가한다.

## 5. 시간 데이터 기준

- DB에는 `timestamptz`로 저장하고 애플리케이션 내부 기준은 UTC로 통일한다.
- API에서 Offset이 없는 `LocalDateTime`을 받으면 서버 시간대에 따라 의미가 달라지므로, 외부 API 응답은 Offset을 포함하는 ISO-8601 형식을 권장한다.
- 예: `2026-10-25T19:00:00+09:00`
- `created_at`, `canceled_at`, `notified_at`은 서버에서 생성한다.

## 6. 알림과 상태 데이터 경계

예약 취소 Transaction에는 다음 두 변경만 포함한다.

```text
Reservation: RESERVED -> CANCELED
Slot: reserved_count -> reserved_count - 1
```

Commit 이후 이벤트로 대기자를 조회하고 알림을 시뮬레이션한다. 알림 처리 예외는 기록하되 이미 Commit된 취소를 되돌리지 않는다. `NOTIFIED`와 `notified_at`은 알림 시뮬레이션 성공 후 별도 Transaction에서 함께 갱신해야 한다.

알림 전달 자체와 DB 상태 변경 사이를 원자적으로 만들 수는 없다. Baseline에서는 이 한계를 기록하고, MQ/Outbox는 후속 Backlog로 남긴다.

## 7. 분석용 데이터셋

### 기능 검증용 소규모 Seed

- 사용자: 최소 10명
- Slot: 예약 가능 1개, Full 1개, capacity가 2 이상인 Slot 1개
- 예약: 활성/취소 상태 각각 포함
- 대기: 네 상태를 각각 포함

Seed는 고정 ID에 의존하기보다 테스트별로 생성하고 반환된 ID를 사용한다. 로컬 시연용 데이터만 별도 profile에서 고정 생성한다.

### 동시성 실험용

- Slot capacity: 1
- 초기 reserved_count: 0
- 서로 다른 사용자: 100, 300, 500명 구간
- 각 사용자는 동일 Slot에 요청 1회
- 반복 실행 전 데이터 초기화
- 매 실행마다 성공 HTTP 수, 활성 Reservation 수, Slot reserved_count를 함께 기록

동일 사용자의 재시도는 중복 예약 제약 실험이지 정원 초과 실험이 아니므로 별도 시나리오로 분리한다.

### Waitlist 조회 성능 실험용

행 수를 `1,000`, `100,000`, `1,000,000`으로 늘리며 다음 두 분포를 모두 측정한다.

1. Hot Slot: 특정 Slot에 WAITING 데이터가 집중된 최악 조건
2. Mixed: 여러 Slot과 상태에 분산된 현실적인 조건

각 규모에서 같은 SQL과 같은 파라미터로 최소 다음 값을 기록한다.

- Planning Time / Execution Time
- Seq Scan 또는 Index Scan
- Actual Rows
- Rows Removed by Filter
- 정렬 방식과 메모리 사용량
- cold/warm 실행 차이를 줄이기 위한 반복 측정값

## 8. 구현 전에 확정할 정책 공백

명세만으로 단일하게 결정되지 않는 부분은 다음과 같다.

1. 빈자리 1개 발생 시 알림 범위: 오래된 순서로 최대 100명으로 확정
2. 사용자 Waitlist 조회에 어떤 상태를 포함하고 어떤 순서로 반환할지
3. 이미 예약한 사용자가 같은 Slot에 Waitlist를 등록할 수 있는지
4. Waitlist 등록 후 Slot이 열리고 알림 상태 변경 전에 사용자가 예약에 성공한 경우 Waitlist를 어떻게 전이할지
5. 존재하지 않는 `userId`에 `USER_NOT_FOUND`를 반환할지, 테스트용 ID이므로 FK 오류만 처리할지

Baseline 구현을 진행할 때는 최소 정책으로 다음을 권장한다.

- 한 번의 빈자리 이벤트에서 Slot 지정/조건 대기를 합쳐 생성 시각 순으로 최대 100명 알림
- 사용자 조회는 모든 상태를 최신 등록 순으로 반환
- 활성 예약 보유자는 같은 Slot 대기 등록 불가
- 예약 성공 시 해당 사용자의 `WAITING` 또는 `NOTIFIED` 대기가 있으면 `RESERVED`로 종료
- 존재하지 않는 사용자는 `USER_NOT_FOUND`로 명시적으로 거절

네 번째 권장안은 문서에 적힌 `NOTIFIED -> RESERVED`보다 상태 전이를 넓힌다. 엄격히 문서의 전이만 따르려면 알림 처리와 예약 요청 사이의 경쟁 조건을 별도로 해결해야 하므로 구현 전 결정이 필요하다.

## 9. Baseline 완료 시 데이터 검증 체크리스트

- 모든 API에서 Entity가 직접 노출되지 않는다.
- 취소 성공 후 Reservation과 Slot 값이 함께 변경된다.
- 취소 실패 시 두 값 모두 변경되지 않는다.
- 알림 실패가 취소 결과를 되돌리지 않는다.
- 같은 사용자/Slot의 활성 예약과 활성 대기가 중복 생성되지 않는다.
- 단일 요청 환경에서 `reserved_count`와 활성 Reservation 수가 일치한다.
- 동시 요청 실험에서는 불일치 여부를 숨기지 않고 실제 결과로 기록한다.
- 성능 실험 전에는 `(slot_id, status, created_at)` 인덱스를 만들지 않는다.

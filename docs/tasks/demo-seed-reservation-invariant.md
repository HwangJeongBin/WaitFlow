# Demo Seed Reservation Invariant Reconciliation

> **상태**: 검증 완료  
> **관련 Issue**: 없음

## 문제

아키텍처는 `Slot.reservedCount = 활성 RESERVED Reservation 수`를 핵심 불변식으로
선언한다. 그러나 V9·V10은 실제 Reservation 없이 데모 Slot의 `reserved_count`만
증가시킨다. 2026-11-07 Compose DB 확인 결과 22개 Slot에서 총 28석의 차이가 발생했다.

## 목표

- 기존 Migration을 수정하지 않고 새 V12 Forward Fix로 Slot count를 실제 활성 예약 수와 맞춘다.
- 신규 Database와 V5 Baseline Upgrade가 V12까지 적용되고 불변식을 만족하게 한다.
- V12가 단순 초기화가 아니라 실제 활성 예약 수를 반영함을 통합 테스트로 검증한다.

## 범위 밖

- Reservation과 Slot count를 Database Trigger로 동기화
- 데모용 만석 상태를 실제 Reservation으로 다시 구성
- 과거 Slot과 Reservation 보존 정책 변경

## 기존 구현 근거

| 파일·구성요소 | 현재 역할 | 이번 작업과의 관계 |
| --- | --- | --- |
| `docs/ARCHITECTURE.md` | 핵심 예약 불변식 선언 | 실제 Seed 데이터와 불일치 |
| `V9__seed_upcoming_demo_slots.sql` | 7일 기본 일정과 가상 예약 수 Seed | Reservation 없는 count 생성 |
| `V10__add_demo_time_choices.sql` | 추가 일정과 가상 예약 수 Seed | Reservation 없는 count 생성 |
| `FlywayMigrationIntegrationTest` | 신규·Baseline Upgrade 경로 검증 | V12와 불변식 검증 확장 대상 |

## 설계

### 선택한 방식

V12는 모든 Slot을 활성 `RESERVED` Reservation과 집계해 값이 다른 행만 보정하고
`version`을 1 증가시킨다. 활성 예약 수가 capacity를 초과한 기존 데이터가 있다면 기존
Check Constraint에 의해 Migration을 실패시켜 문제를 숨기지 않는다.

### 검토한 대안

| 대안 | 장점 | 단점 | 판단 |
| --- | --- | --- | --- |
| V9·V10 직접 수정 | 신규 DB 결과가 단순함 | 적용된 Migration Checksum과 운영 규칙 위반 | 제외 |
| 모든 count를 0으로 초기화 | 구현이 단순함 | 실제 활성 예약이 있는 DB를 손상 | 제외 |
| Seed count만큼 Reservation 생성 | 만석 데모 유지 | 사용자 이력 오염과 임의 소유자 할당 | 제외 |
| 활성 예약 집계로 V12 보정 | 기존 예약 보존, 불변식 복구 | 만석 데모 데이터 감소 | 채택 |

## 구현 단계

1. V12 예약 수 보정 Migration 추가
2. 신규·Baseline·V11→V12 전환 통합 테스트 보강
3. Migration 문서와 현재 검증 수치 갱신
4. 관련·전체 회귀 및 실제 Compose DB 업그레이드 검증

## 완료 조건

- [x] V12 적용 후 모든 Slot의 count 불일치가 0건이다.
- [x] 실제 활성 예약이 있는 Slot은 해당 수로 보정된다.
- [x] 신규 DB와 V5 Baseline Upgrade가 V12에서 완료된다.
- [x] 전체 회귀와 `git diff --check`를 통과한다.

## 검증 계획

```powershell
.\mvnw.cmd --batch-mode --no-transfer-progress -Dtest=FlywayMigrationIntegrationTest test
.\mvnw.cmd --batch-mode --no-transfer-progress test
docker compose --profile app up -d --build --wait backend
git diff --check
```

확인할 결과:

- V11 상태에서 불일치가 존재하고 V12 한 건 적용 후 0건이 된다.
- 활성 예약을 추가한 Slot의 `reserved_count`가 1이 된다.
- 실제 Compose DB의 기존 22개 불일치가 0개로 줄어든다.

---

## 실제 결과

### 변경 결과

- V12는 활성 `RESERVED` Reservation을 Slot별로 집계해 값이 다른
  `reserved_count`만 갱신하고 낙관적 잠금용 `version`을 1 증가시킨다.
- 신규 DB, V5 Baseline Upgrade, V11에서 V12로의 전환 경로를 통합 테스트로
  검증한다.
- Migration 목록과 자동 테스트 수치를 V12·126건 기준으로 갱신했다.

### 검증 결과

| 항목 | 명령 또는 방법 | 결과 |
| --- | --- | --- |
| 관련 테스트 | `FlywayMigrationIntegrationTest` | 3건 통과 |
| 전체 회귀 | `.\mvnw.cmd --batch-mode --no-transfer-progress test` | 126건 통과 |
| 실제 DB | Compose V12 적용 후 Query | V12 성공, 불일치 22건·28석 → 0건·0석 |
| 백엔드 상태 | `docker compose ps backend postgres` | Backend·PostgreSQL healthy |
| Diff 검토 | `git diff --check` | 통과 |

### 계획 대비 차이

계획한 범위와 방식으로 완료했다. 실제 예약을 보존하면서 파생 count만 재구성했으며,
기존 Migration은 수정하지 않았다.

### 알려진 한계와 후속 후보

- 애플리케이션 서비스가 예약 상태와 `reserved_count`를 함께 갱신하는 현재 구조는
  유지된다. Database Trigger로 두 테이블의 관계를 상시 강제하지는 않는다.
- 다음 우선순위 후보는 데모 사용자 식별자를 신뢰하는 현재 API를 실제 인증 사용자
  소유권과 연결하는 작업이다.

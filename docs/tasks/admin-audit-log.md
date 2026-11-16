# 관리자 변경 감사 로그

> **상태**: 검증 완료  
> **관련 Issue**: 없음

## 문제

운영자는 일정 생성·정원·운영 상태와 고객 예약·대기를 변경할 수 있지만, 현재는 누가 언제
어떤 리소스를 변경했는지 영구적으로 남지 않는다. 애플리케이션 로그만으로는 Transaction
성공 여부와 운영 변경 이력을 안정적으로 연결할 수 없다.

## 목표

- 관리자 변경이 성공한 Transaction 안에서 감사 로그를 함께 저장한다.
- 최근 감사 로그를 인증된 관리자 API와 운영 화면에서 조회한다.
- 실패하거나 Rollback된 변경은 감사 로그로 남기지 않는다.

## 범위 밖

- 일반 사용자의 모든 예약 행동 기록
- 감사 로그 수정·삭제 API와 장기 보관 정책
- 필드별 전체 Snapshot 또는 민감정보 저장

## 기존 구현 근거

| 파일·구성요소 | 현재 역할 | 이번 작업과의 관계 |
| --- | --- | --- |
| `SlotAdminService` | 일정 생성·정원·상태 변경 Transaction | 성공한 변경과 감사 로그를 원자적으로 저장 |
| `AdminReservationService` | 관리자 예약 조회·취소 | 예약 취소 주체와 대상 기록 |
| `AdminWaitlistService` | 관리자 대기 조회·취소 | 대기 취소 주체와 대상 기록 |
| `SecurityConfig` | `/api/v1/admin/**` ADMIN 보호 | 감사 조회·기록 API도 동일 경계 사용 |

## 설계

### 선택한 방식

V13 Migration으로 append-only `admin_audit_logs`를 추가한다. Controller가 인증된 관리자
username을 Service에 전달하고, 각 관리자 Service는 도메인 변경이 성공한 뒤 동일 Transaction에서
행동 종류, 대상 종류·ID와 제한된 설명을 저장한다. 조회는 최근 50건으로 제한하며 Entity를
직접 반환하지 않는다.

### 검토한 대안

| 대안 | 장점 | 단점 | 판단 |
| --- | --- | --- | --- |
| 애플리케이션 로그만 기록 | 구현이 단순함 | Transaction Rollback과 조회·보존 보장이 약함 | 제외 |
| AOP로 모든 관리자 요청 기록 | 공통화 가능 | 실패 요청과 도메인 결과를 정확히 구분하기 어려움 | 제외 |
| 전체 Before/After JSON 저장 | 복원 정보가 풍부함 | 개인정보·Schema 결합과 저장량이 커짐 | 보류 |
| 성공 Transaction 내 명시적 감사 행 저장 | 정책과 대상이 명확하고 원자성 보장 | Service 호출부 변경 필요 | 채택 |

## 구현 단계

1. V13 Migration과 감사 Entity·Repository·Service·DTO 구현
2. 관리자 변경 Service에 동일 Transaction 기록 연결
3. 최근 이력 API와 운영 화면 추가
4. 통합·Frontend·전체 회귀와 Build 검증

## 완료 조건

- [x] 다섯 종류의 관리자 변경이 주체·대상·시각과 함께 저장된다.
- [x] 실패·Rollback된 변경에는 감사 로그가 생성되지 않는다.
- [x] ADMIN만 최근 감사 로그를 조회할 수 있다.
- [x] 운영 화면에서 최근 변경을 확인하고 변경 뒤 자동 갱신한다.
- [x] 관련·전체 테스트, Frontend Build와 `git diff --check`가 통과한다.

## 검증 계획

```powershell
.\mvnw.cmd test
Set-Location frontend
npm test -- --run
npm run build
git diff --check
```

---

## 실제 결과

### 변경 결과

- V13으로 append-only `admin_audit_logs`와 최근 조회 Index를 추가했다.
- 일정 생성·정원·운영 상태 변경과 관리자 예약·대기 취소를 같은 Transaction에서 기록한다.
- `GET /api/v1/admin/audit-logs`는 별도 Response DTO로 최근 50건을 반환한다.
- 운영 화면에 최근 변경 카드와 변경 후 자동 갱신을 추가했다.

### 검증 결과

| 항목 | 명령 또는 방법 | 결과 |
| --- | --- | --- |
| 관리자 통합 테스트 | `-Dtest=SlotAdminControllerIntegrationTest,AdminReservationControllerIntegrationTest,AdminWaitlistControllerIntegrationTest` | 7개 통과 |
| Migration 경로 | `-Dtest=FlywayMigrationIntegrationTest` | 3개 통과 |
| Backend 전체 회귀 | `.\mvnw.cmd test` | 135개 통과, 실패·오류 0 |
| Frontend 테스트 | `npm test -- --run` | 45개 통과 |
| Frontend Build | `npm run build` | 성공 |
| 운영자 Browser E2E | `npm run test:e2e -- operator-mutation.spec.ts` | Chromium 1개 통과 |
| Diff 검토 | `git diff --check` | 통과 |

### 계획 대비 차이

계획대로 완료했다. 전체 Snapshot 대신 행동과 제한된 설명만 저장해 개인정보와 도메인
Schema 결합을 줄였다.

### 알려진 한계와 후속 후보

- 감사 로그 수정·삭제 API는 제공하지 않지만 Database 권한 수준의 불변 저장소는 아니다.
- 최근 50건 조회만 제공하며 기간·행동별 검색과 장기 보관·Archive 정책은 배포 환경에서
  추가해야 한다.

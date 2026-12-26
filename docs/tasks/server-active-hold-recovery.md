# 서버 기준 활성 Hold 복구

> **후속 변경**: 사용자 HTTP Basic과 요청의 `userId`는 서버 Session 로그인으로 대체됐다. 현재 동작은
> [사용자 로그인](../USER_LOGIN.md)을 기준으로 한다.

> **상태**: 검증 완료
> **관련 Issue**: 없음

## 문제

프론트엔드는 진행 중 Hold를 브라우저 `localStorage`에서 복구한다. Redis에 Hold가 살아 있어도
시크릿 창, 다른 기기 또는 브라우저 저장소 정리 후에는 Hold ID를 알 수 없어 남은 시간 동안
확정하거나 취소할 수 없다. 또한 백엔드는 같은 사용자가 서로 다른 Slot에 여러 Hold를 만들 수
있지만 현재 UI는 사용자당 하나의 진행 흐름만 표현한다.

## 목표

- 활성 Hold를 사용자 ID로 조회하는 API를 제공한다.
- 사용자당 활성 Hold를 하나로 제한해 조회 결과와 UI 정책을 단일하게 만든다.
- 로컬 저장값이 없으면 프론트가 서버 Hold를 조회해 대화상자와 로컬 복구값을 복원한다.
- Redis 장애가 예약·Slot 조회 같은 기존 PostgreSQL 기능을 막지 않게 한다.

## 범위 밖

- Redis Hold를 PostgreSQL에 영속화하는 기능
- 실제 로그인 Principal 기반 사용자 식별
- 여러 활성 Hold를 한 화면에서 관리하는 기능

## 기존 구현 근거

| 파일·구성요소 | 현재 역할 | 이번 작업과의 관계 |
| --- | --- | --- |
| `ReservationHoldStore` | Hold 본문, 사용자·Slot Index와 Lua 원자성 | 사용자 전역 Index와 조회 구현 위치 |
| `ReservationHoldService` | 생성·확정·취소 정책 | 사용자 존재 검증과 활성 Hold 조회 경계 |
| `ReservationHoldController` | Hold HTTP API | 조회 Endpoint 추가 위치 |
| `frontend/src/App.tsx` | 로컬 Hold 복구 | 로컬 Miss 시 서버 복구를 연결할 위치 |

## 설계

### 선택한 방식

Redis 사용자 키를 `{waitflow:hold}:user:{userId}`로 바꾸고 생성 Lua Script가 이 키의 존재를
검사하도록 한다. Hold 본문과 사용자 키는 같은 TTL을 사용하고 취소·확정 시 Hold ID가 일치할
때만 사용자 키를 삭제한다. `GET /api/v1/users/{userId}/holds/active`는 활성 Hold가 있으면
`200`, 없으면 `204`를 반환한다.

프론트는 초기 사용자마다 서버 조회를 한 번만 수행한다. 유효한 로컬 Hold가 있으면 기존 복구를
우선하며, 서버 조회 결과가 있을 때만 로컬 저장소에 다시 기록하고 대화상자를 연다. 조회 실패는
기존 예약·조회 화면을 막지 않는다.

### 검토한 대안

| 대안 | 장점 | 단점 | 판단 |
| --- | --- | --- | --- |
| Redis `SCAN`으로 사용자 Hold 검색 | 기존 Key를 유지함 | 운영 경로에서 전체 Key 탐색, 결과가 여러 개일 수 있음 | 제외 |
| 사용자별 Hold 목록 반환 | 기존 다중 Hold 허용 | 현재 UI와 정책이 복잡해짐 | 제외 |
| 사용자당 전역 Index | O(1) 조회, UI 정책과 일치 | 기존 Slot별 중복 범위가 사용자 전체로 강화됨 | 채택 |

## 구현 단계

1. Redis 사용자 Index를 전역 범위로 바꾸고 사용자 조회를 추가한다.
2. Service·Controller API와 통합 테스트를 추가한다.
3. 프론트 API와 초기 서버 복구를 연결하고 단위·브라우저 테스트를 보강한다.
4. Hold 영구 문서와 README API 목록을 현재 정책으로 갱신한다.

## 완료 조건

- [x] 같은 사용자는 서로 다른 Slot에도 활성 Hold를 하나만 생성할 수 있다.
- [x] 활성 Hold 조회가 `200`, 미보유 사용자는 `204`를 반환한다.
- [x] 브라우저 저장값이 없어도 서버 Hold가 복원되고 확정할 수 있다.
- [x] Redis 장애가 서버 복구만 건너뛰고 일반 프론트 초기화를 막지 않는다.
- [x] Backend·Frontend 관련 테스트, Production build와 Hold E2E가 통과한다.

## 검증 계획

```powershell
.\mvnw.cmd -Dtest=ReservationHoldControllerIntegrationTest test
Set-Location frontend
npm test
npm run build
npm run test:e2e -- hold-recovery.spec.ts hold-cross-tab.spec.ts
git diff --check
```

---

## 실제 결과

### 변경 결과

- `ReservationHoldStore`: 사용자 Index를 Slot 범위에서 사용자 전역 범위로 바꾸고 사용자 ID 기반
  활성 Hold 조회를 추가했다. 생성과 해제 Lua 경계는 기존처럼 Hold 본문·사용자 Index·Slot
  Sorted Set을 함께 변경한다.
- `ReservationHoldService`, `ReservationHoldController`: 사용자 존재를 확인한 뒤 활성 Hold를
  `200` 또는 `204`로 반환하는 API를 추가했다.
- `ReservationHoldControllerIntegrationTest`, `RedisFailureIntegrationTest`: 사용자 전역 중복,
  활성 조회·해제와 Redis 장애 조회 실패 시나리오를 추가했다.
- `frontend/src/api.ts`, `frontend/src/App.tsx`: 로컬 Hold가 없을 때 사용자별 서버 조회를 한 번
  수행하고, 결과를 로컬에 저장한 뒤 기존 대화상자 흐름으로 복구한다.
- 프론트 단위 테스트와 `hold-recovery.spec.ts`는 서버 복구 성공·실패와 브라우저 저장값을 지운
  실제 새로고침 복구를 검증한다.

### 검증 결과

| 항목 | 명령 또는 방법 | 결과 |
| --- | --- | --- |
| Backend 소스·테스트 컴파일 | `.\mvnw.cmd -DskipTests test` | 119개 Main·38개 Test 소스 컴파일 성공 |
| Hold·Redis 장애 통합 테스트 | `.\mvnw.cmd "-Dtest=ReservationHoldControllerIntegrationTest,RedisFailureIntegrationTest" test` | 9개 테스트 통과, 4분 00초 |
| 전체 프론트 회귀 | `npm test` | 9개 파일, 41개 테스트 통과 |
| Production build | `npm run build` | TypeScript 및 Vite build 성공 |
| 로컬 미리보기 | `Invoke-WebRequest http://localhost:5173/` | HTTP 200 |
| 서버 복구·탭 회귀 | `npm run test:e2e -- hold-recovery.spec.ts hold-cross-tab.spec.ts` | Chromium 2개 통과 |
| Diff 검토 | `git diff --check` | 통과 |

### 계획 대비 차이

최초 구현일에는 Docker Desktop이 실행되지 않아 Testcontainers 검증을 보류했다. 2026-11-07
Docker Engine을 기동한 뒤 PostgreSQL 17·Redis 7 Testcontainers로 Hold 8개와 Redis 장애 1개,
총 9개 통합 테스트를 실행해 계획한 정합성과 장애 경계를 확인했다.

### 알려진 한계와 후속 후보

- 기존 Slot별 사용자 Index는 최대 Hold TTL인 30초 안에 자동 만료된다. Rolling 배포 직후 그
  짧은 구간에는 이전 Hold가 새 사용자 전역 조회에 나타나지 않을 수 있다.
- 현재 API는 체험 사용자 ID를 신뢰한다. 실제 서비스에서는 인증 Principal과 요청 사용자 ID를
  일치시키거나 Path에서 사용자 ID를 제거해야 한다.
- 후속 작업인 [활성 Hold 서버 상태 동기화](frontend-hold-server-reconciliation.md)에서 5초 주기와
  화면 Focus 시 서버 상태를 다시 확인해 다른 브라우저의 확정·취소 결과도 반영한다.

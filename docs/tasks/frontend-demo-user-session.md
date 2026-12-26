# 탭별 체험 사용자 세션 분리

> **후속 변경**: 사용자 HTTP Basic과 요청의 `userId`는 서버 Session 로그인으로 대체됐다. 현재 동작은
> [사용자 로그인](../USER_LOGIN.md)을 기준으로 한다.

> **후속 변경**: 사용자 선택 저장 방식은
> [Authenticated User Principal](authenticated-user-principal.md) 작업에서 탭별 Basic 인증
> 세션으로 교체됐다. 이 문서는 당시 사용자 선택 동기화 문제와 판단을 보존한다.

> **상태**: 검증 완료
> **관련 Issue**: 없음

## 문제

체험 사용자 선택은 Origin 공용 `localStorage`의 `waitflow.userId` 하나를 사용한다. 서로 다른
사용자로 여러 탭을 열 수 있지만 한 탭의 선택이 마지막 저장값을 덮어쓰므로, 다른 탭을 새로고침하면
사용자가 의도하지 않은 계정으로 바뀐다. 사용자별로 분리한 Hold 복구 키와도 사용자 선택 범위가
일치하지 않는다.

## 목표

- 선택한 체험 사용자를 탭별 `sessionStorage`에 저장한다.
- 서로 다른 탭에서 각 사용자 선택을 새로고침 후에도 독립적으로 유지한다.
- 기존 `localStorage` 선택값은 현재 탭으로 한 번 이전한 뒤 제거한다.

## 범위 밖

- 실제 사용자 인증과 로그인 세션
- 여러 기기 간 사용자 선택 동기화
- 운영자 Basic 인증 세션 변경

## 기존 구현 근거

| 파일·구성요소 | 현재 역할 | 이번 작업과의 관계 |
| --- | --- | --- |
| `frontend/src/App.tsx` | 초기 사용자 선택과 변경값 저장 | 저장 범위를 탭 세션으로 변경할 위치 |
| `frontend/src/holdStorage.ts` | 사용자별 Hold 복구 | 사용자 선택과 Hold 복구의 범위를 일치시킬 기준 |
| `frontend/e2e/hold-cross-tab.spec.ts` | 같은 사용자 탭 동기화 | 새 탭별 사용자 E2E와 함께 회귀 검증 |

## 설계

### 선택한 방식

키 이름은 호환성을 위해 `waitflow.userId`를 유지하되 저장소를 `sessionStorage`로 바꾼다. 초기화 시
현재 탭 세션값을 우선 읽고, 값이 없을 때만 기존 `localStorage` 값을 세션으로 이동한다. 형식이
잘못된 값은 제거하고, 실제 사용자 목록에 없는 ID는 App이 기존처럼 첫 사용자로 대체한다.

### 검토한 대안

| 대안 | 장점 | 단점 | 판단 |
| --- | --- | --- | --- |
| `localStorage` 유지 | 브라우저 전체에서 마지막 사용자를 기억함 | 탭별 체험 사용자가 충돌함 | 제외 |
| URL Query에 사용자 ID 저장 | 링크로 상태를 공유할 수 있음 | 데모 사용자 ID가 URL에 노출되고 모든 이동에 반영 필요 | 보류 |
| `sessionStorage` 사용 | 탭별 격리와 새로고침 복구를 함께 제공 | 새 탭은 기본 사용자부터 시작함 | 채택 |

## 구현 단계

1. 체험 사용자 저장·조회와 Legacy 이전을 별도 모듈로 분리한다.
2. App 초기화와 사용자 변경을 탭 세션 저장소에 연결한다.
3. 단위 테스트와 실제 두 탭 Chromium E2E로 독립 새로고침을 검증한다.

## 완료 조건

- [x] 두 탭이 서로 다른 사용자를 선택하고 각각 새로고침해도 선택이 유지된다.
- [x] 기존 `localStorage` 값이 현재 탭 세션으로 이전되고 제거된다.
- [x] 잘못된 저장값이나 존재하지 않는 사용자는 안전하게 기본 사용자로 대체된다.
- [x] 전체 프론트 테스트, Production build와 관련 E2E가 통과한다.

## 검증 계획

```powershell
Set-Location frontend
npm test
npm run build
npm run test:e2e -- demo-user-session.spec.ts hold-cross-tab.spec.ts
git diff --check
```

---

## 실제 결과

### 변경 결과

- `frontend/src/demoUserStorage.ts`: 탭 세션 저장·조회, 값 검증과 기존 `localStorage` 값의
  일회성 이전을 담당하는 저장 경계를 추가했다.
- `frontend/src/App.tsx`: 초기 사용자 복원과 선택 변경을 새 탭 세션 저장 모듈에 연결했다.
- `frontend/src/demoUserStorage.test.ts`, `frontend/src/App.test.tsx`: 세션 저장, Legacy 이전,
  잘못된 값 정리와 존재하지 않는 사용자 대체를 검증한다.
- `frontend/e2e/demo-user-session.spec.ts`: 실제 Chromium 탭 두 개에서 서로 다른 사용자를 선택한
  뒤 동시 새로고침해도 각 선택이 유지되는지 검증한다.

### 검증 결과

| 항목 | 명령 또는 방법 | 결과 |
| --- | --- | --- |
| 전체 프론트 회귀 | `npm test` | 9개 파일, 38개 테스트 통과 |
| Production build | `npm run build` | TypeScript 및 Vite build 성공 |
| 로컬 미리보기 | `Invoke-WebRequest http://localhost:5173/` | HTTP 200 |
| 탭 격리·Hold 회귀 | `npm run test:e2e -- demo-user-session.spec.ts hold-cross-tab.spec.ts` | Chromium 2개 통과 |
| Diff 검토 | `git diff --check` | 통과 |

### 계획 대비 차이

없음.

### 알려진 한계와 후속 후보

- 체험 사용자 선택은 인증이 아니며 탭을 닫으면 세션과 함께 사라진다. 새 탭은 첫 번째 체험
  사용자로 시작한다.
- 실제 로그인 도입 시 사용자 식별은 브라우저 저장값이 아니라 서버 인증 Principal을 기준으로
  전환해야 한다.

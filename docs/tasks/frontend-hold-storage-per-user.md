# 사용자별 예약 Hold 저장소 분리

> **상태**: 검증 완료
> **관련 Issue**: 없음

## 문제

현재 Hold 복구 데이터는 Origin 전체에서 `waitflow.activeHold` 키 하나를 사용한다. 서로 다른
체험 사용자가 여러 탭에서 Hold를 생성하면 마지막 값이 앞선 사용자의 값을 덮어써, 열린
대화상자는 유지돼도 새로고침 복구 데이터가 사라진다.

## 목표

- Hold를 사용자별 저장 키로 분리해 서로 덮어쓰지 않게 한다.
- 저장·조회·삭제와 탭 동기화가 현재 사용자 키만 다루게 한다.
- 기존 단일 키 데이터는 손실 없이 사용자별 키로 자동 이전한다.

## 범위 밖

- 사용자 한 명의 Hold 여러 개를 동시에 복구하는 기능
- 다른 브라우저·기기 사이 저장 동기화
- 백엔드 Hold 조회 API 추가

## 기존 구현 근거

| 파일·구성요소 | 현재 역할 | 이번 작업과의 관계 |
| --- | --- | --- |
| `frontend/src/holdStorage.ts` | 단일 키 Hold 저장·검증 | 사용자별 키와 Legacy 이전을 구현할 위치 |
| `frontend/src/App.tsx` | Hold 복구와 `storage` 이벤트 처리 | 현재 사용자 키만 반영하도록 변경할 위치 |
| `frontend/e2e/hold-cross-tab.spec.ts` | 같은 사용자 두 탭 동기화 | 사용자별 키 이후 기존 동기화 회귀 검증 |

## 설계

### 선택한 방식

새 키는 `waitflow.activeHold.{userId}` 형식을 사용한다. 저장 모듈 API는 사용자 ID를 명시적으로
받아 조회·삭제 범위를 제한한다. 기존 단일 키는 읽을 때 구조와 사용자 ID를 검증한 후 같은
사용자의 새 키로 이동한다. `storage` 이벤트는 지원 키인지 확인하고 이벤트 값의 사용자와 현재
사용자가 일치할 때만 처리한다.

### 검토한 대안

| 대안 | 장점 | 단점 | 판단 |
| --- | --- | --- | --- |
| 단일 키 유지 | 변경이 없음 | 사용자 간 덮어쓰기가 계속됨 | 제외 |
| 사용자별 객체 하나에 모두 저장 | 키가 하나임 | 모든 사용자 변경이 같은 이벤트로 전달됨 | 제외 |
| 사용자 ID별 독립 키 | 삭제·이벤트 범위가 명확함 | Legacy 이전 필요 | 채택 |

## 구현 단계

1. 사용자별 키 생성·판별과 Legacy 이전을 저장 모듈에 추가한다.
2. App과 테스트를 사용자 ID 명시 API로 전환한다.
3. 사용자 두 명의 저장·복구 격리 테스트와 브라우저 회귀를 수행한다.

## 완료 조건

- [x] 서로 다른 사용자의 Hold가 동시에 저장되고 독립적으로 조회된다.
- [x] 한 사용자의 확정·취소가 다른 사용자 저장값을 제거하지 않는다.
- [x] 기존 단일 키가 올바른 사용자 키로 자동 이전된다.
- [x] 전체 프론트 테스트, Production build와 Hold E2E가 통과한다.

## 검증 계획

```powershell
Set-Location frontend
npm test
npm run build
npm run test:e2e -- hold-recovery.spec.ts hold-cross-tab.spec.ts
git diff --check
```

---

## 실제 결과

### 변경 결과

- `frontend/src/holdStorage.ts`: Hold를 `waitflow.activeHold.{userId}`에 저장하고 조회·삭제 범위를
  사용자별로 제한했다. 기존 단일 키는 같은 사용자가 조회할 때 새 키로 자동 이전한다.
- `frontend/src/App.tsx`: 현재 사용자 ID를 저장 모듈에 명시하고, `storage` 이벤트 값의 사용자가
  선택된 사용자와 일치할 때만 복구 Revision과 대화상자 상태를 갱신한다.
- `frontend/src/holdStorage.test.ts`, `frontend/src/App.test.tsx`: 사용자 두 명의 동시 저장·독립 삭제,
  Legacy 이전, 다른 사용자 이벤트 격리를 검증한다.
- `frontend/e2e/hold-recovery.spec.ts`: 사용자별 키가 예약 확정 후 제거되는지 실제 Chromium에서
  확인하도록 갱신했다.

### 검증 결과

| 항목 | 명령 또는 방법 | 결과 |
| --- | --- | --- |
| 전체 프론트 회귀 | `npm test` | 8개 파일, 33개 테스트 통과 |
| Production build | `npm run build` | TypeScript 및 Vite build 성공 |
| 로컬 미리보기 | `Invoke-WebRequest http://localhost:5173/` | HTTP 200 |
| Hold 브라우저 회귀 | `npm run test:e2e -- hold-recovery.spec.ts hold-cross-tab.spec.ts` | Chromium 2개 통과 |
| Diff 검토 | `git diff --check` | 통과 |

### 계획 대비 차이

없음.

### 알려진 한계와 후속 후보

- 후속 작업인 [서버 기준 활성 Hold 복구](server-active-hold-recovery.md)에서 사용자당 활성 Hold를
  하나로 제한하고 Redis 조회를 추가해 다중 Hold와 브라우저 저장소 범위의 한계를 해소했다.
- 여러 기기에서 같은 Hold 화면을 이미 연 뒤 한쪽이 확정한 결과를 즉시 Push하는 기능은 포함하지
  않는다. 다른 화면은 새로고침하거나 서버 요청을 수행할 때 최신 상태를 확인한다.


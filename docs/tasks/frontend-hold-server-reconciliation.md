# 활성 Hold 서버 상태 동기화

> **후속 변경**: 사용자 HTTP Basic과 요청의 `userId`는 서버 Session 로그인으로 대체됐다. 현재 동작은
> [사용자 로그인](../USER_LOGIN.md)을 기준으로 한다.

> **상태**: 검증 완료
> **관련 Issue**: 없음

## 문제

서버 기준 Hold 복구로 브라우저 저장값이 없어도 진행 중 흐름을 다시 열 수 있지만, 이미 Hold
대화상자를 연 화면은 다른 브라우저나 기기에서 같은 Hold를 확정·취소해도 이를 알 수 없다.
`storage` 이벤트는 같은 브라우저 Origin의 다른 탭에만 전달되므로 오래된 대화상자가 TTL까지
남을 수 있다.

## 목표

- Hold 대화상자가 열린 동안 서버 활성 Hold 상태를 제한된 주기로 확인한다.
- 화면이 다시 활성화되면 즉시 최신 상태를 확인한다.
- 다른 화면에서 Hold가 종료되면 대화상자와 로컬 값을 정리하고 예약 내역을 갱신한다.
- 확정 요청 또는 결과 미확정 상태에서는 동기화를 멈춰 서버 응답 경합을 만들지 않는다.

## 범위 밖

- WebSocket·SSE 기반 실시간 Push
- 백그라운드 탭에서의 고빈도 Polling
- 다른 기기의 사용자 선택 동기화

## 기존 구현 근거

| 파일·구성요소 | 현재 역할 | 이번 작업과의 관계 |
| --- | --- | --- |
| `GET /users/{userId}/holds/active` | Redis 활성 Hold 조회 | 다른 화면의 변경을 판정할 서버 기준 |
| `frontend/src/App.tsx` | Hold 대화상자·확정 경합·탭 동기화 | 주기·Focus 동기화를 연결할 위치 |
| `frontend/src/holdStorage.ts` | 사용자별 로컬 Hold | 서버 변경 시 정리할 브라우저 복구값 |

## 설계

### 선택한 방식

Hold 대화상자가 열린 동안 5초 간격으로 활성 Hold API를 조회하고, `window focus` 또는 문서가
다시 visible 상태가 될 때 즉시 한 번 더 조회한다. 같은 Hold면 아무것도 바꾸지 않는다. Hold가
없거나 다른 Hold로 바뀌면 현재 로컬 값과 대화상자를 정리하고 최신 Slot·예약·대기를 조회한다.

확정 요청 중이거나 타임아웃으로 결과가 미확정인 Hold는 조회 전과 응답 반영 전에 모두 제외한다.
동기화 요청 실패는 기존 대화상자를 유지해 일시적인 Redis·네트워크 장애를 예약 실패로 오인하지
않는다.

### 검토한 대안

| 대안 | 장점 | 단점 | 판단 |
| --- | --- | --- | --- |
| WebSocket/SSE | 즉시 반영 | 서버 연결·재접속·배포 구성이 과함 | 보류 |
| 1초 Polling | 빠른 반영 | 30초 Hold에 불필요한 요청이 많음 | 제외 |
| 5초 Polling + 화면 활성화 | 요청이 제한되고 복귀 시 즉시 반영 | 최대 5초 지연 | 채택 |

## 구현 단계

1. App에 활성 Hold 서버 조정 Effect와 경합 Guard를 추가한다.
2. 서버 제거·조회 실패·확정 중 무시를 Component 테스트로 검증한다.
3. 실제 Chromium에서 서버 Hold 종료 후 Focus 동기화를 검증한다.

## 완료 조건

- [x] 서버에서 현재 Hold가 사라지면 5초 안에 대화상자와 로컬 값이 정리된다.
- [x] 화면 Focus 복귀 시 기다리지 않고 최신 상태를 반영한다.
- [x] 확정 처리와 결과 미확정 상태는 동기화가 닫거나 덮어쓰지 않는다.
- [x] 조회 장애 시 현재 Hold 흐름을 유지한다.
- [x] 전체 프론트 테스트, Production build와 관련 E2E가 통과한다.

## 검증 계획

```powershell
Set-Location frontend
npm test
npm run build
npm run test:e2e -- hold-server-sync.spec.ts hold-timeout.spec.ts
git diff --check
```

---

## 실제 결과

### 변경 결과

- `frontend/src/App.tsx`: Hold 대화상자가 열린 동안 5초 간격, Window Focus와 문서 Visible
  전환 시 서버 활성 Hold를 조회하는 조정 Effect를 추가했다.
- 같은 Hold는 화면을 유지하고, 제거되거나 다른 Hold로 바뀌면 사용자별 로컬 값을 정리한 뒤
  Slot·예약·대기 내역을 다시 조회한다.
- 확정 처리 중과 결과 미확정 Hold는 요청 전·응답 후 Guard로 조정 대상에서 제외했다.
- `frontend/src/App.test.tsx`: 서버 제거, 조회 장애와 확정 중 Focus 경합을 검증한다.
- `frontend/e2e/hold-server-sync.spec.ts`: 실제 Chromium에서 서버 Hold 종료 후 5초 주기 안에
  대화상자와 저장값이 정리되는 흐름을 검증한다.

### 검증 결과

| 항목 | 명령 또는 방법 | 결과 |
| --- | --- | --- |
| 전체 프론트 회귀 | `npm test` | 9개 파일, 43개 테스트 통과 |
| Production build | `npm run build` | TypeScript 및 Vite build 성공 |
| 로컬 미리보기 | `Invoke-WebRequest http://localhost:5173/` | HTTP 200 |
| 서버 조정·타임아웃 E2E | `npm run test:e2e -- hold-server-sync.spec.ts hold-timeout.spec.ts` | Chromium 2개 통과 |
| Diff 검토 | `git diff --check` | 통과 |

### 계획 대비 차이

없음.

### 알려진 한계와 후속 후보

- 화면이 계속 활성 상태면 서버 변경 반영에는 최대 5초가 걸린다. Hold TTL이 30초인 현재 정책에서
  연결형 Push보다 작은 구현·운영 비용을 선택한 결과다.
- 서버 조회가 실패하면 현재 Hold를 유지하고 다음 주기 또는 Focus에서 다시 시도한다. 일시 장애를
  Hold 종료로 오인하지 않는다.

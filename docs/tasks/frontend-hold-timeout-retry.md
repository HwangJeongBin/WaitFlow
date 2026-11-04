# 예약 Hold 확정 타임아웃과 재확인

> **상태**: 검증 완료
> **관련 Issue**: 없음

## 문제

예약 확정 요청의 응답이 장시간 도착하지 않으면 대화상자는 계속 `처리 중…` 상태로 남는다.
하지만 클라이언트 타임아웃은 서버 실패를 뜻하지 않으며, 요청이 PostgreSQL에 반영된 뒤 응답만
유실됐을 수도 있다. 따라서 일반적인 실패 재시도와 다르게 예약 결과를 재확인해야 한다.

## 목표

- 예약 확정 응답을 10초 동안 받지 못하면 무한 대기 상태를 해제한다.
- 타임아웃을 예약 실패로 표시하지 않고 같은 Hold ID로 결과를 다시 확인할 수 있게 한다.
- 재확인 결과가 성공 또는 실제 Hold 만료일 때 기존 정합성 흐름으로 연결한다.

## 범위 밖

- 모든 API에 공통 타임아웃 정책 적용
- 백엔드 Hold TTL 또는 확정 API 계약 변경
- 네트워크 연결 상태 자동 감지와 자동 재시도

## 기존 구현 근거

| 파일·구성요소 | 현재 역할 | 이번 작업과의 관계 |
| --- | --- | --- |
| `frontend/src/api.ts` | Fetch 요청과 API 오류 변환 | 확정 요청에 제한 시간을 적용할 위치 |
| `frontend/src/App.tsx` | Hold 확정과 서버 결과 반영 | 모호한 타임아웃 상태와 재확인 UI 처리 |
| `ReservationHoldService.confirm` | Hold ID로 기존 예약을 먼저 조회 | 같은 요청을 재확인해도 중복 예약되지 않는 근거 |

## 설계

### 선택한 방식

확정 API 호출에만 `AbortController` 기반 10초 제한을 적용하고, Abort를
`REQUEST_TIMEOUT` 오류로 변환한다. 화면은 이 오류를 받으면 Hold 대화상자를 유지하고
로컬 만료 타이머가 닫지 못하게 한 뒤, 버튼을 `예약 상태 다시 확인`으로 바꾼다. 사용자가
누르면 동일한 Hold ID로 확정 API를 다시 호출한다.

### 검토한 대안

| 대안 | 장점 | 단점 | 판단 |
| --- | --- | --- | --- |
| 타임아웃 즉시 실패 처리 | UI가 단순함 | 이미 성공한 예약을 실패로 오인할 수 있음 | 제외 |
| 자동 무한 재시도 | 사용자 조작이 없음 | 장애 중 요청이 계속 누적됨 | 제외 |
| 같은 Hold ID 수동 재확인 | 모호한 결과를 멱등하게 확인 | 사용자 입력이 한 번 더 필요함 | 채택 |

## 구현 단계

1. 확정 API에 제한 시간과 전용 오류 코드를 추가한다.
2. Hold 대화상자에 타임아웃 안내와 재확인 상태를 추가한다.
3. 타임아웃 후 성공·만료 흐름을 테스트하고 전체 회귀를 수행한다.

## 완료 조건

- [x] 확정 요청이 10초 후 `REQUEST_TIMEOUT`으로 종료된다.
- [x] 타임아웃 후 대화상자와 Hold ID가 유지되고 재확인 버튼이 제공된다.
- [x] 재확인 성공은 예약 완료로, 실제 만료는 다시 선택 안내로 처리된다.
- [x] 프론트엔드 전체 테스트와 Production build가 통과한다.

## 검증 계획

```powershell
Set-Location frontend
npm test
npm run build
git diff --check
```

---

## 실제 결과

### 변경 결과

- `frontend/src/api.ts`: 확정 요청에 10초 제한을 적용하고 브라우저별 Abort 객체를
  `REQUEST_TIMEOUT`으로 변환한다.
- `frontend/src/App.tsx`: 타임아웃을 실패가 아닌 결과 미확정 상태로 유지하고, 로컬 Hold
  시간이 지난 뒤에도 동일 Hold ID를 재확인할 수 있게 했다.
- `frontend/src/styles.css`: 타임아웃 원인과 중복 예약 없이 재확인할 수 있다는 안내 상자를
  추가했다.
- `frontend/src/api.test.ts`, `frontend/src/App.test.tsx`: 실제 Abort 변환과 타임아웃 후 재확인
  성공 흐름을 검증한다.
- `frontend/e2e/hold-timeout.spec.ts`: 11초 지연 응답을 재현해 실제 Chromium에서 재확인까지
  검증하며, 390×844 화면에서 재확인 버튼이 뷰포트 안에 있는지도 확인한다.
- `frontend/vite.config.ts`: Windows에서 fork worker 시작이 반복적으로 지연되는 문제를 피해
  표준 테스트가 `vmThreads` 단일 워커를 사용하도록 안정화했다.

### 검증 결과

| 항목 | 명령 또는 방법 | 결과 |
| --- | --- | --- |
| 전체 프론트 회귀 | `npm test` | 7개 파일, 22개 테스트 통과 |
| Production build | `npm run build` | TypeScript 및 Vite build 성공 |
| 브라우저 E2E | `npm run test:e2e -- hold-timeout.spec.ts` | Chromium 1개 통과 |
| 모바일 배치 | Playwright 390×844 viewport | 재확인 버튼 viewport 내 노출 확인 |
| Diff 검토 | `git diff --check` | 통과 |

### 계획 대비 차이

- 실제 네트워크 지연 UI를 검증하기 위해 백엔드 없이 API를 Mock하는 독립 Playwright
  시나리오를 추가했다. Docker Desktop이 꺼진 상태에서도 동일한 지연을 재현할 수 있다.
- 기본 fork pool이 코드 실행 전에 worker 시작 제한 시간을 넘겨 `vmThreads` 단일 워커로
  테스트 실행 방식을 안정화했다.

### 알려진 한계와 후속 후보

- 자동 재시도는 하지 않으며 사용자가 결과 재확인을 선택해야 한다.
- 타임아웃은 결과가 모호하고 서버 멱등성이 보장되는 Hold 확정 API에만 적용했다. 다른 API의
  공통 제한 시간은 별도 정책 결정이 필요하다.


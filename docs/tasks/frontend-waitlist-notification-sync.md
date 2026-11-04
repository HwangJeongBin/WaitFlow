# 빈자리 알림 상태 자동 갱신

> **상태**: 검증 완료
> **관련 Issue**: 없음

## 문제

백엔드에서 빈자리 알림 대상이 `WAITING → NOTIFIED`로 전환돼도 이미 열린 고객 화면은 수동
새로고침 전까지 `알림 대기 중`으로 표시한다. 사용자는 외부 알림을 받고 돌아와도 먼저 새로고침을
눌러야 `지금 예약 가능` 상태와 예약 버튼을 볼 수 있다.

## 목표

- 고객 화면이 활성 상태일 때 제한된 주기로 Slot·예약·대기 상태를 갱신한다.
- 창 Focus 또는 문서 Visible 복귀 시 즉시 최신 상태를 확인한다.
- `WAITING → NOTIFIED` 전환을 감지하면 사용자 안내와 예약 버튼을 노출한다.
- 백그라운드 조회 실패가 현재 화면이나 기존 안내를 오류 상태로 바꾸지 않게 한다.

## 범위 밖

- WebSocket·SSE Push
- 브라우저 Notification 권한 요청
- 백그라운드 탭에서의 지속 Polling

## 기존 구현 근거

| 파일·구성요소 | 현재 역할 | 이번 작업과의 관계 |
| --- | --- | --- |
| `frontend/src/App.tsx` | 사용자 예약·대기·Slot 조회와 수동 새로고침 | 백그라운드 동기화 연결 위치 |
| `Waitlist.status` | `WAITING`, `NOTIFIED`, `RESERVED`, `CANCELED` | 신규 알림 전환 판정 기준 |
| `NOTIFIED` 예약 버튼 | 알림된 Slot의 예약 흐름 진입 | 자동 갱신 후 바로 제공할 사용자 행동 |

## 설계

### 선택한 방식

고객 화면에서 대화상자와 사용자 작업이 없을 때 15초 간격으로 Slot·예약·대기를 병렬 조회한다.
문서가 숨겨져 있으면 주기 조회를 건너뛰고, Window Focus 또는 Visible 복귀 시 즉시 조회한다.
이전 대기 목록과 새 목록을 ID로 비교해 `WAITING → NOTIFIED`가 처음 관찰된 경우에만 성공 안내를
표시한다.

백그라운드 요청은 화면 Loading 상태를 바꾸지 않고 실패도 조용히 무시한다. 다음 주기·Focus 또는
사용자의 수동 새로고침이 다시 시도할 수 있으므로 일시 장애를 사용자 작업 실패로 표시하지 않는다.

### 검토한 대안

| 대안 | 장점 | 단점 | 판단 |
| --- | --- | --- | --- |
| WebSocket/SSE | 즉시 반영 | 연결·재접속·배포 복잡도가 큼 | 보류 |
| 수동 새로고침 유지 | 추가 요청 없음 | 알림 후 행동 단계가 불필요하게 늘어남 | 제외 |
| 15초 Polling + 화면 복귀 | 구현이 단순하고 요청을 제한함 | 최대 15초 지연 | 채택 |

## 구현 단계

1. 최신 대기 상태 Ref와 고객 활동 동기화 Effect를 추가한다.
2. 전환 감지·Focus 즉시 갱신·조회 실패 보존을 Component 테스트로 검증한다.
3. 실제 Chromium에서 주기 갱신 후 예약 버튼 노출을 검증한다.

## 완료 조건

- [x] 활성 고객 화면은 15초 안에 `NOTIFIED` 상태를 반영한다.
- [x] Focus 복귀 시 주기를 기다리지 않고 상태를 갱신한다.
- [x] 전환 시 안내와 `예약하기` 버튼이 노출된다.
- [x] 백그라운드 조회 장애 시 기존 화면 상태를 유지한다.
- [x] 전체 프론트 테스트, Production build와 관련 E2E가 통과한다.

## 검증 계획

```powershell
Set-Location frontend
npm test
npm run build
npm run test:e2e -- waitlist-notification-sync.spec.ts
git diff --check
```

---

## 실제 결과

### 변경 결과

- `frontend/src/App.tsx`: 사용자 작업이 없는 고객 화면에서 15초 간격, Window Focus와 문서
  Visible 복귀 시 Slot·예약·대기를 병렬 갱신하는 Effect를 추가했다.
- 최신 대기 상태를 Ref로 유지해 같은 Waitlist의 `WAITING → NOTIFIED` 전환을 처음 관찰한
  경우에만 성공 안내를 표시한다.
- 숨겨진 문서, 운영 화면, Loading·대화상자 상태에서는 주기 요청을 건너뛴다. 조회 실패는 화면을
  바꾸지 않고 다음 주기 또는 Focus에서 다시 시도한다.
- `frontend/src/App.test.tsx`: Focus 즉시 갱신, 전환 안내·예약 버튼과 조회 장애 상태 보존을 검증한다.
- `frontend/e2e/waitlist-notification-sync.spec.ts`: 실제 Chromium에서 외부 Focus 이벤트 없이
  15초 주기 안에 `지금 예약 가능` 상태가 나타나는지 검증한다.

### 검증 결과

| 항목 | 명령 또는 방법 | 결과 |
| --- | --- | --- |
| 전체 프론트 회귀 | `npm test` | 9개 파일, 45개 테스트 통과 |
| Production build | `npm run build` | TypeScript 및 Vite build 성공 |
| 로컬 미리보기 | `Invoke-WebRequest http://localhost:5173/` | HTTP 200 |
| 빈자리 알림 주기 E2E | `npm run test:e2e -- waitlist-notification-sync.spec.ts` | Chromium 1개 통과 |
| Diff 검토 | `git diff --check` | 통과 |

### 계획 대비 차이

없음.

### 알려진 한계와 후속 후보

- 활성 화면의 반영에는 최대 15초가 걸린다. 즉시성이 더 중요해지면 WebSocket·SSE로 교체할 수 있다.
- 브라우저 시스템 Notification은 권한·사용자 선호 정책이 필요하므로 포함하지 않았다. 현재 외부
  Webhook 전달과 앱 화면 갱신은 서로 독립적인 경계다.

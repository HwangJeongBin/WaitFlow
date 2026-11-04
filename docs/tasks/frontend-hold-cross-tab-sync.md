# 브라우저 탭 간 예약 Hold 동기화

> **상태**: 검증 완료
> **관련 Issue**: 없음

## 문제

Hold 복구 데이터는 `localStorage`를 사용하므로 여러 탭이 값을 공유하지만, 이미 열린 화면의
React 상태는 자동으로 바뀌지 않는다. 한 탭에서 예약을 확정·취소해 저장값을 제거해도 다른
탭에는 오래된 Hold 대화상자가 남아 사용자가 다시 확정하려 할 수 있다.

## 목표

- 다른 탭에서 같은 Hold가 확정·취소·만료되면 현재 대화상자를 닫고 최신 데이터를 조회한다.
- 다른 탭에서 생성된 유효한 Hold는 같은 사용자 탭에서도 이어서 확인할 수 있게 한다.
- 다른 종류의 작업 대화상자를 외부 Hold가 강제로 덮어쓰지 않는다.

## 범위 밖

- 여러 브라우저나 기기 사이의 실시간 동기화
- WebSocket·SSE 서버 Push
- 예약 외 일반 화면 상태의 탭 간 동기화

## 기존 구현 근거

| 파일·구성요소 | 현재 역할 | 이번 작업과의 관계 |
| --- | --- | --- |
| `frontend/src/holdStorage.ts` | Hold 저장·검증·삭제 | `storage` 이벤트 값을 안전하게 판독할 경계 |
| `frontend/src/App.tsx` | Hold 대화상자와 최신 데이터 갱신 | 외부 변경을 화면 상태로 반영할 위치 |
| 브라우저 `storage` 이벤트 | 다른 문서의 `localStorage` 변경 알림 | 별도 서버 연결 없는 탭 간 전달 수단 |

## 설계

### 선택한 방식

저장 문자열을 부작용 없이 검증하는 함수를 공개하고 `storage` 이벤트의 `oldValue`와
`newValue`를 판독한다. 현재 Hold와 같은 이전 값이 제거되면 대화상자·처리 상태를 정리하고
`refreshAll`을 실행한다. 새 값은 상태 Revision을 올려 기존 복구 Effect가 처리하며, 다른
작업 대화상자가 열려 있으면 닫힌 다음에 복원한다.

### 검토한 대안

| 대안 | 장점 | 단점 | 판단 |
| --- | --- | --- | --- |
| 주기적 Polling | 브라우저 기능 의존이 적음 | 불필요한 API 요청과 반영 지연 | 제외 |
| BroadcastChannel | 명시적인 메시지 모델 | 저장 복구와 별도 상태 채널 관리 필요 | 보류 |
| `storage` 이벤트 | 기존 저장 생명주기와 자연스럽게 연결 | 같은 탭에서는 이벤트가 발생하지 않음 | 채택 |

## 구현 단계

1. 저장 문자열 검증 함수를 재사용 가능한 형태로 공개한다.
2. App에 외부 생성·제거 이벤트 처리와 최신 데이터 갱신을 연결한다.
3. 단위 테스트와 실제 두 탭 Chromium E2E를 추가한다.

## 완료 조건

- [x] 외부 탭에서 제거된 같은 Hold 대화상자가 닫히고 최신 데이터가 조회된다.
- [x] 외부 탭에서 생성한 유효 Hold가 같은 사용자 화면에 복원된다.
- [x] 다른 사용자·변조·다른 Hold 이벤트는 현재 대화상자를 잘못 닫지 않는다.
- [x] 전체 프론트 테스트, Production build와 두 탭 E2E가 통과한다.

## 검증 계획

```powershell
Set-Location frontend
npm test
npm run build
npm run test:e2e -- hold-cross-tab.spec.ts
git diff --check
```

---

## 실제 결과

### 변경 결과

- `frontend/src/holdStorage.ts`: 이벤트의 이전·새 저장 문자열을 브라우저 저장소 변경 없이
  검증하는 `parseActiveHold`을 추가했다.
- `frontend/src/App.tsx`: 최신 대화상자 Ref와 `storage` 이벤트를 연결해 외부 탭의 같은 Hold
  제거 시 처리 상태를 정리하고 예약·대기·Slot을 다시 조회한다.
- `frontend/src/App.tsx`: 외부 탭의 유효 Hold 생성은 화면이 비는 시점에 기존 복구 Effect가
  처리하도록 Revision을 연결했으며, 다른 사용자의 Hold는 현재 대화상자를 닫지 않는다.
- `frontend/src/App.test.tsx`, `frontend/src/holdStorage.test.ts`: 외부 생성·제거, 다른 사용자
  교체, 누락 Slot 정리와 부작용 없는 이벤트 값 파싱을 검증한다.
- `frontend/e2e/hold-cross-tab.spec.ts`: 실제 Chromium 탭 두 개에서 Hold 생성·자동 복원·확정 후
  다른 탭의 대화상자 종료와 예약 카드 갱신을 검증한다.

### 검증 결과

| 항목 | 명령 또는 방법 | 결과 |
| --- | --- | --- |
| 전체 프론트 회귀 | `npm test` | 8개 파일, 31개 테스트 통과 |
| Production build | `npm run build` | TypeScript 및 Vite build 성공 |
| 두 탭 E2E | `npm run test:e2e -- hold-cross-tab.spec.ts` | Chromium 1개 통과 |
| Diff 검토 | `git diff --check` | 통과 |

### 계획 대비 차이

체험 사용자가 탭마다 다를 수 있다는 점을 반영해 사용자 불일치 Hold는 삭제하지 않고 복원만
건너뛰도록 이전 복구 정책을 수정했다. 이벤트 리스너는 Render 직후 경합을 피하기 위해 최신
대화상자를 Ref로 판독한다.

### 알려진 한계와 후속 후보

- 후속 작업인 [사용자별 예약 Hold 저장소 분리](frontend-hold-storage-per-user.md)에서 체험 사용자별
  독립 키와 기존 단일 키 자동 이전을 적용해 사용자 간 덮어쓰기 한계를 해소했다.
- 브라우저·기기가 다른 경우에는 `storage` 이벤트가 전달되지 않으므로 서버 Push가 필요하다.


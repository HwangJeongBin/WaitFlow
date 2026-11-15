# 새로고침 후 예약 Hold 복구

> **후속 변경**: `waitflow.userId` 선택값은
> [Authenticated User Principal](authenticated-user-principal.md) 작업에서 서버가 검증한 사용자
> Principal과 탭별 인증 세션으로 교체됐다. 사용자별 Hold 키 구조와 복구 정책은 유지한다.

> **상태**: 검증 완료
> **관련 Issue**: 없음

## 문제

사용자가 예약 시간을 확보한 뒤 페이지를 새로고침하거나 브라우저를 닫았다가 다시 열면
클라이언트는 진행 중인 Hold ID를 잃는다. Redis의 Hold는 TTL까지 유지되지만 사용자는 기존
확정 화면으로 돌아갈 수 없어 시간이 끝날 때까지 해당 자리를 다시 선택하지 못할 수 있다.

## 목표

- 생성된 Hold ID와 만료 시각을 브라우저에 안전하게 보관한다.
- 재접속 시 사용자, 만료 시각, 최신 Slot을 대조한 뒤 유효한 Hold만 복원한다.
- 확정, 취소, 실제 만료 시 저장 데이터를 제거한다.
- 복원된 Hold도 기존 서버 확정·타임아웃 정합성 흐름을 그대로 사용한다.

## 범위 밖

- Hold 조회용 백엔드 API 추가
- 여러 기기 사이의 Hold 동기화
- 인증되지 않은 다른 사용자의 Hold 복구

## 기존 구현 근거

| 파일·구성요소 | 현재 역할 | 이번 작업과의 관계 |
| --- | --- | --- |
| `frontend/src/App.tsx` | Hold 생성, 타이머, 확정·취소 | 저장과 복원 생명주기를 연결할 위치 |
| `ReservationHoldService.confirm` | Hold ID 확정 및 기존 예약 멱등 조회 | 복원 데이터의 최종 판정을 서버에 위임하는 근거 |
| `localStorage`의 `waitflow.userId` | 체험 사용자 유지 | 같은 사용자 Hold인지 대조할 근거 |

## 설계

### 선택한 방식

버전이 포함된 최소 Hold 데이터만 `localStorage`에 저장한다. 읽을 때 구조와 타입, `HELD`
상태, ISO 만료 시각을 검증하고 잘못됐거나 만료된 값은 즉시 삭제한다. 초기 사용자 및 Slot
조회가 끝나면 저장된 사용자와 현재 사용자가 같고 Slot이 존재할 때만 기존 Hold 대화상자를
복원한다. 실제 존재 여부의 최종 판단은 사용자가 확정하거나 취소할 때 서버가 수행한다.

### 검토한 대안

| 대안 | 장점 | 단점 | 판단 |
| --- | --- | --- | --- |
| 메모리에만 유지 | 구현이 단순함 | 새로고침 시 상태가 사라짐 | 제외 |
| Slot 전체를 저장 | 네트워크 없이 복원 가능 | 오래된 용량·상태를 노출함 | 제외 |
| Hold 최소 정보 저장 후 최신 Slot 대조 | 최신 일정과 서버 권한을 유지함 | 초기 API 조회가 필요함 | 채택 |

## 구현 단계

1. 버전·구조·만료를 검증하는 Hold 저장 모듈을 추가한다.
2. App 초기화와 Hold 생성·종료 생명주기에 저장 모듈을 연결한다.
3. 저장 모듈 단위 테스트와 실제 브라우저 새로고침 E2E를 추가한다.

## 완료 조건

- [x] 유효한 Hold는 새로고침 후 같은 사용자에게 복원된다.
- [x] 변조·만료·사용자 불일치 데이터는 복원되지 않는다.
- [x] 확정·취소·만료 후 저장된 Hold가 제거된다.
- [x] 전체 프론트 테스트, Production build와 새로고침 E2E가 통과한다.

## 검증 계획

```powershell
Set-Location frontend
npm test
npm run build
npm run test:e2e -- hold-recovery.spec.ts
git diff --check
```

---

## 실제 결과

### 변경 결과

- `frontend/src/holdStorage.ts`: 버전 1 저장 형식과 런타임 구조·만료 검증, 선택적 Hold ID
  삭제를 구현했다. 저장소 접근이 제한돼도 예약 자체는 계속 진행된다.
- `frontend/src/App.tsx`: Hold 생성 시 저장하고 초기 사용자·Slot 조회 후 유효한 Hold
  대화상자를 복원한다. 확정, 취소, 실제 만료 시 같은 Hold ID의 저장값을 제거한다.
- `frontend/src/holdStorage.test.ts`: 정상 왕복, 다른 Hold 보호, 변조·만료 값 제거를 검증한다.
- `frontend/src/App.test.tsx`: 저장 생명주기, 같은 사용자 복원, 다른 사용자 Hold 미복원을 검증한다.
- `frontend/e2e/hold-recovery.spec.ts`: 390×844 Chromium에서 Hold 생성 후 페이지를 새로고침하고
  추가 Hold 생성 없이 기존 ID로 예약을 확정하는 흐름을 검증한다.

### 검증 결과

| 항목 | 명령 또는 방법 | 결과 |
| --- | --- | --- |
| 전체 프론트 회귀 | `npm test` | 8개 파일, 26개 테스트 통과 |
| Production build | `npm run build` | TypeScript 및 Vite build 성공 |
| 새로고침 E2E | `npm run test:e2e -- hold-recovery.spec.ts` | Chromium 1개 통과 |
| 모바일 배치 | Playwright 390×844 viewport | 복원 대화상자와 확정 버튼 노출 확인 |
| Diff 검토 | `git diff --check` | 통과 |

### 계획 대비 차이

계획대로 완료했다. 백엔드 조회 API를 추가하지 않고 저장값을 최신 사용자·Slot과 대조하며,
최종 유효성은 기존 확정·취소 API가 판정하도록 유지했다.

### 알려진 한계와 후속 후보

- 후속 작업인 [서버 기준 활성 Hold 복구](server-active-hold-recovery.md)에서 사용자별 Redis 조회를
  추가해 브라우저 저장값이 없는 경우의 복구 한계를 해소했다.
- 여러 탭의 즉시 반영은 후속 작업인
  [브라우저 탭 간 예약 Hold 동기화](frontend-hold-cross-tab-sync.md)에서 구현했다.


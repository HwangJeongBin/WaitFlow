# Operator Mutation Browser E2E

> **상태**: 검증 완료
> **관련 Issue**: 없음

## 문제

운영자 Browser E2E는 로그인, Dashboard 조회와 세션 종료만 검증한다. 일정 생성 Form의 오류
경계와 정원·운영 상태 변경은 Component 및 API 테스트에만 의존해 실제 Browser에서 인증 Header,
입력 상태, 변경 API와 성공 안내가 함께 동작하는지는 보장하지 않는다.

## 목표

- 종료 시간이 시작 시간보다 빠른 일정 등록을 Browser에서 차단하는지 검증한다.
- 기존 일정의 정원을 변경하고 사용자 성공 안내와 API 결과를 확인한다.
- 기존 일정의 운영 상태를 변경하고 사용자 성공 안내와 API 결과를 확인한다.
- 테스트가 변경한 정원과 상태를 원래 값으로 복구해 반복 실행 가능하게 유지한다.

## 범위 밖

- 삭제 API가 없는 일정의 성공 생성 Browser E2E
- 기존 고객 예약과 대기 신청의 취소
- 여러 운영자가 같은 일정을 동시에 수정하는 Browser 경쟁

## 기존 구현 근거

| 파일·구성요소 | 현재 역할 | 이번 작업과의 관계 |
| --- | --- | --- |
| `frontend/src/AdminPanel.tsx` | 일정 등록·정원·상태 변경 UI | 실제 Browser 변경 흐름 대상 |
| `frontend/src/AdminPanel.test.tsx` | 운영 Component 단위 검증 | 입력과 API 호출의 기본 회귀 근거 |
| `frontend/e2e/admin.spec.ts` | 로그인·조회·세션 E2E | 인증 및 조회 여정과 역할 분리 |
| `src/main/java/com/waitflow/slot/controller/SlotAdminController.java` | 운영 일정 변경 API | 정원·상태 변경과 복구 경계 |

## 설계

- 일정 생성 성공은 삭제할 수 없어 반복 실행 시 데이터를 누적하므로 Browser E2E에서 제외한다.
- 생성 Form은 잘못된 시간 범위를 제출해 API 호출 전 사용자 오류를 검증한다.
- 향후 일정 목록의 첫 Card를 선택하고 기존 정원과 상태를 Browser에서 읽는다.
- 정원은 기존 값보다 1 증가시키고 상태는 `OPEN ↔ CLOSED`로 전환한다.
- 각 Browser Action의 Response에서 `slotId`를 얻고 성공 Notice와 Response 값을 함께 확인한다.
- `finally`에서 Basic 인증 운영 API로 상태와 정원을 원래 값으로 복구한다.
- 복구 요청도 성공 여부를 검증해 실패한 정리가 조용히 누락되지 않게 한다.

## 구현 단계

1. 반복 가능한 운영 변경 Browser 여정을 추가한다.
2. 전체 Desktop·Mobile Browser 회귀를 실행한다.
3. Frontend 테스트·Production Build와 Diff를 확인한다.
4. 실제 결과와 한계를 문서에 기록한다.

## 완료 조건

- [x] 잘못된 일정 시간 오류가 Browser에서 검증된다.
- [x] 정원과 운영 상태 변경이 Browser와 API Response에서 검증된다.
- [x] 변경한 일정이 원래 정원과 상태로 복구된다.
- [x] 전체 Desktop·Mobile E2E와 Frontend 회귀가 통과한다.
- [x] `git diff --check`가 통과한다.

## 검증 계획

```powershell
Set-Location frontend
npm run test:e2e
npm test
npm run build
```

---

## 실제 결과

### 변경 결과

- `frontend/e2e/operator-mutation.spec.ts`: 일정 시간 오류, 정원·상태 변경과 원상 복구 여정 추가
- 기존 Playwright 설정과 CI 명령이 모든 Desktop Test를 수집하므로 별도 Workflow 분기 없이
  Container Browser 회귀에 자동 포함

### 검증 결과

| 항목 | 명령 또는 방법 | 결과 |
| --- | --- | --- |
| 운영 변경 E2E | `npx playwright test e2e/operator-mutation.spec.ts --project=chromium` | 연속 2회 통과, 원상 복구 확인 |
| 전체 Browser E2E | `npm run test:e2e` | Desktop 3개·Mobile 2개, 총 5개 통과, 13.0초 |
| Frontend 전체 테스트 | `npm test` | 6개 파일, 16개 통과 |
| Production Build | `npm run build` | 35개 Module, 성공 |
| Diff 검토 | `git diff --check` | 통과 |

### 계획 대비 차이

계획대로 기존 일정의 가역적인 변경만 Browser에서 수행했다. 일정 생성 성공은 삭제 API가 없는
도메인 정책상 테스트 데이터를 안전하게 제거할 수 없으므로 기존 Component·API Integration
검증에 남기고, Browser에서는 API 호출 전 시간 범위 오류를 확인했다.

### 알려진 한계와 후속 후보

- 일정 생성 성공과 예약·대기 취소의 Browser E2E는 영구 데이터를 남기지 않는 Fixture 또는
  정리 정책이 마련될 때 추가한다.
- 여러 운영자의 동시 수정과 권한별 변경 제한은 현재 단일 ADMIN 모델의 범위 밖이다.
- CI의 실제 Linux Chromium 결과는 Commit·Push 후 확인해야 한다.

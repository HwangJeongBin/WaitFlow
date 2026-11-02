# Operator Browser E2E

> **상태**: 검증 완료  
> **관련 Issue**: 없음

## 문제

운영 API와 각 React Component는 테스트하지만 실제 브라우저의 로그인 자격 저장, Nginx 인증
Header 전달, Dashboard 병렬 조회와 세션 복원·종료를 하나의 흐름으로 검증하지 않는다.

## 목표

- 잘못된 운영자 자격에 사용자 오류가 표시되는지 확인한다.
- 정상 로그인 후 Analytics, 일정·예약·대기 관리 영역을 확인한다.
- 새로고침 시 `sessionStorage` 자격으로 운영자 세션이 복원되는지 검증한다.
- 로그아웃 시 인증 정보가 제거되고 로그인 화면으로 돌아가는지 확인한다.

## 범위 밖

- 일정 생성·정원·상태 변경처럼 영구 데이터를 만드는 운영 작업
- 예약·대기 취소의 브라우저 자동화
- 외부 IdP와 다중 운영자 권한 모델

## 설계

- 기존 Full-stack Container와 Chromium Project를 그대로 사용한다.
- 관리 데이터를 변경하지 않는 Read-only 여정으로 반복 실행 가능하게 유지한다.
- UI의 Role, Label과 Region을 사용해 구현 Class보다 사용자에게 보이는 계약을 검증한다.
- 새로고침 전후 Dashboard와 `admin · ADMIN` Badge를 확인하고 로그아웃 후
  `waitflow.admin.authorization`이 제거됐는지 Browser Context에서 확인한다.
- 운영 화면 진입 시 URL을 `#admin`으로 유지하고 App 시작 시 해당 Hash이면 저장된 자격으로
  세션을 복원해 새로고침 후에도 Dashboard Context를 보존한다.

## 완료 조건

- [x] 로그인 실패와 성공 Browser E2E 구현
- [x] Analytics·일정·예약·대기 영역 로딩 검증
- [x] 세션 복원과 로그아웃 정리 검증
- [x] 새로고침 시 운영 화면 Context 유지 구현
- [x] Chromium 전체 E2E와 Frontend 회귀 통과

## 검증 계획

```powershell
docker compose --profile app up --build --wait --wait-timeout 240
Set-Location frontend
npm run test:e2e
npm test
npm run build
```

---

## 실제 결과

### 변경 결과

- `frontend/e2e/admin.spec.ts`: 로그인 실패·성공, Dashboard 조회, 세션 복원과 로그아웃 여정 추가
- `frontend/src/App.tsx`: 운영 화면 URL을 `#admin`으로 유지하고 새로고침 시 운영 Context 복원
- `README.md`: 운영자 UI의 Playwright 검증 근거 반영

### 검증 결과

| 항목 | 명령 또는 방법 | 결과 |
| --- | --- | --- |
| Chromium 전체 여정 | `npm run test:e2e` | 운영자·예약 2개 통과, 8.0초 |
| Frontend 단위 테스트 | `npm test` | 5개 파일, 11개 통과 |
| Frontend Production build | `npm run build` | 34개 Module, 성공 |
| Full-stack Container | `docker compose --profile app up -d --build --wait` | 5개 Service Healthy |

### 계획 대비 차이

첫 Browser 실행에서 저장된 운영자 자격은 유지되지만 새로고침 후 운영 화면에서 고객 화면으로
돌아가는 실제 UX 결함이 발견됐다. 테스트 기대를 낮추는 대신 운영 화면을 `#admin` URL 상태로
표현하고 App 시작 시 복원하도록 수정해 직접 URL 진입과 새로고침 모두 같은 동작을 보장했다.

### 알려진 한계와 후속 후보

- 운영자의 정원·상태 변경은 별도 가역적 Browser E2E로 검증하며 일정 생성 성공과 예약·대기
  취소는 아직 Browser E2E 범위 밖이다.
- 현재 Browser E2E는 Chromium Desktop과 Pixel 5·360px Viewport를 검증하며 시각적 Snapshot
  회귀는 포함하지 않는다.
- CI의 실제 Linux Chromium 결과와 실패 Artifact 업로드는 Commit·Push 후 확인해야 한다.

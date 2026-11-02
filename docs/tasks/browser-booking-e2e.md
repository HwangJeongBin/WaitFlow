# Browser Booking Journey E2E

> **상태**: 검증 완료  
> **관련 Issue**: 없음

## 문제

Backend 핵심 여정과 Frontend Component는 각각 테스트하지만 실제 브라우저에서 화면과 API를
연결한 예약 여정은 자동 검증하지 않는다. Container Smoke도 Health와 HTTP 응답만 확인해
사용자가 시간 선택, Hold 확인과 예약 확정을 수행할 수 있는지는 보장하지 않는다.

## 목표

- Chromium에서 서비스·날짜·시간 선택부터 예약 확정까지 검증한다.
- 확정된 예약이 내 예약 화면에 표시되는지 확인한다.
- 테스트가 만든 예약만 정리해 반복 실행할 수 있게 한다.
- CI 실패 시 Playwright Report와 Container 진단 정보를 보존한다.

## 범위 밖

- 모든 Browser Engine과 Mobile Device 조합
- 운영자 전체 기능과 시각적 회귀 Screenshot 비교
- 결제와 실제 외부 알림 전달

## 설계

- 고정 Slot ID나 날짜 대신 화면에 표시된 현재 예약 가능한 서비스를 선택한다.
- Hold 확정 Response에서 테스트가 만든 Reservation ID를 얻고 `finally`에서 해당 예약만
  취소한다.
- CI 안정성을 위해 Chromium 단일 Project와 Worker 1개를 사용한다.
- Trace와 Screenshot은 실패할 때만 보존하고 HTML Report를 CI Artifact로 올린다.
- 기존 Container Smoke Job에서 Full-stack이 Healthy가 된 뒤 사용자 여정을 실행한다.
- Vitest는 `src/**/*.test.*`, Playwright는 `e2e/`만 수집하도록 Test Runner 경계를 분리한다.

## 완료 조건

- [x] Playwright 설정과 Chromium 예약 여정 구현
- [x] 반복 실행을 위한 생성 데이터 정리 구현
- [x] Container Smoke CI와 실패 Report 연결
- [x] 로컬 실제 브라우저 E2E 통과
- [x] 기존 Frontend 테스트와 Production build 통과

## 검증 계획

```powershell
docker compose --profile app up --build --wait --wait-timeout 240
Set-Location frontend
npx playwright install chromium
npm run test:e2e
npm test
npm run build
```

---

## 실제 결과

### 변경 결과

- `frontend/e2e/booking.spec.ts`: 실제 예약 생성·표시·정리 사용자 여정 추가
- `frontend/playwright.config.ts`: Chromium 단일 Project, Worker 1개와 실패 Trace 설정
- `frontend/vite.config.ts`: Vitest 수집 범위를 `src` 단위 테스트로 제한
- `.github/workflows/ci.yml`: Container Smoke 이후 Playwright 실행과 실패 Report 업로드 추가
- `frontend/package.json`: `test:e2e` Script와 Playwright Test 의존성 추가

### 검증 결과

| 항목 | 명령 또는 방법 | 결과 |
| --- | --- | --- |
| Chromium 예약 여정 | `npm run test:e2e` | 1개 통과, 4.8초 |
| Frontend 단위 테스트 | `npm test` | 5개 파일, 11개 통과 |
| Frontend Production build | `npm run build` | 34개 Module, 성공 |
| Workflow 구조 | YAML Parse와 단계·정리 조건 확인 | 성공 |

### 계획 대비 차이

첫 회귀 실행에서 Vitest가 `e2e/booking.spec.ts`까지 수집해 Playwright의 `test()`를 실행하려는
충돌이 확인됐다. Vitest의 수집 범위를 `src/**/*.test.ts(x)`로 명시해 단위 테스트와 브라우저
E2E의 Runner 경계를 분리했다.

### 알려진 한계와 후속 후보

- 현재 Browser E2E는 핵심 예약 성공 여정, 운영자 조회와 Pixel 5·360px 고객·운영 여정을 검증한다.
- CI의 실제 Linux Chromium 결과와 실패 Artifact 업로드는 Commit·Push 후 확인해야 한다.
- 운영 일정 생성·취소 작업, 다른 Browser Engine과 Visual Snapshot은 안전한 정리 경계가
  마련되거나 사용자 가치가 큰 회귀가 발견될 때 추가한다.

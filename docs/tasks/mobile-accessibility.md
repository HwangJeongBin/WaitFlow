# Mobile UX and Accessibility

> **상태**: 검증 완료
> **관련 Issue**: 없음

## 문제

현재 Frontend는 `720px` 이하 반응형 CSS를 제공하지만 모바일에서 상단 예약·내 예약 메뉴가
숨겨져 주요 화면 사이를 다시 이동하기 어렵다. 예약 요약과 실행 버튼도 긴 단계형 화면의
마지막에 있어 작은 화면에서는 현재 선택과 다음 행동을 확인하기 위해 많은 스크롤이 필요하다.

운영 화면은 두 열을 한 열로 전환하지만 일정 조작 버튼과 예약·대기 카드가 작은 화면에서
충분한 터치 영역과 여백을 갖는지는 자동 검증하지 않는다. 확인 Dialog는 시각적으로는 Modal이지만
초기 Focus, `Escape`, Focus 복원과 배경 Scroll 잠금 계약이 공통 구현으로 보장되지 않는다.

Browser E2E도 Desktop Chrome만 실행하므로 이 문제들이 회귀해도 CI에서 발견할 수 없다.

## 목표

- 360px 이상 화면에서 고객·운영 핵심 화면에 수평 Scroll이 생기지 않게 한다.
- 모바일 고객이 예약과 내역 화면 사이를 항상 이동할 수 있는 주요 내비게이션을 제공한다.
- 예약 선택 정보와 핵심 실행 버튼을 작은 화면에서 쉽게 확인하고 누를 수 있게 한다.
- 반복되는 확인 Dialog에 Focus 이동·순환·복원, `Escape` 종료와 배경 Scroll 잠금을 적용한다.
- Chromium Desktop 회귀를 유지하면서 Pixel 5 Mobile 여정을 CI에서 자동 검증한다.

## 범위 밖

- Native App, PWA 설치, Offline 동작과 Push 권한 요청
- 회원 인증, 결제, Backend API 또는 Domain 정책 변경
- 전체 화면의 시각 Snapshot 기반 Pixel 비교
- Firefox·WebKit과 모든 실제 단말 조합
- WCAG 전체 항목에 대한 외부 인증 수준의 Audit
- 브랜드·색상·Typography의 전면 재설계

## 기존 구현 근거

| 파일·구성요소 | 현재 역할 | 이번 작업과의 관계 |
| --- | --- | --- |
| `frontend/src/App.tsx` | 고객 예약 단계, 내 예약, 상단 Navigation과 확인 Dialog | 모바일 주요 Navigation과 예약 실행 영역, 공통 Dialog 적용 대상 |
| `frontend/src/AdminPanel.tsx` | 운영 일정·예약 관리와 취소 Dialog | 모바일 조작 카드와 공통 Dialog 적용 대상 |
| `frontend/src/AdminWaitlistPanel.tsx` | 운영 대기 조회·취소 Dialog | 모바일 카드와 공통 Dialog 적용 대상 |
| `frontend/src/styles.css` | `980px`, `720px` 반응형 Layout | 360px 기준 Safe area·터치 영역·Overflow 계약 보강 대상 |
| `frontend/playwright.config.ts` | Desktop Chrome Project 한 개 | Chromium 기반 Mobile Project 추가 대상 |
| `frontend/e2e/booking.spec.ts` | 실제 고객 예약 성공 여정 | Desktop 회귀를 그대로 유지하며 Mobile 전용 여정과 역할 분리 |
| `frontend/e2e/admin.spec.ts` | 운영 로그인·조회·세션 여정 | 모바일 운영 화면의 대표 조회 검증 근거 |

## 설계

### 1. 모바일 정보 구조

`720px` 이하 고객 화면에는 Safe area를 고려한 하단 주요 Navigation을 제공한다.

```text
┌──────────────────────────────┐
│ WaitFlow           사용자 선택 │  ← 기존 상단 Bar
├──────────────────────────────┤
│                              │
│ 예약 또는 내 예약 Content       │
│                              │
├──────────────────────────────┤
│    예약하기       내 예약       │  ← 모바일 주요 Navigation
└──────────────────────────────┘
```

- 기존 `showCustomerSection()`과 Hash를 그대로 사용해 별도 Router를 도입하지 않는다.
- 운영 관리 진입은 기존 상단 Mode 전환을 유지한다.
- 운영 화면과 운영 로그인에서는 고객용 하단 Navigation을 표시하지 않는다.
- Navigation 높이에 `env(safe-area-inset-bottom)`을 더하고 본문·Footer에 같은 여유 공간을 둔다.
- 각 항목의 터치 영역은 최소 `44px`로 유지하고 Icon만으로 의미를 전달하지 않는다.

### 2. 고객 예약 화면

- Service 카드는 모바일에서 한 열을 유지하되 설명과 가격 정보가 한 화면에 과도하게 늘어나지
  않도록 내부 간격과 최소 높이를 조정한다.
- Calendar는 360px에서 7열을 유지하며 날짜 Button의 최소 터치 높이와 선택·예약 가능 상태의
  색상 대비를 보존한다.
- 시간은 두 열 Card를 유지하고 긴 상태 문구가 줄바꿈돼도 높이가 흐트러지지 않게 한다.
- 예약 요약은 Desktop의 Sticky Side Card를 유지하고 모바일에서는 선택 결과를 간결하게 보여주는
  Sticky Action 영역으로 전환한다. 고객용 하단 Navigation 위에 위치하며 선택 전에는 Disabled
  이유가 그대로 노출된다.
- `100vw` Section과 Scrollbar 조합에서 발생할 수 있는 수평 Overflow를 제거하고 긴 고객명과
  서비스명에는 안전한 줄바꿈 규칙을 적용한다.

### 3. 운영 화면

- 일정 생성 Form, 일정 목록, 예약·대기 목록은 한 열 Card 구조를 유지한다.
- 정원 입력·저장·상태 변경은 360px에서 두 줄까지 재배치하며 각 Button 높이를 `44px` 이상으로 한다.
- 검색과 상태 Tab은 화면 폭을 넘기지 않고 Tab 문구와 Count가 읽히도록 한다.
- 예약·대기 Card의 날짜, 고객 정보, 시간, 작업 Button 순서를 세로 읽기 순서와 DOM 순서가
  일치하도록 유지한다.
- Analytics는 두 열을 기본으로 하되 360px에서 값과 설명이 겹치면 한 열로 축소한다.

### 4. 접근 가능한 공통 Dialog

`App`, `AdminPanel`, `AdminWaitlistPanel`에 반복된 Backdrop과 Focus 동작을
`AccessibleDialog` Component로 통합한다.

공통 계약은 다음과 같다.

- 열릴 때 첫 번째 의미 있는 조작 요소로 Focus 이동
- `Tab`과 `Shift+Tab` Focus 순환
- 처리 중이 아닐 때 `Escape`와 Backdrop으로 닫기
- 닫힌 뒤 Dialog를 연 Trigger로 Focus 복원
- 열린 동안 `body` Scroll 잠금, Unmount 시 원래 상태 복원
- `role="dialog"`, `aria-modal="true"`, `aria-labelledby` 연결
- 비동기 처리 중 닫기 방지와 기존 문구·Button 상태 유지

Dialog의 Business Action과 문구는 각 화면에 남기고, 공통 Component는 표시·키보드·Focus 경계만
담당한다.

### 5. Mobile Browser E2E

Playwright에는 기존 Chromium Browser 설치를 재사용하는 `mobile-chromium` Project를 추가한다.

```text
Desktop Chrome
  ├─ booking.spec.ts
  └─ admin.spec.ts

Pixel 5 / Chromium
  └─ mobile.spec.ts
       ├─ 고객 Navigation·예약 선택·Dialog 접근성
       └─ 운영 로그인·Dashboard Layout
```

- Desktop Project에서는 `mobile.spec.ts`를 제외하고 Mobile Project는 해당 파일만 실행해 기존의
  예약 생성 여정을 두 번 수행하지 않는다.
- 고객 여정은 데이터를 확정 생성하지 않고 서비스·날짜·시간 선택, Hold Dialog 열기·닫기와
  Trigger Focus 복원을 검증한다.
- 운영 여정은 로그인과 조회까지만 수행해 반복 실행 가능한 Read-only Test로 유지한다.
- 대표 지점마다 `documentElement.scrollWidth <= innerWidth`를 확인해 수평 Overflow를 감지한다.
- 모바일 Navigation과 핵심 Action의 Bounding Box로 최소 터치 높이를 검증한다.
- Screenshot과 Trace는 기존처럼 실패 시에만 보존한다.

### 선택한 방식

기존 Component와 Toss풍 Visual Token을 유지하고, Mobile 전용 정보 구조와 공통 접근성 Primitive만
추가한다. 신규 UI Framework나 Router를 도입하지 않아 Bundle과 변경 범위를 작게 유지한다.
Mobile Test도 별도 Browser Engine을 설치하지 않고 Chromium Device Emulation을 사용해 CI 비용을
제어한다.

### 검토한 대안

| 대안 | 장점 | 단점 | 판단 |
| --- | --- | --- | --- |
| CSS Media Query만 보강 | 가장 빠르고 변경이 작음 | Navigation·Focus 회귀를 자동으로 보장하지 못함 | 제외 |
| 기존 모든 E2E를 Mobile에서도 반복 | 넓은 기능 범위 | 데이터 생성 여정 중복과 CI 시간 증가 | 제외 |
| Visual Snapshot 중심 회귀 | 작은 시각 변화까지 감지 | OS Font·Rendering 차이로 CI가 불안정해질 수 있음 | 보류 |
| Mobile 전용 Component Tree 분리 | 화면별 최적화가 쉬움 | Desktop과 Logic·접근성 동작이 중복됨 | 제외 |
| 기존 Component + Mobile Navigation + 공통 Dialog | 기능 중복 없이 핵심 UX와 접근성 개선 | 공통 Dialog 전환 시 회귀 검증 필요 | 채택 |

## 구현 단계

1. `AccessibleDialog`와 단위 테스트를 추가하고 고객·운영 Dialog를 순차 전환한다.
2. 고객용 모바일 주요 Navigation과 예약 Sticky Action 구조를 추가한다.
3. 고객·운영 화면의 720px·360px Layout, Safe area, 터치 영역과 Overflow를 보강한다.
4. Playwright에 Pixel 5 Project와 `mobile.spec.ts`를 추가한다.
5. Desktop·Mobile E2E, Frontend 단위 테스트와 Production Build를 검증한다.
6. 실제 결과와 발견한 한계를 이 문서와 README의 검증 근거에 반영한다.

## 완료 조건

- [x] 고객 화면에서 모바일 주요 Navigation으로 예약·내 예약 사이를 이동할 수 있다.
- [x] 예약 선택과 실행 상태가 360px 화면에서 수평 Scroll 없이 표시된다.
- [x] 운영 일정·예약·대기·분석 화면이 360px에서 수평 Scroll 없이 표시된다.
- [x] 핵심 모바일 Button의 터치 높이가 최소 44px다.
- [x] 모든 확인 Dialog가 Focus 이동·순환·복원과 `Escape` 종료를 지원한다.
- [x] Pixel 5 고객·운영 Browser E2E가 반복 실행 가능하게 통과한다.
- [x] 기존 Desktop E2E와 Frontend 단위 테스트·Production Build가 통과한다.
- [x] `git diff --check`가 통과하고 변경 범위가 문서와 일치한다.

## 검증 계획

```powershell
Set-Location frontend
npm test
npm run build
npm run test:e2e
```

확인할 결과:

- Vitest의 공통 Dialog Focus·Keyboard 계약
- Desktop Chrome의 기존 예약·운영 회귀
- Pixel 5 Chromium의 고객·운영 Mobile 여정
- 360px와 Pixel 5 Viewport의 수평 Overflow 부재
- 실패 시 Playwright Screenshot·Trace 생성

수동 Browser QA에서는 360x800과 390x844 Viewport로 고객 예약, 내 예약, 운영 Login과 Dashboard를
확인한다.

---

## 실제 결과

> 구현 완료 후 아래 내용을 갱신한다.

### 변경 결과

- `frontend/src/AccessibleDialog.tsx`: 닫기 Button, Focus 이동·순환·복원, `Escape`,
  Backdrop 종료와 Body Scroll 잠금을 공통 경계로 구현
- `frontend/src/AccessibleDialog.test.tsx`: Keyboard·Focus·Scroll과 처리 중 종료 차단 계약 검증
- `frontend/src/App.tsx`: 예약·대기·취소 Dialog를 공통 Component로 전환
- `frontend/src/AdminPanel.tsx`: 운영 예약 취소 Dialog를 공통 Component로 전환
- `frontend/src/AdminWaitlistPanel.tsx`: 운영 대기 취소 Dialog를 공통 Component로 전환
- `frontend/src/App.tsx`: 고객용 모바일 주요 Navigation과 예약 Sticky Action을 추가하고 Desktop과
  실행 상태 계산을 공유
- `frontend/src/styles.css`: Safe area 하단 Navigation·예약 Action Bar, 360px 달력 폭, 모바일
  Bottom Sheet Dialog, 긴 문구 줄바꿈과 고객·운영 핵심 조작의 44px 터치 영역을 반영
- `frontend/playwright.config.ts`: Desktop과 Pixel 5 Chromium Test 수집 범위를 분리
- `frontend/e2e/mobile.spec.ts`: 고객 Navigation·Hold 해제와 운영 Dashboard의 Pixel 5·360px
  Overflow 및 터치 영역 검증 추가
- `.github/workflows/ci.yml`: Full-stack Container에서 Desktop·Mobile Browser 여정을 함께 실행

### 검증 결과

| 항목 | 명령 또는 방법 | 결과 |
| --- | --- | --- |
| Frontend 전체 테스트 | `npm test` | 6개 파일, 16개 통과 |
| Desktop·Mobile E2E | `npm run test:e2e` | Desktop 2개·Mobile 2개, 총 4개 통과, 13.5초 |
| Mobile 단독 E2E | `npx playwright test --project=mobile-chromium` | Pixel 5 고객·운영 2개 통과, 6.4초 |
| Production Build | `npm run build` | 35개 Module, 성공 |
| Diff 검토 | `git diff --check` | 통과 |

### 계획 대비 차이

전체 테스트와 Production Build를 동시에 실행했을 때 기존 Hold 단위 테스트 한 건이 5초 제한을
넘겼다. 같은 관련 테스트와 전체 테스트를 단독 실행하면 모두 통과해 기능 회귀가 아닌 로컬 자원
경합으로 확인했으며, 검증 결과에는 단독 전체 회귀 수치를 기록했다.

모바일 Navigation 단계의 수동 Preview에서는 앱 내 Browser 제어 연결을 사용할 수 없어 390px
Screenshot 검토를 보류했다. Layout·Overflow의 Browser 검증은 다음 단계의 Pixel 5 E2E로
자동화해 보완한다.

Mobile E2E 첫 실행에서 `예약` 선택자가 `내 예약`까지 부분 일치해 두 Button을 반환했다. 사용자에게
보이는 이름을 바꾸지 않고 Playwright 선택자를 정확 일치로 제한했다. 또한 검증 시작 시 Docker
Desktop이 중지되어 있었지만 CLI로 기동한 뒤 전체 Stack Healthy 상태에서 최종 네 여정을 검증했다.

### 알려진 한계와 후속 후보

- 실제 iOS Safari와 Android Chrome 단말 검증은 별도 후속 작업이다.
- Visual Snapshot 회귀는 Layout이 안정된 뒤 필요한 화면부터 선택적으로 도입한다.

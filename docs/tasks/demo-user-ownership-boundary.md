# Demo User Ownership Boundary

> **후속 변경**: 사용자 HTTP Basic과 요청의 `userId`는 서버 Session 로그인으로 대체됐다. 현재 동작은
> [사용자 로그인](../USER_LOGIN.md)을 기준으로 한다.

> **후속 변경**: 이 작업의 Header 기반 사용자 컨텍스트는
> [Authenticated User Principal](authenticated-user-principal.md) 작업에서 인증 Principal로
> 교체됐다. Service 소유권 검증은 그대로 유지한다.

> **상태**: 검증 완료  
> **관련 Issue**: 없음

## 문제

사용자 API는 요청 본문이나 Path의 `userId`를 그대로 신뢰한다. 또한 예약·대기·Hold의
식별자만 알면 소유자가 아닌 데모 사용자도 취소, 변경 또는 확정을 요청할 수 있다.

## 목표

- `X-WaitFlow-User-Id`를 사용자 API의 단일 데모 사용자 컨텍스트로 사용한다.
- 본문·Path의 사용자와 컨텍스트가 다르면 요청을 거부한다.
- 예약·대기·Hold 변경 시 실제 리소스 소유자까지 Transaction 안에서 확인한다.
- Frontend의 현재 선택 사용자가 모든 사용자 API에 같은 컨텍스트로 전달되게 한다.

## 범위 밖

- 회원가입, 비밀번호, OAuth2 또는 JWT 기반의 실제 사용자 인증
- 운영자 Basic 인증 방식 변경
- 사용자·관리자 API URL 전체 재설계

## 기존 구현 근거

| 파일·구성요소 | 현재 역할 | 이번 작업과의 관계 |
| --- | --- | --- |
| `SecurityConfig` | 운영자 API만 Basic 인증 | 일반 사용자 API는 공개 상태 |
| `ReservationController` | 생성·취소·변경·사용자 조회 | 사용자와 리소스 소유권 검증 필요 |
| `ReservationHoldController` | Hold 생성·조회·확정·취소 | 확정·취소 ID만으로 접근 가능 |
| `WaitlistController` | 대기 생성·취소·사용자 조회 | 사용자와 대기 소유권 검증 필요 |
| `frontend/src/api.ts` | 사용자 API 호출 집중 지점 | 선택 사용자의 Header 전달 위치 |

## 설계

### 선택한 방식

Frontend가 현재 선택한 데모 사용자를 `X-WaitFlow-User-Id` Header로 전달한다. Backend의
HTTP 경계는 Header 누락, 존재하지 않는 사용자, 본문·Path 불일치를 공통 컴포넌트에서
검증한다. 식별자 기반 변경은 Service Transaction에서 Entity의 `userId`와 컨텍스트를
비교한다. 운영자 API는 기존처럼 소유권 제한 없이 운영 정책에 따라 처리한다.

이 Header는 사용자가 임의로 바꿀 수 있으므로 실제 인증이 아니라 데모 환경의 명시적인
소유권 경계다. 향후 인증 도입 시 Header 해석부를 인증 Principal로 교체하고 Service의
소유권 검증은 유지할 수 있다.

### 검토한 대안

| 대안 | 장점 | 단점 | 판단 |
| --- | --- | --- | --- |
| 현재처럼 본문 `userId` 신뢰 | 변경 없음 | 다른 사용자 리소스 변경 가능 | 제외 |
| 데모 사용자별 고정 비밀번호 | 인증 형태 재현 | Seed Credential과 로그인 UI가 필요 | 후속 |
| Header 컨텍스트 + 소유권 검증 | 작은 범위로 경계 명시, 교체 가능 | Header 위조를 막지 못함 | 채택 |

## 구현 단계

1. 사용자 컨텍스트와 오류 코드 추가
2. 예약·대기·Hold Controller 및 Service에 소유권 검증 적용
3. Frontend 사용자 API에 컨텍스트 Header 전달
4. Backend·Frontend 테스트와 문서 갱신

## 완료 조건

- [x] 사용자 Header가 없거나 요청 사용자와 다르면 거부된다.
- [x] 다른 사용자의 예약·대기·Hold를 변경할 수 없다.
- [x] 현재 사용자의 기존 예약 여정은 정상 동작한다.
- [x] Backend·Frontend 회귀, Frontend Build와 `git diff --check`를 통과한다.

## 검증 계획

```powershell
.\mvnw.cmd --batch-mode --no-transfer-progress test
Set-Location frontend
npm test
npm run build
git diff --check
```

---

## 실제 결과

### 변경 결과

- `DemoUserContext`가 Header 누락, 존재하지 않는 사용자와 요청 사용자 불일치를 공통으로
  검증한다.
- 예약 취소·일정 변경, 대기 취소, Hold 확정·취소는 Transaction에서 실제 리소스의
  `userId`를 확인한다. 운영자 취소 API는 기존 정책을 유지한다.
- Frontend의 모든 사용자 API 호출은 선택 사용자를 같은 Header로 전달한다.
- 통합 테스트에 Header 누락, 본문 불일치와 예약·대기·Hold 교차 사용자 변경 거부를
  추가했다.

### 검증 결과

| 항목 | 명령 또는 방법 | 결과 |
| --- | --- | --- |
| 핵심 Backend 통합 테스트 | 예약·Hold·대기 Controller 테스트 | 49건 통과 |
| 전체 Backend 회귀 | `.\mvnw.cmd --batch-mode --no-transfer-progress test` | 131건 통과 |
| Frontend 테스트 | `npm test -- --run` | 45건 통과 |
| Frontend Build | `npm run build` | 성공 |
| 실제 Compose API | Header 누락·불일치·정상 사용자 요청 | `401`·`403`·`200` 확인 |
| 실제 Browser E2E | `npm run test:e2e -- booking.spec.ts` | Chromium 1건 통과 |
| Diff 검토 | `git diff --check` | 통과 |

### 계획 대비 차이

계획한 Header 기반 데모 사용자 경계와 Service 소유권 검증 범위로 완료했다. Database
Schema와 운영자 인증 방식은 변경하지 않았다.

### 알려진 한계와 후속 후보

- `X-WaitFlow-User-Id`는 브라우저에서 변경할 수 있으므로 인증이 아니라 데모 소유권
  경계다. 공개 배포 전에는 로그인 Credential과 서버가 검증한 Principal로 교체해야 한다.
- 실제 인증을 도입해도 Service의 리소스 소유권 검증은 방어 계층으로 유지한다.

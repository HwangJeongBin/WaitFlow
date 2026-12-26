# Authenticated User Principal

> **후속 변경**: 사용자 HTTP Basic과 요청의 `userId`는 서버 Session 로그인으로 대체됐다. 현재 동작은
> [사용자 로그인](../USER_LOGIN.md)을 기준으로 한다.

> **상태**: 구현 완료  
> **관련 Issue**: 없음

## 문제

`X-WaitFlow-User-Id`는 사용자 소유권 경계를 명시하지만 클라이언트가 값을 바꿀 수 있다.
따라서 Backend가 검증한 인증 주체가 아니라 요청 Header가 사용자 신원을 결정한다.

## 목표

- 데모 사용자 Credential을 HTTP Basic으로 검증하고 사용자 ID가 포함된 Principal을 만든다.
- 사용자 API의 신원을 Header가 아닌 인증 Principal에서 가져온다.
- 운영자와 일반 사용자의 역할 및 인증 오류를 분리한다.
- Frontend에 사용자 로그인, 탭 단위 세션 복원과 로그아웃을 제공한다.

## 범위 밖

- 회원가입, 비밀번호 변경·복구와 이메일 인증
- OAuth2/OIDC 또는 JWT 발급
- 운영 환경용 Secret 관리와 계정 잠금·Rate Limit

## 설계

기존 Spring Security HTTP Basic을 확장해 `admin`은 `ROLE_ADMIN`, `user1`~`user10`은
`ROLE_USER`로 인증한다. 데모 사용자는 Database의 기존 사용자 ID에 매핑하고 공통 데모
비밀번호는 환경 변수로 주입한다. 인증 후 Controller는 `Authentication`에서 서버가 만든
사용자 Principal을 읽으며 요청 본문의 `userId`와 리소스 소유권 검증은 유지한다.

Frontend는 Basic Authorization 값을 `sessionStorage`에만 보관한다. 새로고침 시 사용자
세션 API로 Credential을 재검증하고, 탭을 닫으면 인증 정보가 사라진다.

## 구현 단계

1. 사용자 Principal과 통합 `UserDetailsService` 구현
2. 사용자 API Security 정책과 세션 조회 API 추가
3. Controller 사용자 컨텍스트를 인증 Principal 기반으로 전환
4. Frontend 사용자 로그인·복원·로그아웃 적용
5. 관련·전체 회귀, Build와 실제 Browser 검증

## 완료 조건

- [x] Credential이 없거나 틀리면 사용자 API가 `401`을 반환한다.
- [x] 인증 사용자가 다른 사용자의 본문·리소스에 접근하면 `403`을 반환한다.
- [x] 로그인·새로고침 복원·로그아웃과 기존 예약 여정이 동작한다.
- [x] Backend·Frontend 회귀, Build와 `git diff --check`를 통과한다.

## 검증 계획

```powershell
.\mvnw.cmd --batch-mode --no-transfer-progress test
Set-Location frontend
npm test -- --run
npm run build
npm run test:e2e -- booking.spec.ts
git diff --check
```

---

## 실제 결과

- `DemoUserPrincipal`과 Database 사용자 조회 기반 `UserDetailsService`를 추가했다.
- 사용자 보호 API는 Spring Security `ROLE_USER`와 인증 Principal을 사용하며, Service의
  본문·Path·리소스 소유권 검증을 방어 계층으로 유지한다.
- `/api/v1/user/session`과 고객 로그인·탭별 복원·로그아웃 UI를 추가하고, 위조 가능한
  사용자 선택 Header와 저장 모듈을 제거했다.
- 운영자와 일반 사용자는 역할이 분리되며 미인증·잘못된 자격은 표준 JSON `401`, 역할
  위반은 `403`으로 응답한다.
- Compose에 데모 사용자 비밀번호 환경 변수를 연결하고 README와 Architecture를 현재
  인증 경계에 맞게 갱신했다.
- 관리자 인증 객체는 요청마다 새로 생성해 Spring Security의 Credential 삭제 이후에도
  연속된 관리자 요청이 정상 인증되도록 했다.

## 검증 결과

- Backend 전체 회귀: 135개 통과, 실패 0, 오류 0
- Frontend 단위·컴포넌트 테스트: 43개 통과
- Frontend Production Build: 통과
- 실제 Playwright 예약 여정: 로그인 → 홀드 → 예약 확정 → 일정 변경 → 정리 통과
- Playwright 탭별 사용자 세션: 통과
- 실제 API 경계: 미인증·잘못된 자격 `401`, 타 사용자 접근 `403`, 본인 접근 `200`

## 계획 대비 차이

Database Migration이나 개별 비밀번호 Column은 추가하지 않았다. 포트폴리오 데모 범위에서는
기존 `user1`~`user10`을 Database 사용자 ID에 연결하고 공통 비밀번호를 환경 변수로 주입했다.
실제 회원 시스템을 모사하기보다 인증 Principal과 예약 정합성 경계를 명확히 검증하는 선택이다.

## 알려진 한계와 후속 후보

- 데모 사용자는 공통 비밀번호를 사용하며 회원가입·비밀번호 변경·계정 잠금을 제공하지 않는다.
- 브라우저 `sessionStorage`의 Basic 자격은 로컬 데모 전용이다. 공개 배포에서는 HTTPS와
  개별 Credential 저장소 또는 외부 IdP, 짧은 수명의 세션/토큰으로 교체해야 한다.

# 로그인 반복 요청 제한

> **상태**: 완료
> **관련 Issue**: 없음

## 문제

사용자 로그인과 운영자 HTTP Basic 인증은 비밀번호를 몇 번이든 틀릴 수 있어, 반복해서 대입하는
공격을 막지 못한다.

## 목표

- 비밀번호 반복 대입이 비밀번호 확인까지 가는 횟수를 제한한다.
- 공격자가 남의 계정을 일부러 잠글 수 없게 한다.
- 동시 요청과 가짜 `X-Forwarded-For`로 우회할 수 없게 한다.
- 정상 로그인과 한 IP에서 사용자 100명이 로그인하는 k6 준비 단계를 유지한다.

## 범위 밖

- 회원가입, 예약·대기·Hold 요청 제한, 여러 IP를 쓰는 분산 공격. 이유는
  [ADR 006](../decisions/006-login-attempt-limit.md)에 있다.

## 기존 구현 근거

| 파일·구성요소 | 현재 역할 | 이번 작업과의 관계 |
| --- | --- | --- |
| `UserSessionService` | 사용자 비밀번호 확인과 Session 발급 | 확인 전에 한도를 검사 |
| `SecurityConfig` | 운영자 HTTP Basic과 오류 응답 | 같은 제한과 `429` 응답 적용 |
| `server.tomcat.remoteip.internal-proxies` | 신뢰하는 Proxy의 `X-Forwarded-For`만 사용 | 접속 IP를 `getRemoteAddr()`로 얻음 |

## 설계

`AuthenticationManager`를 감싸 비밀번호 확인 전에 자리를 잡고, 끝나면 성공이나 실패로 정산한다.
수치, 이유와 버린 대안은 [ADR 006](../decisions/006-login-attempt-limit.md)에 기록했다.

## 완료 조건과 검증

| 지켜야 할 것 | 확인한 테스트 |
| --- | --- |
| 남의 계정을 일부러 잠글 수 없음 | `attackerCannotLockVictimOutFromAnotherAddress` |
| 동시 요청도 한도를 넘지 못함 | `concurrentWrongPasswordsReachPasswordCheckAtMostFiveTimes`, `concurrentWrongPasswordsNeverExceedAddressLimit` |
| 가짜 `X-Forwarded-For`로 우회 불가 | `changingForwardedAddressDoesNotBypassLimit`, k6 `spoofed-ip`(nginx 경유와 직접 접속) |
| 응답으로 아이디 존재를 알 수 없음 | `respondsIdenticallyForUnknownAndExistingAccounts` |
| 로그에 비밀번호 없음 | `neverLogsPasswordOrLoginId` |
| 정상 로그인 유지 | `hundredUsersLogInFromOneAddress`, `concurrentAdminRequestsWithCorrectPasswordAllSucceed`, k6 `normal` |
| 자동 해제와 `Retry-After` | `releasesWhenOldestFailureLeavesWindowEvenIfBlockedAttemptsContinue` |

---

## 실제 결과

- 비밀번호 확인까지 간 틀린 시도: 매회 1,255~1,256회 → 52회. 정상 로그인 100명은 전후 모두 성공했다.
  전체 수치는 [전후 측정](../experiments/LOGIN_ATTEMPT_LIMIT.md)에 있다.
- Backend 전체 회귀 308개, Frontend 59개 통과, Frontend build 성공.
- 여러 IP로 나눈 공격은 막지 못한다. 나머지 한계는 [ADR 006](../decisions/006-login-attempt-limit.md)에 있다.

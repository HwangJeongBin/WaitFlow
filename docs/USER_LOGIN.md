# 사용자 로그인

## 목적

예약·대기·Hold를 요청한 사람을 서버가 확실히 알게 한다. 이전에는 모든 데모 사용자가 같은
비밀번호를 썼고 요청에 사용자 ID를 넣었다. 이제 사용자마다 비밀번호가 다르고, 서버는 로그인
정보의 사용자만 사용한다.

## API

| 요청 | 결과 |
| --- | --- |
| `GET /api/v1/auth/csrf` | `204`, `XSRF-TOKEN` Cookie 발급 |
| `POST /api/v1/auth/signup` | `201`. 쓸 수 없는 아이디는 `409 LOGIN_ID_UNAVAILABLE` |
| `POST /api/v1/auth/login` | `200`과 사용자 정보. 실패는 이유와 관계없이 `401 LOGIN_FAILED`, 너무 많이 틀리면 `429 TOO_MANY_LOGIN_ATTEMPTS` |
| `POST /api/v1/auth/logout` | `204`, Session 무효화 |
| `GET /api/v1/user/session` | 로그인한 사용자 정보. 로그인하지 않았으면 `401` |

변경 요청(`POST`, `PATCH`, `DELETE`)은 `XSRF-TOKEN` Cookie 값을 `X-XSRF-TOKEN` Header로 함께
보낸다. 값이 없거나 다르면 `403 CSRF_TOKEN_INVALID`로 거절한다. 로그인하면 Token도 바뀌므로
응답을 받은 뒤 Cookie를 다시 읽어야 한다.

## 동작

- 비밀번호는 Spring Security `PasswordEncoder`로 해시해 `users.password_hash`에 저장한다.
- 로그인하면 Session ID를 새로 발급한다. 기본 유지 시간은 마지막 요청 뒤 30분이며
  `WAITFLOW_SESSION_TIMEOUT`으로 바꾼다.
- Session Cookie에는 `HttpOnly`와 `SameSite=Lax`를 적용하고 HTTPS 요청에서는 `Secure`를 켠다.
- 예약·대기·Hold API는 사용자 ID를 받지 않는다. 다른 사용자의 식별자로 요청하면 거절한다.
- `/api/v1/admin/**`은 기존 HTTP Basic, `/api/v1/internal/**`은 기존 Bearer Token을 유지한다.
  이 경로와 `/actuator/**`는 Cookie로 인증하지 않으므로 CSRF 검사를 적용하지 않는다.

## 로그인 시도 제한

사용자 로그인과 운영자 HTTP Basic 인증에서 비밀번호를 반복해서 틀리면 비밀번호를 확인하지 않고
`429`로 거절한다. `Retry-After`는 다시 시도할 수 있을 때까지 남은 초다.

| 기준 | 기본 한도 | 환경 변수 |
| --- | ---: | --- |
| 같은 IP에서 같은 아이디로 틀린 횟수 | 5회 | `WAITFLOW_LOGIN_MAX_FAILURES_PER_ACCOUNT` |
| 같은 IP에서 틀린 전체 횟수 | 30회 | `WAITFLOW_LOGIN_MAX_FAILURES_PER_ADDRESS` |
| 횟수를 세는 기간 | 최근 10분 | `WAITFLOW_LOGIN_LIMIT_WINDOW` |

- 성공한 로그인은 세지 않는다. 다른 IP에서 틀린 횟수도 내 로그인에 영향을 주지 않는다.
- 차단 중에는 맞는 비밀번호도 `429`다. 가장 오래된 실패가 10분을 넘기면 저절로 풀린다.
- 횟수는 PostgreSQL에 있어 Backend가 몇 대든 하나로 세고, 재시작해도 남는다. 아이디는 해시로 저장한다.
- 선택한 이유와 버린 대안은 [ADR 006](decisions/006-login-attempt-limit.md)과
  [ADR 007](decisions/007-shared-login-state-for-two-backends.md), 전후 수치는
  [로그인 시도 제한 전후 측정](experiments/LOGIN_ATTEMPT_LIMIT.md)에 있다.

## 데모 계정

V17은 기존 사용자와 예약 데이터를 지우지 않고 로그인 정보 Column만 추가한다. 기존 데모 사용자는
비밀번호를 설정하기 전에는 로그인할 수 없다. 저장소에는 기본 비밀번호가 없다.

1. `.env.example`을 `.env`로 복사한다.
2. `WAITFLOW_DEMO_USER_PASSWORD`에 직접 정한 값을 넣는다. `.env`는 커밋하지 않는다.
3. Backend를 다시 시작하면 `user1`~`user10`이 그 비밀번호로 로그인할 수 있다.

소스에서 직접 실행할 때는 같은 이름의 환경 변수를 Shell에 설정한다. 브라우저 E2E와 k6 예약 부하
시험도 같은 값을 사용한다.

## 한계

- 데모 계정은 환경 값 하나를 함께 쓴다. 값을 비워도 이미 저장한 해시는 지워지지 않는다.
- 로그인 응답은 가입 여부를 알리지 않지만 회원가입의 `409`로는 아이디 사용 여부를 알 수 있다.
- Session은 PostgreSQL에 있어 Backend 재시작과 1대 중단에도 유지된다. PostgreSQL이 멈추면 로그인한
  사용자의 요청도 실패한다.
- HTTPS를 앞단 Proxy에서 끝내면 그 Proxy가 `X-Forwarded-Proto: https`를 보내야 `Secure`가 켜진다.
- Backend는 신뢰하는 주소에서 온 `X-Forwarded-*`만 사용한다. Compose에서는 frontend의 고정 주소,
  직접 실행할 때는 loopback이며 `WAITFLOW_TRUSTED_PROXIES`(정규식)로 바꾼다.
- nginx는 `X-Forwarded-For`를 직접 연결한 주소로 덮어쓴다. nginx 앞에 Proxy를 더 두면 모든 요청의
  클라이언트 IP가 그 Proxy 주소로 보이므로, 그때는 nginx에 신뢰할 Proxy를 따로 지정해야 한다.
- 한 브라우저의 두 탭에서 서로 다른 계정을 쓸 수 없다.
- 여러 IP로 나눠 비밀번호를 대입하는 공격과, 같은 IP를 쓰는 사람이 일부러 틀려 그 IP의 로그인을
  막는 것은 막지 못한다.
- 한 사람이 계정을 여러 개 만드는 것과 짧은 시간의 반복 예약 요청은 아직 막지 않는다.

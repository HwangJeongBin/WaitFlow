# HTTP 요청 추적 ID

> **상태**: 검증 완료  
> **관련 Issue**: 없음

## 문제

WaitFlow는 Metric과 장애 로그를 제공하지만, 사용자가 받은 특정 HTTP 오류 응답을 서버 로그의
한 요청과 직접 연결할 식별자가 없다. 동시 예약·Cache fallback·인증 실패가 겹치면 같은 시각의
로그만으로 요청 경계를 찾기 어렵다.

## 목표

- 모든 HTTP 응답에 `X-Request-Id`를 제공한다.
- 같은 요청을 처리하는 서버 로그에 동일 ID를 MDC로 기록한다.
- 인증 실패처럼 Spring Security에서 종료되는 응답도 추적한다.
- 비정상 입력 Header는 신뢰하지 않고 서버 UUID로 교체한다.

## 범위 밖

- OpenTelemetry 분산 Trace와 Span 전파
- RabbitMQ·Webhook까지 HTTP 요청 ID를 영구 전파
- 요청 ID를 Metric Tag에 추가하는 고 Cardinality 계측

## 설계

최우선 순위 Servlet Filter가 영숫자와 `._:-`만 포함한 1~64자 `X-Request-Id`를 이어받는다.
Header가 없거나 형식이 잘못되면 UUID를 생성한다. 요청 처리 동안 MDC `requestId`에 저장하고
응답 Header에도 설정하며, 완료·예외 여부와 관계없이 이전 MDC 값을 복구한다. 로그 Level Pattern에
MDC 값을 추가하되 Metric Tag에는 넣지 않는다.

## 구현 단계

1. 요청 ID Filter와 로그 Pattern 추가
2. 유효·비정상 Header, Security 오류와 MDC 정리 테스트
3. 관측성 문서와 실제 검증 결과 갱신

## 완료 조건

- [x] 성공·`401`·`403` 응답에 요청 ID가 포함된다.
- [x] 유효한 외부 ID는 유지되고 비정상 값은 UUID로 교체된다.
- [x] 요청 처리 후 MDC가 누출되지 않는다.
- [x] 관련·전체 회귀와 `git diff --check`가 통과한다.

## 검증 계획

```powershell
.\mvnw.cmd test
git diff --check
```

---

## 실제 결과

- `HttpRequestTraceFilter`가 유효한 요청 ID를 유지하고, 누락되거나 잘못된 값은 UUID로
  교체해 응답 Header와 MDC에 함께 기록한다.
- Filter를 Spring Security보다 먼저 실행해 인증 성공뿐 아니라 `401`, `403` 응답에도
  요청 ID가 포함된다.
- 로그 Level Pattern에 `requestId`를 추가했고, HTTP 요청 밖의 비동기·백그라운드 로그는
  `requestId:none`으로 구분한다.
- Filter 단위 테스트 3개와 사용자 인증 통합 테스트 4개가 통과했다.
- 전체 백엔드 회귀 테스트 138개가 통과했다.
- Docker 실행 환경에서 프런트 프록시를 거친 `200` 응답이 입력값 `local-check-1`을
  유지했고, 잘못된 자격 증명의 `401` 응답에는 서버가 생성한 UUID가 포함됐다.
- API 응답 Body 계약은 변경하지 않고 Header만 추가했다. 비동기 메시지 전파와 분산 Trace는
  후속 범위로 남겼다.

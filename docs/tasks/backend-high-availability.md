# Backend 2대 운영

> **상태**: 완료(중복 알림 목표는 일부 미달)
> **관련 Issue**: 없음

## 문제

Backend가 1대라서 멈추면 로그인과 예약이 모두 멈춘다. 그대로 2대로 늘리면 로그인 Session과 로그인 시도
횟수가 서버 메모리에 따로 있어 로그인이 풀리고 한도가 늘어난다.

## 목표

- Backend 1대가 강제로 멈추거나 정상 종료해도 로그인과 예약이 계속된다.
- 초과 예약과 중복 알림이 없다.
- 로그인 시도 한도는 서버 수와 관계없이 그대로이고 가짜 `X-Forwarded-For`로 우회할 수 없다.
- Backend 포트를 호스트에 열지 않는다.

## 범위 밖

- 처리량 향상
- nginx, PostgreSQL, Redis, RabbitMQ 이중화와 여러 PC에 나눠 배치
- Redis가 멈췄을 때 예약 점유(Hold)를 계속하는 것

## 기존 구현 근거

서버가 1대라고 가정한 곳을 모두 찾은 결과다.

| 파일·구성요소 | 2대에서 생기는 일 | 처리 |
| --- | --- | --- |
| `HttpSession` | 다른 서버로 가면 로그인이 풀림 | PostgreSQL로 이동 |
| `LoginAttemptLimiter` | 한도가 서버 수만큼 늘어남 | PostgreSQL로 이동 |
| `ExceptionIncidentMonitor` | 한 서버가 조용하면 다른 서버가 아직 겪는 장애도 복구로 처리 | DB의 마지막 발생 시각으로 판단 |
| `DeploymentRecorder` | 동시에 뜨면 같은 배포가 두 번 기록될 수 있음 | advisory lock |
| `frontend/nginx.conf` | 시작할 때 읽은 주소를 계속 쓰고 응답을 60초 기다림 | 서버 2대 지정, 주소 재확인, 시간제한 |
| `compose.yaml`, `compose.isolated.yaml` | 컨테이너 이름과 포트가 고정되어 2대를 띄울 수 없음 | `backend-1`, `backend-2`, 포트 제거 |
| Prometheus 수집 대상 | 번갈아 다른 서버를 읽어 값이 섞임 | 두 서버를 따로 수집 |
| 경보와 Dashboard | DB 전체 값을 더하면 두 배, 1대 중단을 알 수 없음 | 전체 값은 `max`, 서버별 값은 `sum`, 1대 중단 경보 추가 |
| CI와 k6 기본 주소 | 호스트의 8080을 사용 | nginx 경유, CI에 1대 중단 확인 추가 |

다음은 이미 여러 서버에서 안전해 바꾸지 않았다.

| 구성요소 | 안전한 이유 |
| --- | --- |
| 데모 일정 생성 | UNIQUE 제약과 `ON CONFLICT DO NOTHING` |
| 알림 발송 | `SKIP LOCKED`, 임대 시간, `Idempotency-Key` |
| Outbox 발행과 Consumer | 임대 시간, Inbox, advisory lock |
| DLQ 자동 재처리, 장애 후속 작업 | advisory lock, 임대 시간 |
| 예약, 취소, 변경 | 조건부 UPDATE, 행 Lock, DB 제약 |

서버마다 남는 차이는 둘이다. 장애 분석에 붙는 최근 로그는 그 서버의 것만 담고, DLQ 적체 Metric은 두 서버가
같은 값을 낸다.

## 설계

Session과 로그인 시도 횟수를 PostgreSQL에 두고 nginx가 두 서버에 번갈아 보낸다. Redis, 서버 고정과의
비교, 재시도 규칙, 조회 Cache 기본값을 끈 이유는
[ADR 007](../decisions/007-shared-login-state-for-two-backends.md)에 있다.

## 구현 단계

1. 코드를 바꾸기 전에 2대로 띄워 문제를 재현한다.
2. 저장소를 비교해 ADR로 남긴다.
3. 로그인 상태, 장애 모듈, nginx와 배포 구성을 바꾼다.
4. 같은 도구와 조건으로 다시 잰다.

## 완료 조건

- [x] 1대를 강제로 멈추거나 정상 종료해도 로그인 유지, 예약과 취소 계속
- [x] 초과 예약, 예약 수 불일치, 활성 예약 중복 0건
- [ ] 중복 알림 0건. 강제 종료 때 같은 알림이 두 번 갈 수 있다(2회 중 1회, 4건). 같은 `Idempotency-Key`로
  수신처가 걸러야 한다
- [x] 로그인 한도가 서버 수와 무관, 가짜 `X-Forwarded-For`로 우회 불가
- [x] Backend 포트 비공개
- [x] nginx가 이미 전달한 `POST`를 다른 서버로 다시 보내지 않음

## 결과

- 1대가 죽어도 로그인은 풀리지 않는다. 죽는 순간 처리 중이던 요청은 0~6건 실패했다(4회).
- 서버가 죽지 않고 응답 없이 멈추면 약 13초 동안 18~32건이 실패한다. `504`를 받은 예약이 나중에 처리될 수 있다.
- Redis가 멈추면 로그인과 직접 예약, 취소는 계속되고 화면의 일반 예약은 점유 단계에서 거절된다.

수치와 조건은 [Backend 2대 전후 측정](../experiments/BACKEND_HA.md)에 있다. CI에 추가한 확인 단계는 GitHub에서
아직 실행하지 않았고, 같은 내용을 로컬 Compose에서 확인했다.

시작 상태는 커밋 `d144d56`에 로그인 시도 제한의 미커밋 변경을 더한 것이며 tree는
`6fbcb1f14c3e840faf63bc5442e402023c28dbf9`이다.

# 장애 자동 대응

> **상태**: 자동 테스트 통과, 실제 Slack·GitHub·Claude 연동은 미확인
>
> **관련 Issue**: 없음

## 문제

Prometheus 경보는 Alertmanager UI나 외부 Webhook까지만 전달된다. 장애가 언제 시작되고 복구됐는지,
당시 상태가 어땠는지, 무엇을 확인해야 하는지는 사람이 직접 모아 기록해야 한다.

## 목표

- 경보를 장애 1건으로 기록하고 중복 전송, 복구, 재발을 구분한다.
- 장애마다 알림을 보내고 GitHub Issue를 1건만 만든다.
- 수집한 지표와 로그를 근거로 AI가 추정한 원인과 권고를 Issue 댓글로 남긴다.
- 알림 채널, GitHub, AI가 멈춰도 경보 수신과 예약 기능에 영향을 주지 않는다.

## 범위 밖

- 롤백, 차단, 재시작의 자동 실행. Issue에 권고로만 적는다.
- DLQ 자동 재처리. 이 브랜치에서 갈라진 별도 브랜치에서 시도한다.
- Issue 자동 종료

## 기존 구현 근거

| 파일·구성요소 | 현재 역할 | 이번 작업과의 관계 |
| --- | --- | --- |
| `waitflow-alerts.yml` | Outbox와 Delivery 경보 | Backend 중단, 5xx, DLQ 경보 추가 |
| `alertmanager-webhook.yml` | 외부 Webhook 전송 | 유지하고 `alertmanager-incident.yml`을 별도로 추가 |
| `RabbitNotificationConfiguration` | Queue와 DLQ 선언 | DLQ 이름만 참조해 메시지 수를 측정 |
| `notification_outbox` | 예약 알림 발행 | 사용하지 않음. 장애 작업은 별도 Table에 저장 |

## 설계

### 선택한 방식

1. Alertmanager가 Bearer Token과 함께 경보를 보낸다.
2. 장애 기록과 후속 작업을 한 Transaction으로 저장하고 바로 202를 반환한다.
3. 전용 Thread 2개가 작업을 처리한다. AI 분석은 별도 Thread라 알림과 Issue 생성을 막지 않는다.
4. 실패한 작업은 간격을 늘려 재시도하고 최대 횟수에서 `FAILED`로 멈춘다.

- **중복**: fingerprint별 Advisory Lock과 OPEN 장애 Unique Index로 1건만 유지한다. Issue와 댓글에는
  숨은 표식을 넣고, 재시도할 때 먼저 찾아 응답 유실로 인한 중복 생성을 막는다.
- **재발**: 복구 후 30분 안에 다시 발생하면 같은 장애와 Issue를 이어 쓴다.
- **AI**: Tool을 주지 않고 구조화된 글만 받는다. 허용한 지표, health, 경고 로그의 시각·레벨·Logger·예외
  이름과 `com.waitflow` 호출 위치, 과거 장애, 원인 후보 PR만 보내며 로그 메시지 본문은 보내지 않는다. 24시간 호출 수를 제한한다.

### 예외 즉시 감지

- **등록**: 처리되지 않은 예외를 원인 예외 클래스와 첫 `com.waitflow` Stack frame으로 묶어 경보를 기다리지
  않고 장애로 등록한다. `BusinessException`, 4xx, 클라이언트 연결 끊김은 제외한다. 같은 예외가 10분 동안
  없으면 복구로 본다.
- **Database 우회**: 3초 안에 장애를 기록하지 못하면 알림 채널로 직접 보낸다. 기록에 성공한 뒤에는 같은
  최초 알림을 다시 보내지 않고 Issue와 분석만 이어서 만든다. 연결 실패는 발생 위치와 관계없이 하나로 묶는다.
- **전용 연결**: 장애 기록과 작업은 예약 요청과 다른 Connection Pool(최대 3개, 대기 5초)을 쓴다. 기본 Pool이
  고갈돼도 기록, Issue, 원인 후보 수집이 이어진다. 기능이 꺼져 있으면 이 Pool은 만들지 않는다.
- **Sentry**: DSN이 있을 때만 예외 클래스, Stack, release를 보낸다. 예외 메시지, 요청, 사용자 정보는
  보내지 않는다. 알림과 Issue는 Sentry에 의존하지 않는다.

### 원인 PR 찾기

- **버전**: Backend가 요청을 받을 준비가 되면 `WAITFLOW_GIT_SHA`를 배포 기록에 남긴다. 직전과 같으면 재시작으로
  보고 남기지 않는다. 장애에는 기록한 시점의 버전과 시작 시각에 실행 중이던 배포를 저장한다.
- **후보**: 이전 배포와 현재 배포 사이에 병합 commit이 있는 PR만 고른다. 최대 20개다. 되돌린 배포라면 빠진
  PR을 따로 적는다. 장애 도중 배포했다면 확신을 한 단계 낮춘다.
- **보내는 자료**: PR 제목, 변경 파일, 줄 번호를 붙인 diff만 보낸다. PR 본문, 댓글, 작성자는 보내지 않는다.
  파일당 8KB, 전체 100KB이며 예외가 지나간 파일부터 채운다.
- **비밀값**: 비밀값을 담는 경로와 알려진 토큰 형식이 있는 파일은 diff를 통째로 뺀다. 이름으로 짐작되는 값은
  `***`로 가린다. diff는 Database와 로그에 남기지 않고 SHA-256만 저장한다.
- **답 검사**: 후보에 없는 PR, 변경하지 않은 파일, 보내지 않은 줄 번호는 버린다. 남은 근거가 없으면
  `원인 불명`으로 적는다. 제목과 링크는 AI의 답이 아니라 GitHub에서 받은 값을 쓴다.
- **실패**: GitHub 조회가 세 번 실패하면 후보 없이 분석한다. 알림과 Issue는 이 작업을 기다리지 않는다.
- **권한**: 조회는 설정한 저장소 한 곳에서 읽기 전용 토큰으로만 한다. 토큰이 없으면 이 기능만 꺼진다.

### 검토한 대안

| 대안 | 선택하지 않은 이유 |
| --- | --- |
| 경보 수신 중 외부 API를 바로 호출 | 외부 장애가 경보 유실이나 중복 처리로 이어짐 |
| 기존 Outbox와 RabbitMQ 재사용 | RabbitMQ 장애를 RabbitMQ로 처리하게 됨 |
| 별도 서비스로 분리 | Backend 중단에도 대응할 수 있지만 배포 대상과 Database가 늘어남 |

### 한계

- Backend나 PostgreSQL이 멈추면 Issue 생성과 AI 분석도 멈춘다. Backend 중단은 Alertmanager가 Slack으로
  직접 알린다.
- 알림은 최소 한 번 전달이다. 응답을 잃으면 같은 알림이 다시 갈 수 있다.
- 원인 하나가 예외, 5xx 비율, p95, 연결 대기 경보를 각각 울리면 장애도 여러 건이 된다.
- 직접 알림을 보낸 뒤 장애를 기록하기 전에 Backend가 재시작하면 최초 알림이 한 번 더 갈 수 있다.
- DLQ 자동 재처리가 등록하는 장애에는 Database 우회 알림이 없다. 재처리 상태와 장애 기록은 서로 다른
  Transaction이라, 장애를 기록한 직후 재처리 상태 저장이 실패하면 둘이 잠시 어긋날 수 있다.
- 요청 Thread가 모두 막히면 Alertmanager 경보를 받는 것도 늦어진다. 예외로 등록한 장애는 영향을 받지 않는다.
- Backend 중단은 Alertmanager의 직접 알림과 재시작 뒤 장애 알림으로 Slack에 모두 2건이 간다.
- 지표는 분석 시점의 값이다. 최근 로그는 메모리에만 있어 재시작하면 사라진다.
- 비밀값 검사는 알려진 형식과 이름에 의존한다. 형식이 없는 값이 평범한 이름으로 들어 있으면 찾지 못한다.
- 배포 기록은 Backend 한 대를 전제로 한다. 여러 버전을 함께 띄우면 배포가 번갈아 기록된다.
- 설정 변경, 데이터 증가, 외부 서비스 장애처럼 PR이 아닌 원인은 후보에 나타나지 않는다.
- `COLLECT_CHANGES` 작업이 남은 채 V18 이전 버전으로 되돌리면 그 버전은 이 작업을 처리하지 못한다.
- 후보 수와 자료 크기 상한은 측정하지 않고 정한 값이다.
- 원인 후보 수집은 일반 merge commit으로만 실제 확인했다. squash와 rebase 병합은 문서로만 확인했다.

## 구현 단계

- [x] V14 Migration, 경보 수신, 작업 처리
- [x] 알림, GitHub Issue, AI 분석 연동
- [x] 경보 규칙, Alertmanager 설정, 문서
- [x] 자동 테스트 작성
- [x] 빌드와 전체 회귀 테스트
- [x] 경보 규칙과 Alertmanager 설정 검사
- [x] 예외 즉시 등록, Database 우회 알림, Sentry 전송
- [x] 5xx, p95, 연결 대기 경보와 최소 요청 수 조건
- [x] V18 Migration, 배포 기록, 원인 후보 PR 수집과 AI 답 검사
- [x] 실제 Alertmanager, Backend, Slack 연결과 장애 상황별 알림 확인
- [x] 장애 처리 전용 Connection Pool
- [x] 정상 부하 5회와 장애 버전 예행
- [x] 장애 버전 부하 5회와 되돌린 뒤 회복
- [ ] AI를 켠 장애 부하와 원인 PR 정답 수
- [x] 실제 GitHub Issue 생성, 해결과 재발 댓글
- [ ] 실제 AI 댓글, Slack과 Sentry 화면 확인

## 완료 조건

- 같은 경보를 동시에 여러 번 받아도 장애와 Issue가 1건이다.
- 알림, GitHub, AI가 실패해도 나머지 작업이 진행된다.
- 기본 설정에서는 관련 Endpoint와 작업 Thread가 생기지 않는다.

## 검증 계획

```powershell
.\mvnw.cmd "-Dtest=IncidentResponseIntegrationTest,IncidentChangeIntegrationTest,Change*Test,NumberedDiffTest,ClaudeIncidentAnalyzerTest,FlywayMigrationIntegrationTest" test
.\mvnw.cmd test
```

자동 테스트는 로컬 대역 서버를 쓰며 실제 Slack, GitHub, Claude API를 호출하지 않는다.

## 실제 결과

2026-12-26 Windows 로컬에서 실행했다.

| 검증 | 결과 |
| --- | --- |
| `.\mvnw.cmd test` | 152개 통과, 실패 0 (장애 대응 테스트 14개 포함) |
| `promtool check rules` | 규칙 9개 통과 |
| `amtool check-config` | `alertmanager.yml`, `alertmanager-incident.yml` 통과 |

예외 즉시 감지와 Sentry를 더한 뒤 2026-12-27에 실행했다.

| 검증 | 결과 |
| --- | --- |
| 백엔드 전체 테스트(두 묶음 동시 실행) | 229개 중 227개 통과, 2개 시간 초과 |
| 시간 초과한 `NotificationOutboxLeaseIntegrationTest` 단독 실행 | 8개 통과, 실패 0 |
| `promtool test rules` | 장애 경보 시나리오 4개 통과 |

시간 초과한 두 테스트는 20초 안에 비동기 전달이 끝나기를 기다린다. 당시 다른 작업의 Maven 테스트도 함께
돌고 있었다. 부하 때문으로 보이지만 원인을 따로 측정하지는 않았다. 테스트 조건은 바꾸지 않았다.

장애 처리 전용 Connection Pool을 더한 뒤 2026-12-27에 `.\mvnw.cmd test`를 실행해 280개가 모두 통과했다.

### 실제 연결

2026-12-27 `b0d9d0a`를 `compose.isolated.yaml`로 띄우고 실제 Slack과 GitHub에 연결했다. AI는 껐다. 각 1회 실행이며
시각은 Database 기록이다. Slack은 웹훅이 요청을 받은 것까지 확인했고 채널 화면은 보지 못했다.

| 상황 | 결과 |
| --- | --- |
| DLQ에 메시지 1개 | 09:00:29 투입, 09:01:38 경보, 09:01:53.9 Slack 전송. 약 85초 |
| 같은 경보 웹훅 5회 재전송과 메시지 1개 추가 | 장애 1건, 작업 4개 그대로, 추가 알림 없음 |
| 메시지 제거 | 해결 알림 1건. 해결 처리까지 약 4분 |
| Backend 중지 | 84초 안에 Alertmanager가 Slack으로 직접 전송. 재시작 뒤 장애 1건 등록 |
| PostgreSQL 중지 뒤 요청 6개 | 모두 30초 뒤 500. 우회 경로로 최초 알림 1건, 복구 뒤 장애 1건 등록 |
| Slack 주소를 연결되지 않는 주소로 변경 | 2회 실패를 기록하고 주소를 되돌린 뒤 재발, 해결 알림을 각 1건 전송 |
| Sentry | 직접 보낸 시험 이벤트를 200으로 받음. Backend가 보낸 예외는 화면으로 확인하지 못함 |
| GitHub Issue | 생성 실패. 토큰에 저장소 접근 권한이 없어 404. 알림은 정상으로 나감. 권한을 고친 뒤 결과는 아래 표 |

경보는 조건이 1분 이어져야 울리고 Alertmanager가 10초를 더 묶는다. 해결 알림은 `group_interval` 5분 주기에
맞춰 나가므로 실제 회복보다 늦다.

같은 날 토큰 권한을 고치고 데모 저장소의 정상 버전 `0c65983`으로 Issue를 확인했다. 1회 실행이다.

| 상황 | 결과 |
| --- | --- |
| DLQ에 메시지 1개 | 16:17:21 투입, 16:18:49.2 Slack 전송, 16:18:49.9 Issue 생성. 약 89초 |
| 경보가 울리는 동안 메시지 1개 추가 | 장애와 Issue 1건 그대로 |
| 메시지 제거 | 16:20:45 제거, 16:23:49 해결 댓글과 해결 알림 각 1건 |
| 해결 뒤 다시 메시지 투입 | 새 Issue 없이 재발 댓글과 재발 알림 각 1건, 제거 뒤 해결 댓글과 알림 각 1건 |

Issue 목록에서 1건, 댓글 3개를 확인했고 Database의 작업은 모두 첫 시도에 끝났다. AI 분석은 아직 실제로
확인하지 않았다.

### 부하

정상 버전에 같은 부하를 5회 주었을 때 오탐은 0건이었다. 장애 버전 예행에서 Connection Pool을 나누기 전후를
비교했고, 나눈 뒤 5회 반복에서 첫 오류부터 Slack까지 중앙값 1.4초, Issue까지 2.0초였다. 조건과 한계는 [장애 자동 대응 부하 검증](../experiments/INCIDENT_LOAD.md)에 적었다.

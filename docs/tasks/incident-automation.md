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
  이름, 과거 장애만 보내며 로그 메시지 본문은 보내지 않는다. 24시간 호출 수를 제한한다.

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
- 지표는 분석 시점의 값이다. 최근 로그는 메모리에만 있어 재시작하면 사라진다.

## 구현 단계

- [x] V14 Migration, 경보 수신, 작업 처리
- [x] 알림, GitHub Issue, AI 분석 연동
- [x] 경보 규칙, Alertmanager 설정, 문서
- [x] 자동 테스트 작성
- [x] 빌드와 전체 회귀 테스트
- [x] 경보 규칙과 Alertmanager 설정 검사

## 완료 조건

- 같은 경보를 동시에 여러 번 받아도 장애와 Issue가 1건이다.
- 알림, GitHub, AI가 실패해도 나머지 작업이 진행된다.
- 기본 설정에서는 관련 Endpoint와 작업 Thread가 생기지 않는다.

## 검증 계획

```powershell
.\mvnw.cmd "-Dtest=IncidentResponseIntegrationTest,ClaudeIncidentAnalyzerTest,FlywayMigrationIntegrationTest" test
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

실제 Slack 전송, GitHub Issue 생성, Claude API 호출과 Alertmanager에서 Backend까지의 전체 연결은 아직
확인하지 않았다.

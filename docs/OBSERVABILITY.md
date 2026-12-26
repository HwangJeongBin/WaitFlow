# Prometheus / Grafana 관측성

## 목적

k6 Spike 실험 중 애플리케이션 처리량과 지연시간뿐 아니라 예약 결과, 알림 Delivery,
DB Connection, JVM 상태를 함께 관찰한다. Spring Boot Actuator와 Micrometer가
Prometheus 형식으로 지표를 노출하고, Docker Compose의 Prometheus가 5초마다 수집한다.

## 실행

먼저 WaitFlow 애플리케이션을 `localhost:8080`에서 실행한다. 이후 관측성 profile을
시작한다.

```powershell
docker compose --profile observability up -d prometheus alertmanager grafana
```

접속 주소:

- Actuator health: `http://localhost:8080/actuator/health`
- Prometheus scrape: `http://localhost:8080/actuator/prometheus`
- Prometheus UI: `http://localhost:9090`
- Alertmanager UI: `http://localhost:9093`
- Grafana: `http://localhost:3000` (`admin` / `admin`)

Grafana의 Prometheus Datasource와 `WaitFlow Overview` Dashboard는 시작 시 자동으로
Provisioning된다.

## HTTP 요청 추적

모든 HTTP 응답은 `X-Request-Id` Header를 포함한다. Client가 영숫자와 `._:-`만 포함한
1~64자 ID를 보내면 그대로 이어받고, Header가 없거나 형식이 잘못되면 서버가 UUID를
생성한다. Filter는 Spring Security보다 먼저 실행되므로 정상 응답뿐 아니라 `401`·`403`
응답도 같은 방식으로 추적할 수 있다.

요청 처리 중 서버 로그에는 `[requestId:{값}]`이 추가된다. 요청 완료나 예외 발생 후에는
MDC 값을 정리해 Thread Pool의 다음 요청으로 누출되지 않도록 한다. 요청 ID는 종류가 계속
증가하므로 Prometheus Metric Tag에는 넣지 않는다.

```powershell
curl.exe -i `
  -H "X-Request-Id: local-check-1" `
  http://localhost:8080/api/v1/slots
```

응답 Header의 `X-Request-Id`로 같은 ID가 포함된 애플리케이션 로그를 검색할 수 있다.
RabbitMQ Message와 Webhook Delivery는 각각 Event ID와 Delivery ID를 사용하며, 이번 HTTP
요청 ID를 비동기 경계 너머로 전파하지 않는다.

## 수집 지표

### 애플리케이션 기본 지표

- `http_server_requests_seconds_*`: URI/상태별 요청 수와 지연시간 Histogram
- `hikaricp_connections_active`: 사용 중인 DB Connection
- `hikaricp_connections_max`: Connection Pool 최대 크기
- `jvm_memory_used_bytes`: JVM 메모리 사용량
- `jvm_memory_max_bytes`: JVM 최대 메모리

모든 지표에는 `application=waitflow` 공통 Tag가 붙는다.

### WaitFlow 업무 지표

`waitflow_reservation_creation_total`은 예약 생성 결과를 기록한다.

- `outcome=created`: 신규 예약 생성
- `outcome=replayed`: Idempotency-Key 재요청 응답 재생
- `outcome=rejected`: Business rule에 의한 거절. `reason`에 ErrorCode가 기록된다.
- `outcome=failed`: 예상하지 못한 내부 실패

`waitflow_notification_users_total`은 빈자리 알림으로 `NOTIFIED` 상태가 된 누적 사용자
수를 기록한다.

`waitflow_slot_cache_operation_seconds`는 Slot Cache 동작 횟수와 지연시간을 기록한다.

- `operation=get`, `outcome=hit|miss|fallback`: 조회 결과
- `operation=put`, `outcome=success|error`: Cache 저장 결과
- `operation=evict`, `outcome=success|error`: Cache 무효화 결과

`fallback`은 Redis 조회 또는 역직렬화 실패로 PostgreSQL 조회를 계속한 경우다. Cache가
비활성화된 요청은 이 지표에 포함하지 않아 Cache OFF 성능 실험에 계측 오버헤드를
추가하지 않는다. 이 Timer는 Histogram을 활성화해 Prometheus에서 p95를 계산할 수 있다.

MQ 모드에서는 Outbox 적체 상태를 Gauge로 노출한다.

- `waitflow_notification_outbox_pending`: 아직 발행되지 않은 이벤트 수(`PENDING` + `PUBLISHING`)
- `waitflow_notification_outbox_publishing`: 작업자가 가져가 발행 중인 이벤트 수
- `waitflow_notification_outbox_oldest_age_seconds`: 발행되지 않은 이벤트 중 가장 오래된 것의 경과 시간
- `waitflow_notification_outbox_events_total{outcome}`: 처리 결과 누적 건수. `published`, `failed`,
  `released`(보내지 않고 반납), `stale`(임대를 잃어 버려진 결과), `recovered`(만료 임대 회수)

`recovered`가 늘면 작업자가 결과를 남기지 못하고 종료됐거나 발행 호출이 임대보다 오래
막힌 것이다. 회수된 작업은 바로 다시 처리되므로 별도 경보는 두지 않고, 처리가 계속
막히는 경우는 경과 시간 경보로 감지한다.

Gauge 조회 중 DB 장애가 발생하면 HTTP 요청 처리에는 영향을 주지 않고 해당 표본을
`NaN`으로 노출한다. MQ 모드가 비활성화된 경우에는 위 지표를 등록하지 않는다.

실제 Webhook Delivery가 활성화되면 다음 지표를 추가로 노출한다.

- `waitflow_notification_delivery_attempts_total{outcome,reason}`: Provider 호출 결과
- `waitflow_notification_delivery_duration_seconds_*{outcome}`: Provider 호출과 결과 반영 시간
- `waitflow_notification_delivery_pending`: 현재 `PENDING` 작업 수
- `waitflow_notification_delivery_processing`: 현재 `PROCESSING` 작업 수
- `waitflow_notification_delivery_expired`: lease가 만료된 `PROCESSING` 작업 수
- `waitflow_notification_delivery_oldest_pending_age_seconds`: 가장 오래된 적체 시간

`outcome`은 `sent`, `retry`, `failed`, `stale`로 제한한다. `reason`도 `none`,
`timeout`, `connection`, `http_4xx`, `http_5xx`, `http_other`, `internal`처럼 제한된
값만 사용한다. Delivery 기능이 비활성화되면 이 지표들은 등록하지 않는다.

- `waitflow_notification_dlq_messages`: 현재 DLQ 메시지 수. 조회에 실패하면 `NaN`
- `waitflow_incident_tasks_total{type,outcome}`: 장애 대응 작업 결과. 장애 대응을 켰을 때만 등록

Slot ID나 User ID처럼 값의 종류가 계속 증가하는 데이터는 Metric Tag에 넣지 않는다.
이는 Prometheus 시계열 Cardinality가 무제한으로 증가하는 것을 막기 위한 정책이다.

## Dashboard Panel

- HTTP request rate
- HTTP p95 latency
- 최근 5분 예약 결과
- 최근 5분 알림 사용자 수
- Slot Cache hit ratio
- Slot Cache get p95 latency (`hit`, `miss`, `fallback` 구분)
- 발행되지 않은 Outbox 이벤트 수, 발행 중인 수, 최근 5분간 회수된 만료 임대 수
- 발행되지 않은 Outbox 이벤트 중 가장 오래된 것의 경과 시간
- Delivery `PENDING`·`PROCESSING`·만료 Lease 수
- 가장 오래된 Delivery `PENDING` 작업의 경과 시간
- 최근 5분 Delivery 결과와 실패 원인
- Delivery Provider 호출 p95 지연시간
- 활성/최대 DB Connection
- JVM Heap 사용량

대시보드 JSON은 `infra/grafana/dashboards/waitflow-overview.json`, Prometheus scrape
설정은 `infra/prometheus/prometheus.yml`에서 관리한다.

## Alert rule

Prometheus는 `infra/prometheus/rules/waitflow-alerts.yml`을 자동으로 읽는다.

| 경보 | 조건 | 지속 시간 | 의미 |
| --- | --- | --- | --- |
| `WaitflowOutboxPendingBacklog` | `PENDING + PUBLISHING > 100` | 10분 | 발행 처리량보다 유입량이 계속 많음 |
| `WaitflowOutboxOldestPendingTooOld` | 가장 오래된 이벤트가 5분 초과 | 5분 | Broker 또는 Poller가 장시간 정체됨 |
| `WaitflowNotificationDeliveryBacklog` | Delivery `PENDING > 100` | 10분 | Worker 처리량보다 유입량이 많음 |
| `WaitflowNotificationDeliveryOldestPendingTooOld` | 가장 오래된 Delivery가 5분 초과 | 5분 | Worker 또는 Provider가 장시간 정체됨 |
| `WaitflowNotificationDeliveryLeaseExpired` | 만료 Lease가 1개 이상 | 1분 | Worker 중단 또는 비정상 지연 발생 |
| `WaitflowNotificationDeliveryFailed` | 최근 5분 `FAILED` 증가 | 5분 | 영구 실패 또는 최대 재시도 도달 |
| `WaitflowBackendDown` | scrape 실패 | 1분 | Backend 중단 또는 응답 불가 |
| `WaitflowHttpServerErrorRateHigh` | 최근 5분 5xx 비율 5% 초과, 요청 20건 이상 | 1분 | 요청 처리 실패 증가 |
| `WaitflowHttpLatencyHigh` | 최근 5분 p95 1초 초과, 요청 20건 이상 | 2분 | 응답 지연 |
| `WaitflowDatabaseConnectionsPending` | 연결을 기다리는 Thread 1개 이상, 최근 5분 요청 20건 이상 | 1분 | DB Connection 부족 |
| `WaitflowDeadLetterQueueNotEmpty` | DLQ 메시지 1건 이상 | 1분 | Consumer가 끝내 처리하지 못한 메시지 존재 |

HTTP 경보는 `/actuator` 요청을 세지 않는다. 요청 20건, 5%, p95 1초는 부하로 측정해 정한 값이 아니라
시작값이다. 5xx 경보의 지속 시간은 처음 5분이었고 감지를 앞당기려고 1분으로 줄였다. 규칙은
`infra/prometheus/tests/waitflow-incident-test.yml`로 검사하며 CI에서도 실행한다.

Prometheus는 경보를 `alertmanager:9093`으로 전달한다. Alertmanager는 같은
`application`, `component`의 Critical 경보가 활성화되면 Warning 경보를 억제하고,
동일한 `alertname`, `severity`를 하나의 Notification Group으로 묶는다. 기본
`alertmanager.yml`은 외부 전송 없이 Alertmanager UI에서 Grouping, Inhibition,
Silence를 검증하는 안전한 로컬 구성이다.

## 외부 Webhook 활성화

Webhook URL은 Git에 커밋하지 않고 Alertmanager의 `url_file`로 읽는다. 다음 파일에
HTTPS Webhook URL 한 줄만 저장한다.

```text
infra/alertmanager/secrets/webhook-url
```

`.env`에서 외부 Webhook 구성을 선택하고 관측성 Stack을 다시 생성한다.

```text
WAITFLOW_ALERTMANAGER_CONFIG=alertmanager-webhook.yml
```

```powershell
docker compose --profile observability up -d --force-recreate alertmanager prometheus
```

`webhook-url` 파일은 `.gitignore` 대상이다. `alertmanager-webhook.yml`은 해결 알림도
전송하고 한 Notification의 최대 Alert 수를 20개, 요청 Timeout을 10초로 제한한다.
Receiver는 네트워크 실패나 모호한 응답 뒤 같은 Notification을 다시 받을 수 있으므로
중복 요청을 허용해야 한다.

연결을 확인할 때는 Alertmanager API에 테스트 경보를 직접 등록할 수 있다.

```powershell
$body = @(@{
  labels = @{
    alertname = 'WaitflowManualTest'
    severity = 'warning'
    application = 'waitflow'
    component = 'notification-outbox'
  }
  annotations = @{ summary = 'WaitFlow manual notification test' }
  startsAt = (Get-Date).ToUniversalTime().ToString('o')
}) | ConvertTo-Json -Depth 5

Invoke-RestMethod `
  -Method Post `
  -Uri 'http://localhost:9093/api/v2/alerts' `
  -ContentType 'application/json' `
  -Body $body
```

테스트 후 Alertmanager UI에서 해당 경보를 Silence하거나 API에서 종료 시각을 포함한
동일 경보를 다시 전송한다.

## 장애 자동 대응

경보를 장애로 기록하고 알림, GitHub Issue, AI 원인 분석까지 이어 간다. 기본값은 꺼짐이며
롤백, 차단, 재시작은 실행하지 않고 Issue에 권고로만 적는다. 설계와 한계는
[장애 자동 대응 작업 문서](tasks/incident-automation.md)를 따른다.

1. `infra/alertmanager/secrets/incident-webhook-token`에 16자 이상의 임의 값을 저장한다.
2. `infra/alertmanager/secrets/slack-webhook-url`에 Slack Incoming Webhook URL을 저장한다.
   Backend가 죽었을 때 Alertmanager가 직접 알리는 경로다.
3. `.env`에 `WAITFLOW_ALERTMANAGER_CONFIG=alertmanager-incident.yml`,
   `WAITFLOW_INCIDENT_ENABLED=true`, 1번과 같은 `WAITFLOW_INCIDENT_WEBHOOK_TOKEN`을 둔다.
4. 필요한 기능만 켠다. 알림은 `WAITFLOW_INCIDENT_NOTIFY_WEBHOOK_URL`, Issue는
   `WAITFLOW_INCIDENT_GITHUB_*`, AI 분석은 `WAITFLOW_INCIDENT_AI_ENABLED`다.
   GitHub Token은 대상 저장소 하나의 Issues 쓰기 권한만 준다.
5. AI는 `WAITFLOW_INCIDENT_AI_PROVIDER`로 하나만 고른다. 고르지 않은 쪽의 키는 없어도 된다.

| 값 | 기본 모델 | 인증 | 실제 호출 확인 |
|---|---|---|---|
| `claude`(기본값) | `claude-opus-5-6` | `ANTHROPIC_API_KEY` | 미확인 |
| `gemini` | `gemini-3.8-flash` | `GEMINI_API_KEY` | 미확인 |

`WAITFLOW_INCIDENT_AI_MODEL`을 비우면 기본 모델을 쓴다. 호출은 최근 24시간에 5번까지이며 재시도도 센다.
Gemini 무료 등급으로 보낸 자료는 [Google 제품 개선에 쓰일 수 있다](https://aistudio.google.com/docs/pricing).

6. 원인 PR 후보를 분석에 넣으려면 `WAITFLOW_INCIDENT_GITHUB_READ_TOKEN`에 같은 저장소의 Contents와
   Pull requests 읽기 권한만 있는 별도 Token을 둔다. 비어 있으면 PR 없이 분석한다. 이미지를 만들 때
   `WAITFLOW_GIT_SHA`에 commit SHA 40자를 넘겨야 이전 배포와 비교할 수 있다. 커밋하지 않은 변경이
   있으면 넘기지 않는다.

다른 프로젝트가 5432, 6379, 8080 같은 포트를 쓰고 있으면 `compose.isolated.yaml`을 함께 지정한다.
컨테이너 이름과 볼륨이 기본 실행과 겹치지 않고, 포트는 이 PC에서만 열린다.

```powershell
docker compose -f compose.yaml -f compose.isolated.yaml --profile app --profile observability up -d --build --wait backend prometheus alertmanager
```

Backend는 `http://127.0.0.1:18080`, Prometheus는 `http://127.0.0.1:19090`, Alertmanager는
`http://127.0.0.1:19093`이다.

처리되지 않은 예외는 경보를 기다리지 않고 바로 장애로 등록한다. 같은 예외는 장애 1건으로 묶고, 기본 10분
동안 다시 나지 않으면 복구로 본다(`WAITFLOW_INCIDENT_EXCEPTION_QUIET_PERIOD`). 3초 안에 Database에
기록하지 못하면 최초 알림만 먼저 직접 보낸다(`WAITFLOW_INCIDENT_NOTIFY_DIRECT_AFTER`).

`SENTRY_DSN`을 넣으면 예외 종류, stack, release를 Sentry에도 보낸다. 예외 메시지와 요청 내용은 보내지
않는다. 비워 두면 꺼지고, 알림은 Sentry에 의존하지 않는다. release는 이미지를 만들 때 넘긴 commit이다.
커밋하지 않은 변경이 있으면 넘기지 않는다.

```powershell
$env:WAITFLOW_GIT_SHA = if (git status --porcelain) { '' } else { git rev-parse HEAD }
```

자동으로 실행하는 조치는 별도로 켜는 [DLQ 자동 재처리](DLQ_OPERATIONS.md#자동-재처리)뿐이다.

## 로컬 실행 검증 결과

2026-10-26 Docker Desktop 환경에서 애플리케이션과 관측성 Stack을 함께 실행해 다음을
확인했다.

- 전체 Maven 회귀 테스트 97개 통과, 실패·오류·건너뜀 0개
- Prometheus의 `waitflow` scrape target `UP`
- Prometheus rule group 2개와 alert rule 6개 로딩, 모든 rule health `ok`
- Prometheus에서 Alertmanager 1개를 active 상태로 인식
- Grafana Prometheus datasource와 `WaitFlow Overview` Dashboard provisioning
- Delivery `PENDING`, `PROCESSING`, 만료 Lease, 가장 오래된 `PENDING` 경과 시간 Gauge 노출
- 연결할 수 없는 로컬 Webhook 시나리오에서 재시도 4회와 최종 실패 1회 기록
- 같은 시나리오의 Provider 시도 Counter 합계 5와 호출 지연 Histogram 수집
- Database Delivery가 `attempts=5`, `FAILED`, `Webhook connection failed`로 종료

이 검증의 Webhook 실패는 재시도와 최대 시도 도달을 확인하기 위해 의도적으로 만든
로컬 장애다. 운영 Provider의 가용성이나 외부 전송 SLO를 의미하지 않는다.

## 운영 범위

MVP에서는 로컬 성능 실험과 Outbox·Webhook Delivery 장애 감지에 필요한
수집·시각화·경보 전달까지
제공한다. 외부 공개 환경에서는 Actuator 접근 제어, Grafana 기본 비밀번호 변경,
Webhook Secret 순환, Receiver 가용성 및 Metric 장기 보관을 별도로 설계해야 한다.

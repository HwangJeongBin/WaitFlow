# Prometheus / Grafana 관측성

## 목적

k6 Spike 실험 중 애플리케이션 처리량과 지연시간뿐 아니라 예약 결과, DB Connection,
JVM 상태를 함께 관찰한다. Spring Boot Actuator와 Micrometer가 Prometheus 형식으로
지표를 노출하고, Docker Compose의 Prometheus가 5초마다 수집한다.

## 실행

먼저 WaitFlow 애플리케이션을 `localhost:8080`에서 실행한다. 이후 관측성 profile을
시작한다.

```powershell
docker compose --profile observability up -d prometheus grafana
```

접속 주소:

- Actuator health: `http://localhost:8080/actuator/health`
- Prometheus scrape: `http://localhost:8080/actuator/prometheus`
- Prometheus UI: `http://localhost:9090`
- Grafana: `http://localhost:3000` (`admin` / `admin`)

Grafana의 Prometheus Datasource와 `WaitFlow Overview` Dashboard는 시작 시 자동으로
Provisioning된다.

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

- `waitflow_notification_outbox_pending`: 현재 `PENDING` 이벤트 수
- `waitflow_notification_outbox_oldest_age_seconds`: 가장 오래된 `PENDING` 이벤트의 경과 시간

Gauge 조회 중 DB 장애가 발생하면 HTTP 요청 처리에는 영향을 주지 않고 해당 표본을
`NaN`으로 노출한다. MQ 모드가 비활성화된 경우에는 두 지표를 등록하지 않는다.

Slot ID나 User ID처럼 값의 종류가 계속 증가하는 데이터는 Metric Tag에 넣지 않는다.
이는 Prometheus 시계열 Cardinality가 무제한으로 증가하는 것을 막기 위한 정책이다.

## Dashboard Panel

- HTTP request rate
- HTTP p95 latency
- 최근 5분 예약 결과
- 최근 5분 알림 사용자 수
- Slot Cache hit ratio
- Slot Cache get p95 latency (`hit`, `miss`, `fallback` 구분)
- Outbox `PENDING` 이벤트 수
- 가장 오래된 Outbox `PENDING` 이벤트의 경과 시간
- 활성/최대 DB Connection
- JVM Heap 사용량

대시보드 JSON은 `infra/grafana/dashboards/waitflow-overview.json`, Prometheus scrape
설정은 `infra/prometheus/prometheus.yml`에서 관리한다.

## Alert rule

Prometheus는 `infra/prometheus/rules/waitflow-alerts.yml`을 자동으로 읽는다.

| 경보 | 조건 | 지속 시간 | 의미 |
| --- | --- | --- | --- |
| `WaitflowOutboxPendingBacklog` | `PENDING > 100` | 10분 | 발행 처리량보다 유입량이 계속 많음 |
| `WaitflowOutboxOldestPendingTooOld` | 가장 오래된 이벤트가 5분 초과 | 5분 | Broker 또는 Poller가 장시간 정체됨 |

경보 상태는 Prometheus의 `/alerts` 화면에서 확인할 수 있다. 현재 Compose에는
Alertmanager가 없으므로 Slack, Email 같은 외부 알림 전송은 아직 하지 않는다.

## 운영 범위

MVP에서는 로컬 성능 실험과 Outbox 장애 감지에 필요한 수집·시각화·경보 규칙까지
제공한다. 외부 공개 환경에서는 Actuator 접근 제어, Grafana 기본 비밀번호 변경,
Metric 장기 보관 및 Alertmanager 알림 경로를 별도로 설계해야 한다.

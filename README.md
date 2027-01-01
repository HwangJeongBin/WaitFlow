# WaitFlow

[![CI](https://github.com/HwangJeongBin/WaitFlow/actions/workflows/ci.yml/badge.svg)](https://github.com/HwangJeongBin/WaitFlow/actions/workflows/ci.yml)

> 예약 취소로 생긴 한 자리를 여러 사용자가 동시에 노릴 때, PostgreSQL을 최종 권한으로
> 정합성을 지키고 Redis·RabbitMQ 장애에서도 예약 상태가 흔들리지 않는지 검증하는
> Spring Boot 포트폴리오 프로젝트다.

WaitFlow는 예약 플랫폼 전체가 아니라 **취소 슬롯 회수와 재예약 경쟁**에 집중한다.
사용자·운영자 웹은 이 문제를 실제 제품 흐름으로 체험하는 인터페이스이며, 프로젝트의
핵심은 동시성·Query·Cache·비동기 전달 문제를 재현하고 실행 결과로 설계 선택을 설명하는 데
있다.

## 프로젝트가 검증하는 문제

일반 실행은 PostgreSQL Atomic Conditional UPDATE를 기본 예약 전략으로 사용하며 다음
불변식을 지켜야 한다.

```text
0 <= Slot.reservedCount <= Slot.capacity
Slot.reservedCount = 해당 Slot의 활성 RESERVED Reservation 수
동일 User + Slot의 활성 Reservation은 최대 1개
예약 취소와 Slot count 감소는 하나의 Transaction
```

- **동시성**: 정원 1개에 100명이 몰려도 정확히 한 명만 예약할 수 있는가
- **정합성**: Slot count와 실제 활성 Reservation 수가 항상 일치하는가
- **장애 격리**: Redis와 RabbitMQ 중단이 PostgreSQL 예약 상태를 바꾸지 않는가
- **성능 판단**: Query와 Cache의 효과를 추측이 아닌 실행 계획과 반복 측정으로 설명할 수 있는가
- **제품 연결**: 검증한 정책이 사용자 예약과 운영자 관리 화면에서 같은 규칙으로 동작하는가

## 핵심 검증 결과

| 검증 항목 | 실제 결과 | 근거 |
| --- | --- | --- |
| 동시 예약 | 제어 없는 Baseline은 활성 예약 10건과 `reserved_count=1`로 정합성 위반 | [동시성 결과](docs/PERFORMANCE_RESULTS.md#1-동시-예약-정합성) |
| 기본 예약 전략 | Atomic UPDATE는 100명 중 1건 성공·99건 충돌, 5회 Spike에서도 동일 | [부하 결과](docs/PERFORMANCE_RESULTS.md#4-취소-슬롯-예약-spike) |
| Waitlist Query | 100만 행 `OR` Query 238.809ms → 분리 Index Query 0.329ms | [Query 결과](docs/PERFORMANCE_RESULTS.md#2-운영-waitlist-query) |
| Redis Cache | HTTP 처리량 개선 근거는 없지만 Slot Index Scan Median 4,003회 → 0회 | [Cache 결과](docs/PERFORMANCE_RESULTS.md#3-redis-slot-cache) |
| 장애 격리 | Redis 중단 시 DB fallback, RabbitMQ 중단 시 Outbox `PENDING` 보존 | [장애 결과](docs/PERFORMANCE_RESULTS.md#5-장애와-전달-보장) |
| 자동 검증 | 2026-12-27 `master` CI의 Backend 회귀 280개와 실제 Browser 예약·운영 여정 검증 | [자동 검증](docs/PERFORMANCE_RESULTS.md#6-자동-검증-범위) |

성능 수치는 로컬 단일 장비의 반복 측정 결과이며 운영 환경의 성능 보장이 아니다. Cache처럼
기대와 다른 결과도 그대로 기록하고, 확인된 효과만 설계 근거로 사용한다.

## 설계 원칙

```text
React Client / k6
        |
        v
Spring Boot Modular Monolith
        |
        +-- PostgreSQL : 예약·Slot·Waitlist·Outbox의 최종 권한
        +-- Redis      : 조회 Cache와 만료되는 예약 시도권
        +-- RabbitMQ   : 선택적 비동기 알림 전달
        +-- Prometheus : Metric 수집과 장애 관찰
```

- PostgreSQL 밖의 인프라는 예약 정합성을 결정하지 않는다.
- 함께 바뀌어야 하는 상태는 하나의 Database Transaction에서 커밋한다.
- Redis Cache는 fail-open, Redis Hold는 fail-closed로 서로 다른 장애 정책을 사용한다.
- RabbitMQ 전달은 at-least-once이며 Outbox와 Consumer 멱등성으로 유실·중복 효과를 막는다.
- 구조와 한계는 [아키텍처](docs/ARCHITECTURE.md), 수치와 원본 근거는
  [검증 및 성능 결과](docs/PERFORMANCE_RESULTS.md)에서 확인한다.

## 빠르게 실행

Docker Desktop을 켠 뒤 다음 한 명령으로 Frontend, Backend, PostgreSQL, Redis와
RabbitMQ를 시작한다.

```shell
docker compose --profile app up --build -d
```

Backend가 1대이던 이전 구성에서 올라온 경우 `--remove-orphans`를 붙여 옛 `waitflow-backend` 컨테이너를
정리한다. 데이터 볼륨은 그대로 남는다.

- 사용자 화면: `http://localhost:5173` (회원가입 후 바로 로그인, 데모 계정은
  [데모 계정 설정](docs/USER_LOGIN.md#데모-계정) 참고)
- API: `http://localhost:5173/api/v1/...` (Backend 2대는 포트를 열지 않고 nginx로만 받는다)
- 운영 화면: 사용자 화면의 `운영 관리`, `admin` / `waitflow-admin`

사용자 화면에서는 서비스·날짜·시간 선택, Hold, 예약·변경·취소와 빈자리 알림을 체험할 수
있다. 운영 화면에서는 일정 생성, 정원·상태 변경, 예약·대기 관리와 Analytics를 확인할 수
있다. Compose 데모는 시작 시 서울 시간 기준 향후 14일 일정을 멱등하게 보충한다.

## 기술 구성

- Java 21
- Spring Boot 3.5.16
- Spring Web / Spring Data JPA / Validation
- PostgreSQL 17
- Flyway Versioned Migration
- Redis 7
- RabbitMQ 4
- Prometheus / Alertmanager / Grafana
- React 19 / TypeScript / Vite
- JUnit 5 / Testcontainers
- Swagger UI

현재 구현된 API:

```http
GET /api/v1/auth/csrf
POST /api/v1/auth/signup
POST /api/v1/auth/login
POST /api/v1/auth/logout
GET /api/v1/slots
GET /api/v1/slots/{slotId}
POST /api/v1/slots/{slotId}/reservations
POST /api/v1/slots/{slotId}/holds
GET /api/v1/me/holds/active
POST /api/v1/holds/{holdId}/confirm
DELETE /api/v1/holds/{holdId}
DELETE /api/v1/reservations/{reservationId}
GET /api/v1/me/reservations
POST /api/v1/slots/{slotId}/waitlists
POST /api/v1/waitlists/conditions
DELETE /api/v1/waitlists/{waitlistId}
GET /api/v1/me/waitlists
GET /api/v1/user/session
GET /api/v1/admin/session
POST /api/v1/admin/slots
PATCH /api/v1/admin/slots/{slotId}/capacity
PATCH /api/v1/admin/slots/{slotId}/status
GET /api/v1/admin/reservations
DELETE /api/v1/admin/reservations/{reservationId}
GET /api/v1/admin/waitlists
DELETE /api/v1/admin/waitlists/{waitlistId}
GET /api/v1/admin/analytics
GET /api/v1/admin/audit-logs
```

일반 사용자는 회원가입한 아이디와 개별 비밀번호로 로그인하고, 이후 요청은 HttpOnly Session
Cookie로 인증한다. 예약·대기·Hold API는 요청에서 사용자 ID를 받지 않고 Session의 사용자만
사용한다. 변경 요청은 `XSRF-TOKEN` Cookie 값을 `X-XSRF-TOKEN` Header로 함께 보내야 한다.
운영자 `admin`은 별도 HTTP Basic으로 인증하며 두 인증 정보는 서로의 보호 API에서 쓸 수 없다.
동작과 한계는 [`docs/USER_LOGIN.md`](docs/USER_LOGIN.md)에 정리한다.

전체 구성요소의 책임, 데이터 권한, 실패 정책과 현재 한계는
[`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)에 정리한다. 성능 비교는 단일 최고값이
아니라 5회 반복 Median을 사용하는
[`실험 프로토콜`](docs/experiments/EXPERIMENT_PROTOCOL.md)을 이후 재측정 기준으로 삼는다.
모든 HTTP 응답은 `X-Request-Id`를 제공하며 같은 ID가 서버 MDC 로그에 기록되어 특정
성공·오류 요청을 로그와 연결할 수 있다.

## 현재 구현 상태

| 영역 | 상태 | 검증 근거 |
| --- | --- | --- |
| 핵심 예약·취소·대기 흐름 | 완료 | API Integration + 핵심 사용자 여정 E2E |
| 동시 예약 정합성 | 완료 | Baseline 재현 후 Atomic UPDATE를 안전한 기본값으로 채택 |
| Slot·조건 Waitlist 정책 | 완료 | `WAITING → NOTIFIED → RESERVED`와 패자 재대기 검증 |
| 운영 Waitlist Query | 완료 | 100만 행 Query Plan과 Index 재검증 |
| Redis Cache·예약 시도권 | 완료 | 무효화, fallback, TTL/확정 경쟁 검증 |
| 비동기 알림 신뢰성 | 완료 | RabbitMQ retry/DLQ + Transactional Outbox + 중복 멱등성 |
| 부하·장애·관측성 | 완료 | k6 반복 결과, 인프라 중단 테스트, Prometheus/Grafana |
| 사용자 예약 Frontend | 완료 | 단위 테스트와 Playwright Desktop·Mobile 실제 예약 여정 E2E 검증 |
| 운영자 일정·예약·대기·분석·감사 | 완료 | 변경 Transaction 감사 로그, API·단위 테스트와 Playwright 운영 E2E 검증 |
| 자동 CI | 완료 | Backend·Frontend 검증 후 Full-stack Container Smoke 수행 |
| 컨테이너 Full-stack 데모 | 완료 | App Profile 하나로 Frontend·Backend·필수 인프라 기동 |
| 공개 운영 배포 | 범위 밖 | 외부 IdP, Secret 순환, 장기 Metric 보관 정책 필요 |

핵심 Before/After 수치와 장애 검증 결과는
[`검증 및 성능 결과`](docs/PERFORMANCE_RESULTS.md)에 통합해 기록한다. 현재 단계는
포트폴리오 MVP와 설계 검증이 완료된 상태이며, 남은 항목은 제품 기능보다 배포 대상에
맞춘 운영 고도화다.

Push와 Pull Request에서는 [GitHub Actions CI](.github/workflows/ci.yml)가 Backend와
Frontend를 독립적으로 검증한다. Backend Job은 Testcontainers를 포함한 Maven 전체
검증을, Frontend Job은 Lockfile 기반 설치 후 테스트와 Production build를 수행한다.
두 Job이 통과하면 Container Smoke Job이 Full-stack을 실제 기동해 Healthcheck, 사용자 API와
Basic 인증 운영 API의 Nginx Proxy 경로를 검증한다. 이어서 Desktop Chromium에서 서비스·시간
선택, Hold 확인, 예약 확정과 내 예약 표시를 검증하고, Pixel 5·360px Viewport에서 고객·운영
화면의 수평 Overflow와 핵심 터치 영역까지 확인한다.

예약 생성은 선택적인 `Idempotency-Key` 헤더를 지원한다. 같은 키와 같은 요청의
재전송은 최초 생성된 예약 응답을 반환하며, 다른 요청에 같은 키를 재사용하면
`409 Conflict`로 거부한다. 동시 요청 직렬화와 Transaction Rollback 동작은
[`docs/IDEMPOTENCY.md`](docs/IDEMPOTENCY.md)에 기록한다.

빈자리 알림을 받은 사용자는 예약 요청에 선택적인 `waitlistId`를 전달할 수 있다.
사용자와 매칭 Slot이 일치하는 `NOTIFIED` 대기만 사용할 수 있으며 예약 성공과 같은
Transaction에서 `RESERVED`로 전환된다. Slot이 다시 가득 차면 같은 빈자리를 알림받은
다른 사용자는 다음 취소 기회를 받을 수 있도록 `WAITING`으로 복귀한다.

예약 확정 전에 짧은 예약 시도권이 필요한 경우 Redis TTL 기반 Hold API를 사용할 수
있다. Redis는 사용자당 하나의 활성 Hold와 Slot별 Hold 수, 만료를 관리하고, 확정 시 PostgreSQL의 원자적
조건부 UPDATE가 capacity를 다시 검증한다. API와 정합성 경계는
[`docs/RESERVATION_HOLD.md`](docs/RESERVATION_HOLD.md)에 기록한다.

특정 Slot을 아직 정하지 않은 사용자는 서비스명과 희망 시간 범위로 조건 대기를
등록할 수 있다. 범위 안의 예약이 취소되면 해당 조건 대기도 함께 알림 처리되며,
실제로 매칭된 Slot ID를 기록한다. API와 매칭 규칙은
[`docs/CONDITIONAL_WAITLIST.md`](docs/CONDITIONAL_WAITLIST.md)에 기록한다.

일반 실행에서는 PostgreSQL 원자적 조건부 UPDATE를 기본 예약 전략으로 사용한다.
`reserved_count < capacity` 조건을 만족한 요청만 예약을 생성하므로 리뷰어가 별도
옵션 없이 실행해도 초과 예약을 허용하지 않는다. 동시성 제어가 없는 Baseline과
비관적·낙관적 락 구현은 비교 실험이 각 설정을 명시적으로 선택할 때만 사용한다.
선택 근거는 [`docs/decisions/001-default-reservation-concurrency-strategy.md`](docs/decisions/001-default-reservation-concurrency-strategy.md)에 기록한다.

예약 취소가 커밋되면 해당 슬롯의 `WAITING` 대기자를 조회해 로그로 빈자리 알림을
시뮬레이션하고 상태를 `NOTIFIED`로 변경한다. 기본값은 기존 동기 실행이며,
`WAITFLOW_NOTIFICATION_MQ_ENABLED=true`로 설정하면 Transactional Outbox를 거쳐
RabbitMQ로 발행·소비한다. Broker 장애 시 이벤트를 `PENDING`으로 보존하고 재시도하며,
소비 실패는 3회 재시도한 뒤 DLQ로 이동한다. 발행 완료 이벤트는 기본 7일 보존 후
제한된 배치로 정리한다. 상세 구조와 전달 보장 경계는
[`docs/ASYNC_NOTIFICATION.md`](docs/ASYNC_NOTIFICATION.md)에 기록한다.

`WAITFLOW_NOTIFICATION_DELIVERY_ENABLED=true`를 추가하면 알림 대상으로 선정된
Waitlist의 `NOTIFIED` 전이와 수신자별 `PENDING` Delivery 작업을 같은 PostgreSQL
Transaction에 저장한다. Lease Worker가 DB Transaction 밖에서 Webhook을 호출하고,
2xx는 `SENT`, 일시 오류는 지수 Backoff 재시도, 영구 오류나 최대 시도 도달은 `FAILED`로
기록한다. 기본값은 `false`다.

알림 대상 조회는 Slot 지정 대기와 조건 대기를 각각 최대 100건 조회한 뒤 생성 순서로
병합해 가장 오래된 100건만 처리한다. 기존 `OR` 운영 Query는 100만 행에서 Seq Scan과
Sort로 238.809ms가 걸렸지만, 분리 후 두 Index Scan의 합계는 0.329ms였다. 실제 Query와
실행 계획 비교는
[`docs/experiments/OPERATIONAL_WAITLIST_QUERY.md`](docs/experiments/OPERATIONAL_WAITLIST_QUERY.md)에
기록한다.

## 개발 실행과 상세 체험

컨테이너를 중지할 때는 데이터 Volume을 보존하는 다음 명령을 사용한다.

```shell
docker compose --profile app down
```

소스 코드를 직접 실행하며 개발하려면 아래 절차를 사용한다.

```shell
docker compose up -d postgres redis
./mvnw spring-boot:run
```

RabbitMQ 비동기 알림까지 활성화하려면 다음과 같이 실행한다.

```shell
docker compose up -d postgres redis rabbitmq
WAITFLOW_NOTIFICATION_MQ_ENABLED=true ./mvnw spring-boot:run
```

실제 Webhook 전달까지 활성화하려면 수신 URL을 함께 설정한다.

```shell
WAITFLOW_NOTIFICATION_DELIVERY_ENABLED=true \
WAITFLOW_NOTIFICATION_WEBHOOK_URL=https://receiver.example/waitflow \
./mvnw spring-boot:run
```

Windows PowerShell에서는 `./mvnw.cmd spring-boot:run`을 사용한다.
최초 실행 시 Flyway가 Database Migration을 적용한다. 기존 `schema.sql` 기반 Database의
전환 규칙과 새 Migration 작성 방법은
[`docs/DATABASE_MIGRATIONS.md`](docs/DATABASE_MIGRATIONS.md)에 기록한다.

운영 화면의 로컬 데모 기본 계정은 `admin` / `waitflow-admin`이다. 관리 API는
Spring Security HTTP Basic과 `ADMIN` 권한으로 보호되며, 실제 환경에서는 반드시
`WAITFLOW_ADMIN_USERNAME`, `WAITFLOW_ADMIN_PASSWORD` 환경변수로 값을 교체한다.
프런트엔드는 운영자 자격을 현재 브라우저 탭의 `sessionStorage`에만 보관하고 로그아웃 시
즉시 삭제한다. 고객 비밀번호는 브라우저에 저장하지 않으며, 새로고침할 때 서버의
`/api/v1/user/session`에서 로그인 상태를 다시 확인한다.

Frontend는 별도 터미널에서 실행한다. Vite 개발 서버가 `/api` 요청을 Spring Boot로
전달하므로 로컬 CORS 설정은 필요하지 않다.

Frontend는 사용자가 서비스, 달력 날짜, 시간을 순서대로 선택하는 예약 흐름을 제공한다.
예약을 시작하면 Redis Hold로 선택한 시간을 기본 30초 동안 임시 확보하고, 화면에 남은 시간을
표시한 뒤 확정한다. 확인창을 닫으면 Hold를 즉시 해제하고 시간이 지나면 자동 만료된다. 브라우저
저장값이 없어도 Redis의 사용자별 활성 Hold를 조회해 남은 예약 흐름을 복구한다. 열린 Hold 화면은
5초 간격과 화면 Focus 복귀 시 서버 상태를 확인해 다른 브라우저의 확정·취소 결과도 반영한다.
예약 가능한 시간은 Hold를 확정해 예약하고, 만석인 시간이나 아직 일정이 없는 날짜에는 빈자리
알림을 신청할 수 있다. `내 예약`에서는 예정 예약, 활성 빈자리 알림, 지난 예약과 취소
내역을 구분해 확인하고 각각의 활성 신청을 취소할 수 있다. 고객 화면은 15초 간격과 화면 Focus
복귀 시 대기 상태를 갱신해 자리가 열리면 `지금 예약 가능` 안내와 예약 버튼을 표시한다.
Flyway는 새 Database에 실행 시점 기준 7일 일정을 Seed하고, Compose 데모에서는 Backend가
시작 시점과 매일 00:05에 서울 시간 기준 향후 14일 일정을 중복 없이 보충한다. 고객 로그인은
브라우저 Cookie로 유지되므로 한 브라우저의 모든 탭이 같은 계정을 사용한다. 한 탭에서
로그아웃하거나 계정을 바꾸면 다른 탭도 따라간다.

상단의 `운영 관리`에서 운영자 로그인 화면으로 전환할 수 있다. 인증된 운영자는 새 Slot을 만들고,
현재 예약 인원보다 작지 않은 범위에서 정원을 변경하며, 일정을 삭제하지 않고
`OPEN/CLOSED` 상태로 마감하거나 다시 열 수 있다. 마감 상태는 직접 예약, Redis Hold,
대기 등록과 모든 예약 동시성 전략에서 동일하게 거부된다. 운영 화면은 최근 예약 100건을
고객명·서비스·상태와 함께 조회하며, 운영자가 예약을 취소해도 사용자 취소와 같은 Transaction에서
정원을 복구하고 대기자 알림을 처리한다. `/api/v1/admin/**`는 인증되지 않은
요청에 JSON `401 Unauthorized`를 반환한다. 현재 계정 저장소는 로컬 포트폴리오 데모를 위한
In-memory 방식이며, 공개 운영에서는 외부 IdP나 별도 관리자 계정 저장소로 교체해야 한다.

운영자는 최근 대기 신청 100건을 고객명·서비스·신청 유형·상태와 함께 조회할 수 있다.
일정 등록·정원·운영 상태 변경과 관리자 예약·대기 취소는 성공한 도메인 변경과 같은
PostgreSQL Transaction에서 감사 로그로 저장되며, 운영 화면은 최근 50건을 표시한다.
`WAITING`, `NOTIFIED` 신청은 운영 화면에서 취소할 수 있고, 이미 예약으로 전환된
`RESERVED` 신청과 취소 이력은 변경하지 않고 보존한다.

프런트엔드 자동 테스트는 Hold 생성·확정·해제·만료, 중복 클릭 방지와 API 오류 안내를
사용자 화면 기준으로 검증한다.

```shell
cd frontend
npm test
```

```shell
cd frontend
npm install
npm run dev
```

- API: `http://localhost:8080` (Backend를 소스에서 직접 실행할 때)
- Frontend: `http://localhost:5173`
- Swagger UI: `http://localhost:8080/swagger-ui.html` (Backend를 소스에서 직접 실행할 때)
- PostgreSQL: `localhost:5432/waitflow`
- Redis: `localhost:6379`
- RabbitMQ: `localhost:5672`
- RabbitMQ Management UI: `http://localhost:15672` (`waitflow` / `waitflow`)

## Observability

Actuator가 `/actuator/health`, `/actuator/info`, `/actuator/prometheus`를 제공한다.
Prometheus/Grafana는 선택적인 Compose profile로 실행한다.

```shell
docker compose --profile app --profile observability up --build -d
```

- Prometheus: `http://localhost:9090`
- Alertmanager: `http://localhost:9093`
- Grafana: `http://localhost:3000` (`admin` / `admin`)
- 기본 Dashboard: `WaitFlow / WaitFlow Overview`

Dashboard는 HTTP 처리량·p95 지연시간, 예약 생성 결과, 알림 사용자 수, Slot Cache
hit ratio·조회 p95, Outbox 적체, Webhook Delivery 상태·결과·p95, DB Connection,
JVM Heap을 표시한다. Prometheus는 Outbox와 Delivery의 대량 적체, 장시간 정체,
만료 Lease와 최종 실패 경보를 Alertmanager로 전달한다. 기본 구성은 로컬
UI에서 경보를 확인하고, 선택적으로 파일 Secret 기반 외부 Webhook을 활성화할 수 있다.
구성과 Metric 정의는
[`docs/OBSERVABILITY.md`](docs/OBSERVABILITY.md)에 기록한다.

## Baseline Race Condition 실험

정원 1개인 동일 슬롯에 서로 다른 사용자 100명이 동시에 예약을 요청하는 수동 실험이다.
일반 회귀 테스트에서는 실행되지 않으며 다음 명령으로만 실행한다.

```shell
./mvnw.cmd -Dtest=ConcurrentReservationRaceConditionExperiment test
```

이 실험은 동시성 제어가 없는 Baseline에서 `Slot.reservedCount`와 활성 Reservation 수의
불일치를 실제로 재현하기 위한 것이다. 재현 결과는
[`docs/experiments/BASELINE_RACE_CONDITION.md`](docs/experiments/BASELINE_RACE_CONDITION.md)에 기록한다.

### Pessimistic Lock 비교 실험

Baseline과 같은 조건에서 Slot 조회에 `PESSIMISTIC_WRITE` 락을 적용하는 수동 실험이다.

```shell
./mvnw.cmd -Dtest=PessimisticLockReservationConcurrencyExperiment test
```

이 실험은 원자적 UPDATE를 끄고 비관적 락만 활성화한다. 실험 결과는
[`docs/experiments/PESSIMISTIC_LOCK.md`](docs/experiments/PESSIMISTIC_LOCK.md)에 기록한다.

### Optimistic Lock + Retry 비교 실험

Baseline과 같은 조건에서 실험 전용 `@Version` 매핑과 최대 3회의 시도를 적용한다.

```shell
./mvnw.cmd -Dtest=OptimisticLockReservationConcurrencyExperiment test
```

기본 Slot Entity에는 `@Version`을 붙이지 않으며, 이 실험은 원자적 UPDATE를 끄고
낙관적 락 전용 Entity와 재시도만 활성화한다. 결과는
[`docs/experiments/OPTIMISTIC_LOCK.md`](docs/experiments/OPTIMISTIC_LOCK.md)에 기록한다.

### Atomic Conditional UPDATE 비교 실험

PostgreSQL이 `reserved_count < capacity` 조건과 증가를 하나의 UPDATE로 처리한다.

```shell
./mvnw.cmd -Dtest=AtomicUpdateReservationConcurrencyExperiment test
```

영향받은 행이 1개인 요청만 예약을 생성하고, 0개인 요청은 `409 Conflict`로 종료한다.
결과는 [`docs/experiments/ATOMIC_UPDATE.md`](docs/experiments/ATOMIC_UPDATE.md)에 기록한다.

## Waitlist 조회 성능 실험

1천·10만·100만 행에서 복합 인덱스 적용 전후의 대기자 조회 Query Plan을 측정한다.

```shell
./mvnw.cmd -Dtest=WaitlistQueryPlanExperiment test
```

각 규모에서 한 번 워밍업한 뒤 `EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)` 결과를
수집한다. 적용 전 기준은
[`docs/experiments/WAITLIST_QUERY_BASELINE.md`](docs/experiments/WAITLIST_QUERY_BASELINE.md),
복합 인덱스 적용 결과는
[`docs/experiments/WAITLIST_QUERY_COMPOSITE_INDEX.md`](docs/experiments/WAITLIST_QUERY_COMPOSITE_INDEX.md)에 기록한다.
조건 기반 대기를 포함한 실제 운영 알림 Query의 재검증 결과는
[`docs/experiments/OPERATIONAL_WAITLIST_QUERY.md`](docs/experiments/OPERATIONAL_WAITLIST_QUERY.md)에 기록한다.

## Slot Redis Cache

`GET /api/v1/slots/{slotId}`는 `slot:{slotId}` 키를 사용하는 Cache Aside 방식으로
동작한다. Cache Miss 시 PostgreSQL에서 조회해 Redis에 저장하며 기본 TTL은 5분이다.

예약 성공 직후와 예약 취소 Transaction 커밋 이후에는 해당 Slot 캐시를 삭제한다.
Redis 장애가 발생하면 PostgreSQL 조회로 폴백하며, 예약 가능 여부와 최종 예약 성공은
항상 PostgreSQL이 결정한다.

```text
WAITFLOW_SLOT_CACHE_ENABLED=false
WAITFLOW_SLOT_CACHE_TTL=5m
```

기본값은 꺼짐이다. [혼합 부하 측정](docs/experiments/SLOT_CACHE_MIXED_LOAD.md)에서 효용이 없었다.
켜려면 `true`로 바꾼다.

테스트에서는 기존 Baseline 및 동시성 실험 조건을 보존하기 위해 캐시를 기본적으로
끄고, `SlotCacheIntegrationTest`에서 Redis Testcontainer로 캐시 적중과 무효화를
검증한다. 상세 설계와 검증 범위는
[`docs/experiments/SLOT_REDIS_CACHE.md`](docs/experiments/SLOT_REDIS_CACHE.md)에 기록한다.

## k6 부하 테스트

50 VU의 평상시 Slot 조회와 동일 Slot을 대상으로 한 100~500 VU 예약 Spike를
재현한다. Redis Cache 적용 전후 조회 성능과 예약 동시성 전략별 정합성을 같은
시나리오로 비교할 수 있다.

```shell
docker compose --profile load-test run --rm k6 run /scripts/slot-read.js
docker compose --profile load-test run --rm k6 run /scripts/spike-traffic.js
```

실행 준비, 환경변수, 사후 정합성 확인 방법은
[`docs/experiments/K6_SPIKE_TRAFFIC.md`](docs/experiments/K6_SPIKE_TRAFFIC.md)를 참고한다.

2026-10-15 로컬 5회 Median에서 Cache OFF/ON 조회 처리량은 각각 45.91/46.02 req/s,
p95는 215.79/246.52ms로 Cache의 처리량·tail latency 개선 근거는 확인되지 않았다.
think time을 제거한 포화 부하에서도 처리량은 271.25/271.64 req/s로 비슷했지만,
PostgreSQL Slot index scan Median은 4,003회에서 0회로 감소했다. 즉 현재 로컬 측정에서
Cache의 확인된 효과는 응답속도 향상보다 반복 DB 조회 제거다.
추가 진단에서는 Cache hit 수천 건 동안 PostgreSQL commit 증가가 측정 오버헤드 4건에
그쳐, read-only Service 경계가 hit마다 DB Connection을 획득하지 않는 것도 확인했다.
Atomic UPDATE 예약 Spike는 5회 모두 성공 1건과 409 응답 99건으로 정합성을 유지했고,
예약 지연 Median은 p50 104.67ms, p95 149.10ms, p99 161.29ms였다. 실행별 결과와
환경·이상치 처리 기준은
[`반복 측정 결과`](docs/experiments/K6_REPEATED_RESULTS_2026-10-15.md)에 기록한다.

환경변수는 [.env.example](.env.example)을 참고한다.

## 핵심 사용자 여정 E2E 테스트

기본 Atomic 예약 전략과 동기 알림 설정에서 예약, Slot/조건 대기 등록, 취소 알림,
동시 재예약, 패자 재대기, 다음 취소 후 복구 예약까지 하나의 HTTP 시나리오로 검증한다.

```shell
./mvnw.cmd -Dtest=CoreReservationJourneyE2ETest test
```

동시 요청 중 정확히 한 명만 성공하며 각 단계에서 `reservedCount`, 활성 Reservation 수,
Waitlist 상태 전이를 함께 확인한다. 시나리오와 테스트 경계는
[`docs/E2E_TEST.md`](docs/E2E_TEST.md)에 기록한다.

## 장애 및 경계 테스트

실행 중인 Redis와 RabbitMQ container를 의도적으로 중단해 기능별 실패 정책을 검증한다.
Redis 장애 시 Slot 조회와 예약·취소는 PostgreSQL로 계속 동작하지만 Hold 생성은
`503 HOLD_SERVICE_UNAVAILABLE`로 종료된다.

RabbitMQ 장애 시에도 예약 취소와 Slot 복구, Outbox `PENDING` row가 함께 커밋된다.
Broker 복구 뒤 Poller가 Publisher Confirm을 받을 때까지 재시도하며, 중복 전달은
멱등적인 Consumer가 흡수한다.

```shell
./mvnw.cmd -Dtest=RedisFailureIntegrationTest,RabbitMqFailureIntegrationTest test
```

중복 알림 처리와 Hold TTL/확정 경쟁을 포함한 결과는
[`docs/FAILURE_TESTS.md`](docs/FAILURE_TESTS.md)에 기록한다.

## 문서

전체 문서는 [문서 안내](docs/README.md)에서 주제와 읽기 순서별로 찾을 수 있다.

처음 확인할 문서:

1. [아키텍처와 현재 한계](docs/ARCHITECTURE.md)
2. [검증 및 성능 결과](docs/PERFORMANCE_RESULTS.md)
3. [핵심 예약 여정 E2E 테스트](docs/E2E_TEST.md)
4. [장애 및 경계 테스트](docs/FAILURE_TESTS.md)
5. [Architecture Decision Records](docs/README.md#architecture-decision-records)

새 작업의 계획과 결과를 남길 때는 [경량 작업 흐름](docs/WORKFLOW.md)을 사용한다. 작은
변경에는 별도 보고서를 만들지 않고, 중간 이상 규모 작업만 하나의 작업 문서에서 계획과
실제 결과를 함께 관리한다.

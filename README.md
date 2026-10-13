# WaitFlow

예약 취소로 생긴 슬롯을 대기 사용자에게 알리고, 동일 슬롯에 요청이 집중되는 상황의 데이터 정합성과 성능을 실험하는 Spring Boot 프로젝트다.

## Baseline 기술 구성

- Java 21
- Spring Boot 3.5.16
- Spring Web / Spring Data JPA / Validation
- PostgreSQL 17
- JUnit 5 / Testcontainers
- Swagger UI

현재 구현된 API:

```http
GET /api/v1/slots/{slotId}
POST /api/v1/slots/{slotId}/reservations
DELETE /api/v1/reservations/{reservationId}
POST /api/v1/slots/{slotId}/waitlists
DELETE /api/v1/waitlists/{waitlistId}
GET /api/v1/users/{userId}/waitlists
```

Baseline에는 Redis, Lock, 원자적 조건부 UPDATE, 메시지 큐를 적용하지 않는다.

## 로컬 실행 준비

```shell
docker compose up -d postgres
./mvnw spring-boot:run
```

Windows PowerShell에서는 `./mvnw.cmd spring-boot:run`을 사용한다.

- API: `http://localhost:8080`
- Swagger UI: `http://localhost:8080/swagger-ui.html`
- PostgreSQL: `localhost:5432/waitflow`

환경변수는 [.env.example](.env.example)을 참고한다.

## 문서

- [데이터 분석](docs/DATA_ANALYSIS.md)

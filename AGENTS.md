# WaitFlow 작업 지침

## 프로젝트

WaitFlow는 예약 취소 슬롯의 재사용 과정에서 발생하는 동시성, Query, Cache와 비동기
전달 문제를 재현하고 검증하는 Spring Boot 포트폴리오 프로젝트다. PostgreSQL이 최종
데이터 권한이며 Redis와 RabbitMQ 장애가 예약 정합성을 변경해서는 안 된다.

## 작업 원칙

- 사용자 요청 범위 안에서 구현하고 관계없는 변경은 보존한다.
- Entity를 API Response로 직접 반환하지 않는다.
- Controller는 HTTP 경계, Service는 정책과 Transaction, Repository는 데이터 접근을
  담당한다.
- 성능 수치와 장애 결과는 실제 실행으로 확인한 값만 기록한다.
- 기존 Migration은 수정하지 않고 새 Versioned Migration을 추가한다.
- 중간 이상 규모 작업은 [작업 흐름](docs/WORKFLOW.md)을 따른다.
- 구현이 완료되면 관련 테스트, 필요한 회귀 테스트, `git diff --check`를 수행한다.
- 사용자가 직접 커밋할 수 있도록 작업 단위가 완성될 때 커밋 메시지를 제안한다.
- 사용자가 명시적으로 요청하지 않으면 Git commit을 만들지 않는다.

## 주요 명령

```powershell
.\mvnw.cmd test

Set-Location frontend
npm test
npm run build
```

Docker 기반 통합 테스트는 Docker Desktop이 실행 중이어야 한다.

## 문서

- 전체 안내: [docs/README.md](docs/README.md)
- 아키텍처: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- 검증 결과: [docs/PERFORMANCE_RESULTS.md](docs/PERFORMANCE_RESULTS.md)
- 작업 흐름: [docs/WORKFLOW.md](docs/WORKFLOW.md)


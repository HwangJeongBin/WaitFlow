# Database Migration 운영 규칙

## 적용 방식

WaitFlow의 PostgreSQL Schema는 Flyway가 관리한다. 애플리케이션 시작 시 Hibernate의
`ddl-auto=validate`보다 먼저 `classpath:db/migration`의 Migration을 순서대로 적용하고,
Hibernate는 Entity Mapping과 실제 Schema가 일치하는지만 검증한다.

| Version | 변경 내용 |
| --- | --- |
| V1 | User, Slot, Reservation, Slot Waitlist와 핵심 Index |
| V2 | 조건 기반 Waitlist와 조회 Index |
| V3 | Redis Hold 연결값과 예약 Idempotency |
| V4 | Transactional Outbox와 발행 대상 Index |
| V5 | 발행 완료 Outbox 정리 Index |
| V6 | 포트폴리오 실행용 User·Slot Seed |
| V7 | Vacancy Event ID와 Consumer Inbox |
| V8 | Notification Delivery Ledger와 Claim/상태 Constraint |
| V9 | 실행 시점 기준 향후 7일 데모 Slot |
| V10 | 서비스별 추가 시간 선택지 |
| V11 | Slot 운영 상태와 서비스·시작 시간 중복 방지 Index |
| V12 | Slot 예약 수를 실제 활성 Reservation 수로 보정 |
| V13 | 관리자 변경 감사 로그와 최근 조회 Index |
| V14 | 장애 기록, 후속 작업, AI 분석 결과와 호출 기록 |
| V15 | DLQ 자동 재처리의 켜짐 상태, 실행 기록, 메시지별 시도 기록 |
| V16 | Outbox `PUBLISHING` 상태, `claim_token`·`lease_until`과 만료 임대 인덱스 |

V9·V10의 날짜 기반 Seed는 Migration이 최초 적용될 때만 실행된다. 장기간 유지한 Compose
Volume에서도 체험 일정이 만료되지 않도록, 데모 Backend는 시작 시점과 매일 00:05에 서울
시간 기준 향후 14일 일정을 보충한다. 이 작업은 `uq_slots_service_start_at` Index와
`ON CONFLICT DO NOTHING`을 사용하며 기존 Migration을 다시 실행하거나 수정하지 않는다.

신규 Database는 V1부터 전부 실행한다. 기존 `schema.sql`로 이미 현재 Schema가 구성된
Database는 다음과 같이 `baseline-on-migrate`를 한 번만 명시적으로 활성화한다. Flyway는
V1~V5를 다시 실행하지 않고 Baseline 이력을 만든 뒤 V6부터 실행한다.

```powershell
$env:WAITFLOW_FLYWAY_BASELINE_ON_MIGRATE='true'
.\mvnw.cmd spring-boot:run
Remove-Item Env:WAITFLOW_FLYWAY_BASELINE_ON_MIGRATE
```

기본값이 `false`인 이유는 부분 적용되거나 출처를 알 수 없는 Schema를 자동으로 Version
5라고 오인하지 않기 위해서다. 이 Baseline 절차는 WaitFlow의 기존 최종 `schema.sql`이
적용됐음을 확인한 Database에만 사용한다. 더 오래되거나 부분 적용된 Schema를 임의로
Version 5로 간주해서는 안 된다.

## 새 Migration 작성 규칙

1. 이미 배포되거나 커밋된 Migration은 수정하지 않는다.
2. 다음 번호의 `V{번호}__{설명}.sql` 파일을 추가한다.
3. DDL과 필요한 Data Backfill을 같은 배포 단위에서 완료한다.
4. 대량 Table 변경은 Lock 시간과 단계적 호환성을 별도로 검토한다.
5. Testcontainers PostgreSQL에서 빈 Schema와 기존 Schema Upgrade 경로를 검증한다.

Flyway는 적용된 파일의 Checksum을 `flyway_schema_history`에 기록한다. 과거 파일을
수정하면 시작 시 Validation이 실패하므로, 수정이 필요할 때는 새 Migration으로
보정한다.

## 실패와 Rollback

PostgreSQL DDL Migration은 가능한 한 Transaction 안에서 실행된다. Migration 실패 시
애플리케이션 시작도 실패해 불완전한 Schema로 Traffic을 받지 않는다. 운영 Rollback은
과거 SQL 파일을 되돌려 실행하는 방식이 아니라 다음 원칙을 사용한다.

- 호환 가능한 Forward Fix Migration을 우선한다.
- 파괴적 변경 전에는 Backup과 복구 절차를 준비한다.
- Column 삭제나 Rename은 구버전·신버전 애플리케이션이 공존할 수 있도록 단계적으로
  진행한다.

## 검증

빈 Schema 전체 적용과 Pre-Flyway Schema Baseline Upgrade는 다음 테스트가 검증한다.

```powershell
.\mvnw.cmd -Dtest=FlywayMigrationIntegrationTest test
```

일반 Integration Test도 매번 빈 PostgreSQL Testcontainer에 V1~V16을 적용한 뒤
`ddl-auto=validate`를 통과해야 시작된다.

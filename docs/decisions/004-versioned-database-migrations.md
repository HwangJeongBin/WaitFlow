# ADR 004: Flyway 기반 Versioned Database Migration

## 상태

채택

## 배경

기존에는 하나의 `schema.sql`이 `IF NOT EXISTS`, 조건부 `ALTER TABLE`, Data Backfill을
모두 담당했다. 빈 Database는 만들 수 있지만 어떤 변경이 어떤 순서로 적용됐는지와
운영 Database가 어느 버전인지 확인할 수 없고, 이미 적용된 SQL의 변경도 감지하지
못했다.

## 결정

- Schema 소유권을 Spring SQL Init에서 Flyway로 이전한다.
- 기존 기능 도입 순서에 맞춰 V1~V5 Schema Migration으로 분리한다.
- 포트폴리오 실행에 필요한 Seed는 V6으로 명시한다.
- 기존 최종 `schema.sql` Database는 명시적인 1회 설정으로 Version 5에 Baseline하고
  V6부터 적용한다. 자동 Baseline의 기본값은 비활성화한다.
- Hibernate는 `ddl-auto=validate`만 사용하며 Schema를 변경하지 않는다.
- 적용된 Migration은 수정하지 않고 후속 Version으로만 변경한다.

## 결과

신규 환경과 Upgrade 환경이 같은 Version 이력을 갖고, Checksum 불일치나 Migration
실패는 애플리케이션 시작 전에 드러난다. 대신 Schema 변경은 Append-only 규칙과
운영 Lock·Backfill 영향을 고려해야 한다. 현재 V6 Seed는 포트폴리오 단일 환경을 위한
선택이며 실제 회원 시스템을 연결할 때는 별도 Profile이나 외부 Provisioning으로
분리해야 한다.

## 검증

`FlywayMigrationIntegrationTest`가 다음 두 경로를 실제 PostgreSQL 17에서 검증한다.

1. 빈 Schema에 V1~V6 전체 적용
2. V5 상당의 Pre-Flyway Schema를 Baseline한 뒤 V6만 적용

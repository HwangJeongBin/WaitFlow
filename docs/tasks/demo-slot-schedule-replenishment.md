# Demo Slot Schedule Replenishment

> **상태**: 검증 완료  
> **관련 Issue**: 없음

## 문제

`V9`, `V10` Migration은 최초 실행일을 기준으로 7일치 데모 일정을 한 번만 생성한다.
PostgreSQL Volume을 유지한 채 시간이 지나면 모든 일정이 과거가 되어 사용자 화면에
`등록된 일정이 없어요`가 표시된다. 2026-11-07 확인 당시 66개 일정의 마지막 시작 시각은
2026-11-03 17:00(KST)였고 미래 일정은 0개였다.

## 목표

- Compose 데모 환경을 시작하면 서울 시간 기준 향후 14일 일정이 존재한다.
- 애플리케이션 재시작이나 일일 보충이 같은 일정을 중복 생성하지 않는다.
- 새 일정의 `reserved_count`는 실제 예약 데이터와 일치하도록 0으로 시작한다.

## 범위 밖

- 운영 환경의 관리자 일정 생성 정책
- 과거 데모 일정과 연관 데이터 자동 삭제
- 서비스 종류와 영업시간을 관리하는 별도 도메인 모델

## 기존 구현 근거

| 파일·구성요소 | 현재 역할 | 이번 작업과의 관계 |
| --- | --- | --- |
| `V9__seed_upcoming_demo_slots.sql` | 신규 DB에 7일치 기본 시간 생성 | 상대 날짜 데이터가 시간이 지나 만료됨 |
| `V10__add_demo_time_choices.sql` | 신규 DB에 추가 시간 생성 | 상대 날짜 데이터가 시간이 지나 만료됨 |
| `V11__add_slot_operating_status.sql` | 서비스명·시작 시각 유니크 인덱스 | 멱등 보충의 DB 안전장치 |
| `compose.yaml` | 로컬 전체 데모 실행 환경 | 데모 일정 보충 기능을 명시적으로 활성화 |

## 설계

### 선택한 방식

Repository가 PostgreSQL의 `generate_series`와 `ON CONFLICT DO NOTHING`을 이용해 향후
14일의 표준 시간표를 한 문장으로 보충한다. Service가 Transaction 경계를 담당하고,
조건부 Job이 애플리케이션 시작 시 한 번 실행한 뒤 매일 00:05(Asia/Seoul)에 다시
실행한다. 기능은 기본값이 꺼져 있고 Compose Backend에서만 활성화한다.

### 검토한 대안

| 대안 | 장점 | 단점 | 판단 |
| --- | --- | --- | --- |
| 새 Versioned Migration으로 현재 날짜 일정 추가 | 구현이 단순함 | 시간이 지나면 동일 문제가 재발함 | 제외 |
| PostgreSQL Volume 초기화 | 기존 Seed를 재실행함 | 사용자 데이터를 삭제하고 재발 가능 | 제외 |
| 관리자 API로 매번 수동 생성 | 운영 흐름과 유사함 | 데모 시작 직후 비어 있고 반복 작업 필요 | 보류 |
| 조건부 자동 보충 | 데이터 보존, 반복 실행 안전, 장기 데모 가능 | 데모 전용 설정과 Job이 추가됨 | 채택 |

## 구현 단계

1. 멱등 일정 보충 Repository와 Transaction Service 구현
2. 시작·일일 실행 Job 및 Compose 전용 설정 추가
3. PostgreSQL 통합 테스트와 실제 Container 재기동 검증

## 완료 조건

- [x] 시작 시 향후 14일 일정 보충
- [x] 동일 범위 재실행 시 중복 0건
- [x] Compose 사용자 화면에서 미래 일정 확인
- [x] 관련 테스트, 전체 회귀, `git diff --check` 통과

## 검증 계획

```powershell
.\mvnw.cmd test
docker compose --profile app up -d --build backend frontend
docker compose exec -T postgres psql -U waitflow -d waitflow -c "..."
git diff --check
```

확인할 결과:

- 최초 보충 후 향후 14일의 9개 시간 선택지가 생성된다.
- 두 번째 보충 결과는 0건이며 DB 중복이 없다.
- Frontend API와 사용자 달력에 미래 일정이 표시된다.

---

## 실제 결과

> 구현 완료 후 아래 내용을 갱신한다.

### 변경 결과

- `DemoSlotScheduleRepository`: 서울 시간 기준 향후 N일의 9개 표준 시간표를
  `ON CONFLICT DO NOTHING`으로 멱등 보충
- `DemoSlotScheduleService`: 일정 보충의 Transaction 경계와 설정값 검증 추가
- `DemoSlotScheduleJob`: 애플리케이션 시작 및 매일 00:05 보충 실행 추가
- `application.yml`, `compose.yaml`: 기본 비활성화·Compose 데모 전용 활성화 설정 추가
- `DemoSlotScheduleServiceIntegrationTest`: 14일 범위와 재실행 중복 방지 검증 추가

### 검증 결과

| 항목 | 명령 또는 방법 | 결과 |
| --- | --- | --- |
| 관련 테스트 | `-Dtest=DemoSlotScheduleServiceIntegrationTest test` | 1개 통과 |
| 전체 회귀 | `.\mvnw.cmd --batch-mode --no-transfer-progress test` | 125개 통과 |
| Container 시작 | `docker compose --profile app up -d --build --wait backend` | Backend Healthy, 126개 추가 |
| DB 범위 | PostgreSQL 미래 일정 조회 | 126개, 2026-11-08~2026-11-21(KST) |
| Frontend API | `GET http://localhost:5173/api/v1/slots` | 전체 192개, 미래 126개 |
| 브라우저 | User 1 예약 화면 | 14일·일별 서비스 시간 표시 확인 |
| Diff 검토 | `git diff --check` | 통과 |

### 계획 대비 차이

계획대로 완료했다. 기존 Migration이나 PostgreSQL Volume을 변경·초기화하지 않고
애플리케이션 수명주기에서 일정을 보충했다.

### 알려진 한계와 후속 후보

- 데모 일정은 고정된 세 서비스·9개 시간표다. 실제 영업시간 관리가 필요해지면 관리자
  정책 모델과 반복 일정 생성 기능으로 대체한다.
- 과거 일정은 자동 삭제하지 않는다. 데이터 보존 정책은 별도 운영 작업으로 다룬다.

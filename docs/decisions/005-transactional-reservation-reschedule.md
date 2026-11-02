# ADR 005: 예약 일정 변경의 Transaction과 Lock 순서

## 상태

채택

## 배경

예약 일정을 `취소 -> 새 예약` 두 요청으로 처리하면 새 Slot 확보에 실패했을 때 기존 예약을
잃을 수 있다. 또한 출발 Slot 감소, 도착 Slot 증가와 Reservation의 Slot 참조 변경이 서로
다른 Transaction에서 처리되면 `reserved_count`와 활성 예약 수가 어긋날 수 있다.

일정 변경은 하나의 Reservation과 두 Slot Aggregate를 함께 갱신하므로 단일 Slot 예약에서
사용하는 원자적 조건부 UPDATE만으로는 전체 변경을 표현하기 어렵다.

## 결정

일정 변경은 하나의 PostgreSQL Transaction으로 처리한다.

1. Reservation을 `FOR UPDATE`로 잠가 같은 예약의 취소·변경 요청을 직렬화한다.
2. 출발 Slot과 도착 Slot을 ID 오름차순으로 `FOR UPDATE` 잠근다.
3. 도착 Slot의 상태, 남은 정원과 사용자 중복 예약을 검증한다.
4. 도착 정원 증가, 출발 정원 감소와 Reservation 이동을 함께 커밋한다.
5. 커밋된 출발 Slot에는 기존 빈자리 알림 흐름을 실행하고 두 Slot Cache를 제거한다.

검증 실패나 DB unique 제약 위반은 Transaction을 롤백하여 기존 예약과 두 정원을 보존한다.

## 근거

- 한 요청이 세 행의 일관된 스냅샷을 확보하므로 부분 변경을 노출하지 않는다.
- Reservation 선점은 변경과 취소가 동시에 같은 예약을 수정하는 것을 방지한다.
- 두 Slot의 잠금 순서를 고정하면 반대 방향 변경 요청 사이의 교착 가능성을 줄인다.
- PostgreSQL이 최종 정원 권한이라는 기존 경계를 유지하며 Redis 상태에 의존하지 않는다.
- 동시 통합 테스트에서 capacity 1인 도착 Slot을 두 예약이 경쟁할 때 한 건만 성공하고 패자
  예약은 출발 Slot에 남는 것을 확인한다.

## 결과와 트레이드오프

- 일정 변경 성공과 실패가 사용자 관점에서 원자적이다.
- 다중 행 비관적 잠금 때문에 인기 Slot의 변경 요청은 직렬 대기할 수 있다.
- 모든 코드 경로가 Reservation 다음 Slot ID 오름차순이라는 잠금 규칙을 지켜야 한다.
- 출발 Slot 빈자리 처리는 기존 `ReservationCanceledEvent`를 재사용한다. 외부 메시지와
  Outbox의 의미는 이미 `VACANCY_NOTIFICATION_REQUESTED`이지만, 내부 Event 이름은 향후
  빈자리 중심 이름으로 일반화할 수 있다.

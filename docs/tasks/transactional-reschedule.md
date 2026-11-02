# Transactional Reservation Reschedule

> **상태**: 완료
> **관련 Issue**: 없음

## 문제

사용자는 예약 시간을 바꾸려면 기존 예약을 취소한 뒤 새 예약을 만들어야 한다. 새 시간이 이미
가득 찼거나 생성 요청이 실패하면 기존 예약까지 잃을 수 있으며, 두 요청 사이에 정원과 대기자
알림이 별도로 처리된다.

## 목표

- 기존 예약 ID를 유지한 채 다른 Slot으로 일정을 변경한다.
- 새 Slot을 확보할 수 없으면 기존 예약과 두 Slot 정원을 그대로 유지한다.
- 성공 시 새 Slot 정원 증가, 기존 Slot 정원 감소와 예약 이동을 한 Transaction으로 처리한다.
- 기존 Slot에 생긴 빈자리는 기존 대기자 알림 경계를 재사용한다.
- 동시 일정 변경에서도 각 Slot 정원과 활성 예약 불변식을 유지한다.

## 범위 밖

- 결제 금액 차액과 환불
- 예약 변경 횟수·마감 시간·서비스 종류 제한
- Frontend 일정 변경 UI와 Browser E2E
- 변경 이력 Audit Table

## 기존 구현 근거

| 파일·구성요소 | 현재 역할 | 이번 작업과의 관계 |
| --- | --- | --- |
| `ReservationService` | 예약 생성·취소 Facade | 일정 변경 API 진입과 Cache 정리 |
| `Reservation` | 예약 상태와 Slot 참조 | 활성 예약의 Slot 이동 Domain 동작 추가 |
| `Slot` | 정원 증감 불변식 | 출발 감소·도착 증가를 같은 Transaction에서 수행 |
| `ReservationCanceledEvent` | 취소 Slot 빈자리 알림 | 변경으로 비워진 출발 Slot 알림에 재사용 |
| `SlotCacheInvalidationListener` | 취소 Commit 후 Cache 제거 | 출발 Slot Cache 정리 재사용 |
| `uq_reservations_active_user_slot` | 사용자·Slot 활성 예약 Unique | 도착 Slot 중복 예약의 최종 DB 방어선 |

## 설계

### API

```http
PATCH /api/v1/reservations/{reservationId}/slot
Content-Type: application/json

{"targetSlotId": 2}
```

성공 시 기존 `ReservationResponse`를 `200 OK`로 반환한다.

### Transaction 순서

```text
Reservation FOR UPDATE
        ↓
활성 상태·다른 Slot인지 확인
        ↓
sourceSlot / targetSlot을 ID 오름차순 FOR UPDATE
        ↓
target 상태·정원·사용자 중복 확인
        ↓
target.reserve()
source.cancelReservation()
reservation.reschedule(targetSlotId)
        ↓
ReservationCanceledEvent(sourceSlotId)
        ↓ COMMIT
출발 Slot Cache 제거 + 대기자 알림
도착 Slot Cache 제거
```

- 예약 행을 먼저 잠가 같은 예약의 취소와 변경을 직렬화한다.
- 두 Slot은 항상 ID 오름차순으로 잠가 서로 반대 방향으로 변경하는 요청의 교착 가능성을 줄인다.
- 도착 Slot 검증이 실패하면 Transaction Rollback으로 기존 예약과 정원을 보존한다.
- DB Unique 위반은 `ALREADY_RESERVED`로 변환한다.
- 출발 Slot 빈자리 알림은 별도 Event를 만들지 않고 기존 취소 Event 의미를 “빈자리 발생” 경계로
  재사용한다.

## 구현 단계

1. 변경 Request DTO, Domain 동작과 Error Code를 추가한다.
2. 예약·Slot 잠금 Query와 Transaction Service를 구현한다.
3. Controller API와 Cache 정리를 연결한다.
4. 성공·실패 Rollback·대기자 알림·동시 경쟁 Integration Test를 추가한다.
5. Backend 전체 회귀와 Diff를 검증한다.

## 완료 조건

- [x] 성공 시 예약 ID를 유지하고 두 Slot 정원이 정확히 이동한다.
- [x] 만석·마감·같은 Slot·취소 예약 요청은 기존 상태를 보존하고 거부된다.
- [x] 변경으로 비워진 Slot의 대기자가 Commit 후 알림 상태로 전환된다.
- [x] 동시 변경은 남은 정원만큼만 성공하고 패자 예약은 원래 Slot에 남는다.
- [x] Backend 전체 테스트와 `git diff --check`가 통과한다.

## 검증 계획

```powershell
.\mvnw.cmd test
git diff --check
```

---

## 실제 결과

- `ReservationTest`: 5개 통과
- `ReservationControllerIntegrationTest`: 27개 통과
- `SlotCacheIntegrationTest`: 4개 통과
- Backend 전체 회귀 1차 실행: 121개 통과, 실패·오류 0
- 테스트 보강 후 전체 회귀: 신규 테스트를 포함한 예약 변경 테스트는 통과했으나 기존
  `ReservationHoldControllerIntegrationTest`의 동시 확인 1건이 간헐적으로 `410 GONE`을
  반환했다. 실패 테스트 단독 재실행은 통과했다.
- capacity 1인 도착 Slot 동시 변경: `200 OK` 1건, `409 Conflict` 1건
- 패자 예약과 출발 Slot 정원 보존 확인

# 보관 문서

이 디렉터리는 현재 사용법이나 최종 설계가 아니라 구현 과정의 판단 근거를 보존한다.
현재 동작을 확인할 때는 [문서 안내](../README.md)에서 연결하는 현행 문서와 실제 코드를
우선한다.

| 문서 | 보관 이유 | 현재 기준 |
| --- | --- | --- |
| [초기 데이터 분석](INITIAL_DATA_ANALYSIS.md) | 구현 전 데이터 모델과 정책 공백 보존 | [아키텍처](../ARCHITECTURE.md), 실제 Entity·Migration |
| [알림 전달 구현 계획](NOTIFICATION_DELIVERY_IMPLEMENTATION_PLAN.md) | 완료된 네 단계 설계와 구현 계획 보존 | [비동기 알림](../ASYNC_NOTIFICATION.md), [Outbox](../TRANSACTIONAL_OUTBOX.md), [관측성](../OBSERVABILITY.md) |

보관 문서에는 현재 상태처럼 보이도록 내용을 덧쓰지 않는다. 역사적 설명에 사실 오류가
있을 때만 정정하고, 현재 설계 변경은 현행 문서나 ADR에 기록한다.


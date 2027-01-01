# Raw experiment results

이 디렉터리는 `EXPERIMENT_PROTOCOL.md`에 따라 실행한 k6 `--summary-export` JSON을
보관한다. 파일명은 측정일, 시나리오, 설정, 실행 번호를 포함한다.

```text
YYYY-MM-DD_<scenario>_<variant>_run-N.json
```

JSON은 k6가 생성한 원본이며 수동으로 수정하지 않는다. 비교표에는 모든 실행을
포함하고 대표값은 5회 Median을 사용한다.

`slot-read-saturation` 결과는 `READ_SLEEP_SECONDS=0`인 별도 포화 부하 실험이다.
기본 1초 think time을 사용한 `slot-read` 결과와 같은 표에서 직접 비교하지 않는다.

`slot-cache-transaction` 결과는 Cache hit가 실제 PostgreSQL transaction을 여는지
확인한 5초 진단 실행이다. HTTP 결과는 장시간 성능 기준이 아니라 DB 통계와 함께
해석한다.

`login-limit` 결과는 `load-tests/measure-login-limit.py`가 k6 출력과 서버 집계를 모아 만든 JSON이다.
지연시간이 아니라 요청이 비밀번호 확인까지 간 횟수를 비교하므로 전후 3회씩 실행하고 모든 회차를
적는다.

`backend-ha` 결과는 `load-tests/measure-ha.py`가 Backend 2대에 부하를 주며 1대를 멈추고 k6 출력, nginx 기록,
DB 상태를 모아 만든 JSON이다. 실패한 요청을 종류별로 적고 모든 회차를 표에 싣는다.

`cache-mixed` 결과는 `load-tests/measure-cache-mixed.py`가 k6 출력, Cache Metric, DB 통계를 모아 만든
JSON이다. `loadMet`이 `false`이면 목표 부하에 못 미친 실행이다.

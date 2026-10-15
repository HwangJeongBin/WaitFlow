# Raw experiment results

이 디렉터리는 `EXPERIMENT_PROTOCOL.md`에 따라 실행한 k6 `--summary-export` JSON을
보관한다. 파일명은 측정일, 시나리오, 설정, 실행 번호를 포함한다.

```text
YYYY-MM-DD_<scenario>_<variant>_run-N.json
```

JSON은 k6가 생성한 원본이며 수동으로 수정하지 않는다. 비교표에는 모든 실행을
포함하고 대표값은 5회 Median을 사용한다.

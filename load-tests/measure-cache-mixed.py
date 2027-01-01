"""조회와 예약이 함께 몰릴 때 Redis Slot Cache가 예약을 빠르게 하는지 측정한다.

짧은 시험: python load-tests/measure-cache-mixed.py waitflow-cache:<commit> --quick
본 측정:   python load-tests/measure-cache-mixed.py waitflow-cache:<commit>
집계만:    python load-tests/measure-cache-mixed.py --summary

예약은 초당 20건으로 고정하고 조회만 초당 100/300/600건으로 바꾼다. 조회량마다 Cache를 끈 실행과 켠
실행을 한 쌍으로 5쌍 잰다. 앞뒤 순서 때문에 생기는 차이를 줄이려고 쌍마다 먼저 재는 쪽을 바꾼다.

판정 기준(측정 전에 정함)
- 같은 조회량에서 5쌍 중 4쌍 이상, Cache를 켰을 때 예약 p95가 20% 넘게 줄면 "효용 있음"
- 그 외는 "효용 없음"
- 측정 구간의 조회나 예약 완료 수가 목표의 95%에 못 미치거나 실패가 1%를 넘으면 그 실행은
  "목표 부하 미달"이다. PC 한계일 수 있으므로 판정과 따로 적는다.

기존 Compose Stack과 볼륨을 쓰지 않는다. 전용 네트워크와 메모리 위의 빈 PostgreSQL을 새로 만들고,
끝나면 이 도구가 만든 Container와 네트워크만 지운다. 비밀번호는 실행할 때마다 새로 만들고 남기지 않는다.
"""
import argparse
import datetime as dt
import json
import os
import re
import secrets
import statistics
import subprocess
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RESULTS = ROOT / "docs/experiments/results"
NAME = "waitflow-cache-measure"
SUBNET = "10.231.80"
READ_RATES = [100, 300, 600]
RESERVE_RATE = 20
PAIRS = 5
SLOT_ID_BASE, SLOT_COUNT = 9001, 10
USER_ID_BASE, USER_COUNT = 1000, 100
ENV = {**os.environ, "WAITFLOW_DEMO_USER_PASSWORD": secrets.token_urlsafe(18), "MSYS_NO_PATHCONV": "1"}

# prepare-spike.sql이 만든 부하 시험 계정을 쓰고, 예약이 정원에 막히지 않는 일정만 따로 둔다.
RESET_SQL = f"""
DELETE FROM reservations WHERE slot_id BETWEEN {SLOT_ID_BASE} AND {SLOT_ID_BASE + SLOT_COUNT - 1};
DELETE FROM slots WHERE id BETWEEN {SLOT_ID_BASE} AND {SLOT_ID_BASE + SLOT_COUNT - 1};
INSERT INTO slots (id, service_name, start_at, end_at, capacity, reserved_count, version)
SELECT id, 'Cache Measure ' || id, now() + interval '3 days', now() + interval '3 days 1 hour', 1000, 0, 0
FROM generate_series({SLOT_ID_BASE}, {SLOT_ID_BASE + SLOT_COUNT - 1}) AS generated(id);
VACUUM ANALYZE reservations;
VACUUM ANALYZE slots;
"""


def docker(*args, data=None, check=True):
    done = subprocess.run(["docker", *args], env=ENV, input=data, capture_output=True,
                          text=True, encoding="utf-8", errors="replace", timeout=300)
    if check and done.returncode:
        raise RuntimeError(f"docker {args[0]} 실패: {done.stderr[-800:]}")
    return done.stdout


def start(name, ip, image, *options):
    docker("run", "-d", "--rm", "--name", f"{NAME}-{name}", "--network", NAME, "--ip", f"{SUBNET}.{ip}",
           "--network-alias", name, *options, image)


def remove(*names):
    docker("rm", "-f", *[f"{NAME}-{name}" for name in names], check=False)


def wait_for(what, check, seconds=120):
    limit = time.time() + seconds
    while time.time() < limit:
        try:
            if check():
                return
        except RuntimeError:
            pass
        time.sleep(1)
    raise RuntimeError(f"{seconds}초 안에 준비되지 않음: {what}")


def psql(sql):
    return docker("exec", "-i", f"{NAME}-postgres", "psql", "-U", "waitflow", "-v", "ON_ERROR_STOP=1",
                  "-qAt", data=sql).strip()


def start_backend(image, cache):
    start("backend", 3, image,
          "-e", "WAITFLOW_DB_URL=jdbc:postgresql://postgres:5432/waitflow",
          "-e", "WAITFLOW_REDIS_HOST=redis",
          "-e", f"WAITFLOW_SLOT_CACHE_ENABLED={'true' if cache == 'on' else 'false'}",
          "-e", "WAITFLOW_DEMO_USER_PASSWORD")
    wait_for("backend", lambda: docker("exec", f"{NAME}-backend", "wget", "-qO-",
                                       "http://localhost:8080/api/v1/slots"))


def cache_reads():
    """Backend가 센 Cache 조회 결과. Cache를 끄면 아무것도 세지 않는다."""
    text = docker("exec", f"{NAME}-backend", "wget", "-qO-", "http://localhost:8080/actuator/prometheus")
    counts = {"hit": 0, "miss": 0, "fallback": 0}
    for labels, value in re.findall(r"^waitflow_slot_cache_operation_seconds_count\{(.*)\} (\S+)$", text, re.M):
        outcome = re.search(r'outcome="(\w+)"', labels).group(1)
        if 'operation="get"' in labels:
            counts[outcome] += int(float(value))
    return counts


def slot_scans():
    return int(psql("SELECT pg_stat_clear_snapshot(); "
                    "SELECT seq_scan + idx_scan FROM pg_stat_user_tables WHERE relname = 'slots'").split("\n")[-1])


def run_once(image, read_rate, cache, warmup, measure):
    docker("exec", f"{NAME}-redis", "redis-cli", "FLUSHALL")
    psql(RESET_SQL)
    start_backend(image, cache)
    try:
        scans_before = slot_scans()
        variables = {"READ_RATE": read_rate, "RESERVE_RATE": RESERVE_RATE, "WARMUP_SECONDS": warmup,
                     "MEASURE_SECONDS": measure, "SLOT_ID_BASE": SLOT_ID_BASE, "SLOT_COUNT": SLOT_COUNT,
                     "USER_ID_BASE": USER_ID_BASE, "USER_COUNT": USER_COUNT}
        output = docker("run", "--rm", "--name", f"{NAME}-k6", "--network", NAME, "--ip", f"{SUBNET}.10",
                        "-v", f"{ROOT / 'load-tests'}:/scripts:ro", "-e", "WAITFLOW_DEMO_USER_PASSWORD",
                        *[part for key, value in variables.items() for part in ("-e", f"{key}={value}")],
                        "grafana/k6:0.54.0", "run", "--quiet", "/scripts/cache-mixed.js")
        result = json.loads(output)
        time.sleep(2)  # PostgreSQL 통계가 반영될 시간
        result["wholeRun"] = {"cacheReads": cache_reads(), "slotTableScans": slot_scans() - scans_before}
    finally:
        remove("backend")
    result["countsConsistent"] = psql(
        "SELECT bool_and(reserved_count = (SELECT count(*) FROM reservations r WHERE r.slot_id = s.id "
        f"AND r.status = 'RESERVED')) FROM slots s WHERE id >= {SLOT_ID_BASE}") == "t"
    result["loadMet"] = all(
        result[kind]["ok"] >= rate * measure * 0.95
        and result[kind]["failed"] <= (result[kind]["ok"] + result[kind]["failed"]) * 0.01
        for kind, rate in (("read", read_rate), ("reserve", RESERVE_RATE)))
    return result


def summarize(results):
    for read_rate in sorted({item["readRate"] for item in results}):
        print(f"\n조회 초당 {read_rate}건, 예약 초당 {RESERVE_RATE}건")
        pairs, improved = {}, 0
        for item in results:
            if item["readRate"] == read_rate:
                pairs.setdefault(item["pair"], {})[item["cache"]] = item
        for number, pair in sorted(pairs.items()):
            off, on = (pair[key]["reserve"]["durationMs"]["p(95)"] for key in ("off", "on"))
            better = on < off * 0.8
            improved += better
            short = "" if all(item["loadMet"] for item in pair.values()) else "  목표 부하 미달"
            print(f"  {number}쌍 예약 p95 끔 {off:7.1f}ms 켬 {on:7.1f}ms 변화 {(on / off - 1) * 100:+6.1f}%"
                  f"  {'20% 넘게 줄어듦' if better else '기준 미달'}{short}")
        for cache in ("off", "on"):
            group = [pair[cache] for pair in pairs.values()]
            middle = lambda pick: statistics.median(pick(item) for item in group)
            print(f"  중앙값({cache:3}) 예약 p50 {middle(lambda i: i['reserve']['durationMs']['med']):6.1f}ms"
                  f" p95 {middle(lambda i: i['reserve']['durationMs']['p(95)']):6.1f}ms"
                  f" | 조회 p50 {middle(lambda i: i['read']['durationMs']['med']):6.1f}ms"
                  f" p95 {middle(lambda i: i['read']['durationMs']['p(95)']):6.1f}ms"
                  f" | slots 테이블 조회 {middle(lambda i: i['wholeRun']['slotTableScans']):.0f}회")
        if len(pairs) == PAIRS:
            print(f"  판정: {'효용 있음' if improved >= 4 else '효용 없음'} ({PAIRS}쌍 중 {improved}쌍)")
        else:
            print(f"  판정하지 않음: {PAIRS}쌍이 필요한데 {len(pairs)}쌍만 있음")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("image", nargs="?")
    parser.add_argument("--quick", action="store_true", help="조회량마다 짧게 1쌍만 재고 결과를 저장하지 않는다")
    parser.add_argument("--summary", action="store_true", help="저장된 결과를 다시 집계한다")
    args = parser.parse_args()
    if args.summary:
        files = sorted(RESULTS.glob("*_cache-mixed_*.json"))
        return summarize([json.loads(file.read_text(encoding="utf-8")) for file in files])
    if not args.image:
        parser.error("image가 필요하다")
    running = docker("ps", "--filter", "name=waitflow", "--format", "{{.Names}}").split()
    if running:
        raise SystemExit(f"다른 WaitFlow Container가 실행 중이라 측정하지 않는다: {', '.join(running)}")

    warmup, measure, pairs = (3, 5, 1) if args.quick else (15, 30, PAIRS)
    image_id = docker("image", "inspect", "-f", "{{.Id}}", args.image).strip()
    commit = docker("image", "inspect", "-f", "{{range .Config.Env}}{{println .}}{{end}}", args.image)
    commit = re.search(r"^WAITFLOW_BUILD_GIT_SHA=(.*)$", commit, re.M).group(1)
    results = []
    try:
        docker("network", "create", "--subnet", f"{SUBNET}.0/24", NAME)
        start("postgres", 4, "postgres:17-alpine", "--tmpfs", "/var/lib/postgresql/data",
              "-e", "POSTGRES_DB=waitflow", "-e", "POSTGRES_USER=waitflow", "-e", "POSTGRES_PASSWORD=waitflow")
        start("redis", 5, "redis:7-alpine")
        wait_for("postgres", lambda: docker("exec", f"{NAME}-postgres", "psql", "-h", "127.0.0.1",
                                            "-U", "waitflow", "-c", "select 1"))
        start_backend(args.image, "off")  # 스키마와 데모 계정을 만든다
        remove("backend")
        psql((ROOT / "load-tests/prepare-spike.sql").read_text(encoding="utf-8"))
        for pair in range(1, pairs + 1):
            for read_rate in READ_RATES:
                for cache in (("off", "on") if pair % 2 else ("on", "off")):
                    started = dt.datetime.now(dt.timezone.utc)
                    result = {"readRate": read_rate, "reserveRate": RESERVE_RATE, "cache": cache, "pair": pair,
                              "warmupSeconds": warmup, "measureSeconds": measure,
                              "startedAt": started.isoformat(timespec="seconds"),
                              "gitCommit": commit, "imageId": image_id,
                              **run_once(args.image, read_rate, cache, warmup, measure)}
                    results.append(result)
                    if not args.quick:
                        path = RESULTS / (f"{started:%Y-%m-%d}_cache-mixed_read-{read_rate}_cache-{cache}"
                                          f"_run-{pair}.json")
                        path.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
                    print(f"{pair}쌍 조회 {read_rate} Cache {cache}: 조회 {result['read']['ok']}건 "
                          f"예약 {result['reserve']['ok']}건 실패 {result['read']['failed']}/"
                          f"{result['reserve']['failed']} 누락 {result['droppedIterations']} "
                          f"예약 p95 {result['reserve']['durationMs']['p(95)']:.1f}ms "
                          f"부하 {'충족' if result['loadMet'] else '미달'} "
                          f"예약 수 {'일치' if result['countsConsistent'] else '불일치'} "
                          f"{result['wholeRun']}", flush=True)
    finally:
        remove("k6", "backend", "redis", "postgres")
        docker("network", "rm", NAME, check=False)
    summarize(results)


if __name__ == "__main__":
    main()

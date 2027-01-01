"""Backend 2대 환경에서 로그인 유지, 로그인 시도 한도, 중단 중 실패와 회복 시간을 잰다.

예: python load-tests/measure-ha.py before waitflow-ha:before --run 1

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
import tempfile
import time
from collections import Counter, defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RESULTS = ROOT / "docs/experiments/results"
NAME = "waitflow-ha-measure"
SUBNET = "10.231.80"
ENV = {**os.environ, "WAITFLOW_DEMO_USER_PASSWORD": secrets.token_urlsafe(18),
       "WAITFLOW_ADMIN_PASSWORD": secrets.token_urlsafe(18), "MSYS_NO_PATHCONV": "1"}
LIMIT_SCENARIOS = ["single-account", "spraying", "spoofed-ip", "admin", "burst"]
FAULTS = {
    "kill": ("backend-1", ["kill"], ["start"]),
    "stop": ("backend-1", ["stop", "-t", "40"], ["start"]),
    "pause": ("backend-1", ["pause"], ["unpause"]),
    "redis": ("redis", ["stop", "-t", "5"], ["start"]),
}
FAULT_AT, FAULT_SECONDS = 12, 15
FAILED = {"server_error", "no_response"}
# 한 요청이 거쳐 간 서버와 연결 여부를 남긴다. 연결된 뒤 다른 서버로 다시 보낸 요청을 찾는 데 쓴다.
NGINX_LOG = ("log_format measure 'MEASURE|$msec|$request_method|$uri|$status|$upstream_addr|"
             "$upstream_status|$upstream_connect_time|$upstream_response_time';\n"
             "access_log /dev/stdout measure;\n")
RECEIVER = """
import http.server, sys
class Handler(http.server.BaseHTTPRequestHandler):
    def do_POST(self):
        self.rfile.read(int(self.headers.get('Content-Length', 0)))
        print('KEY|' + self.headers.get('Idempotency-Key', ''), flush=True)
        self.send_response(204)
        self.end_headers()
    def log_message(self, *args):
        pass
http.server.ThreadingHTTPServer.request_queue_size = int(sys.argv[1])
http.server.ThreadingHTTPServer(('', 9000), Handler).serve_forever()
"""
SEED = """
INSERT INTO users (id, name, login_id, password_hash)
SELECT n, 'Load Test User ' || n, 'user' || n, demo.password_hash
FROM generate_series(1001, 2999) AS n, users AS demo WHERE demo.login_id = 'user1';
INSERT INTO slots (id, service_name, start_at, end_at, capacity)
SELECT 900000 + n, 'HA Measure', date_trunc('hour', now()) + interval '30 days' + n * interval '1 hour',
       date_trunc('hour', now()) + interval '30 days' + n * interval '1 hour' + interval '30 minutes',
       CASE WHEN n <= 10 THEN 2 ELSE 1000 END
FROM generate_series(1, 20) AS n;
INSERT INTO waitlists (user_id, slot_id, status, waitlist_type)
SELECT 2500 + n, 900001 + n % 10, 'WAITING', 'SLOT' FROM generate_series(0, 499) AS n;
"""
# 정원 2명인 10개는 경합과 대기 알림을, 1000명인 10개는 계속 성공하는 예약을 만든다.
SLOTS = ",".join(str(900000 + n) for n in range(1, 21))


def docker(*args, data=None, check=True):
    done = subprocess.run(["docker", *args], env=ENV, input=data, capture_output=True,
                          text=True, encoding="utf-8", errors="replace", timeout=300)
    if check and done.returncode:
        raise RuntimeError(f"docker {args[0]} 실패: {done.stderr[-800:]}")
    return done.stdout


def container(name):
    return f"{NAME}-{name}"


def start(name, ip, image, *options, aliases=(), command=()):
    docker("run", "-d", "--name", container(name), "--network", NAME, "--ip", f"{SUBNET}.{ip}",
           *[part for alias in (name, *aliases) for part in ("--network-alias", alias)],
           *options, image, *command)


def wait_for(what, check, seconds=180):
    began = time.time()
    while time.time() - began < seconds:
        try:
            if check():
                return round(time.time() - began, 1)
        except RuntimeError:
            pass
        time.sleep(1)
    raise RuntimeError(f"{seconds}초 안에 준비되지 않음: {what}")


def sql(query):
    return docker("exec", "-i", container("postgres"), "psql", "-U", "waitflow", "-v", "ON_ERROR_STOP=1",
                  "-At", data=query).strip()


def backend_ready(name):
    return docker("exec", container(name), "wget", "-T", "3", "-qO-", "http://localhost:8080/api/v1/slots")


def docker_time():
    """k6와 같은 시계를 쓴다. Windows와 Docker VM의 시각은 어긋날 수 있다."""
    text = docker("info", "-f", "{{.SystemTime}}").strip()
    return dt.datetime.fromisoformat(re.sub(r"(\.\d{6})\d*", r"\1", text).replace("Z", "+00:00")).timestamp()


def setup(image, nginx_conf, work, receiver_backlog):
    docker("network", "create", "--subnet", f"{SUBNET}.0/24", NAME)
    start("postgres", 4, "postgres:17-alpine", "--tmpfs", "/var/lib/postgresql/data",
          "-e", "POSTGRES_DB=waitflow", "-e", "POSTGRES_USER=waitflow", "-e", "POSTGRES_PASSWORD=waitflow")
    start("redis", 5, "redis:7-alpine")
    start("rabbitmq", 6, "rabbitmq:4-management-alpine",
          "-e", "RABBITMQ_DEFAULT_USER=waitflow", "-e", "RABBITMQ_DEFAULT_PASS=waitflow")
    start("receiver", 7, "python:3.11-slim", command=("python", "-c", RECEIVER, str(receiver_backlog)))
    wait_for("postgres", lambda: docker("exec", container("postgres"), "psql", "-h", "127.0.0.1",
                                        "-U", "waitflow", "-c", "select 1"))
    wait_for("rabbitmq", lambda: docker("exec", container("rabbitmq"), "su-exec", "rabbitmq",
                                        "rabbitmq-diagnostics", "-q", "check_port_connectivity"))
    # 두 대를 동시에 켜서 기동 중 경합도 함께 확인한다.
    for index in (1, 2):
        start(f"backend-{index}", 10 + index, image,
              "-e", "WAITFLOW_DB_URL=jdbc:postgresql://postgres:5432/waitflow",
              "-e", "WAITFLOW_REDIS_HOST=redis", "-e", "WAITFLOW_RABBITMQ_HOST=rabbitmq",
              "-e", "WAITFLOW_NOTIFICATION_MQ_ENABLED=true", "-e", "WAITFLOW_NOTIFICATION_DELIVERY_ENABLED=true",
              "-e", "WAITFLOW_NOTIFICATION_WEBHOOK_URL=http://receiver:9000/notify",
              "-e", "WAITFLOW_DEMO_SCHEDULE_ENABLED=true",
              "-e", f"WAITFLOW_TRUSTED_PROXIES={SUBNET.replace('.', '[.]')}[.]2",
              "-e", "WAITFLOW_DEMO_USER_PASSWORD", "-e", "WAITFLOW_ADMIN_PASSWORD", aliases=("backend",))
    for index in (1, 2):
        wait_for(f"backend-{index}", lambda: backend_ready(f"backend-{index}"))
    (work / "00-measure.conf").write_text(NGINX_LOG, encoding="utf-8", newline="\n")
    start("frontend", 2, "nginx:1.30.6-alpine",
          "-v", f"{nginx_conf}:/etc/nginx/conf.d/default.conf:ro",
          "-v", f"{work / '00-measure.conf'}:/etc/nginx/conf.d/00-measure.conf:ro")
    sql(SEED)
    wait_for("frontend", lambda: docker("exec", container("frontend"), "wget", "-qO-",
                                        "http://127.0.0.1/api/v1/slots"))


def k6(name, ip, script, work, **variables):
    options = [part for key, value in variables.items() for part in ("-e", f"{key}={value}")]
    return subprocess.Popen(
        ["docker", "run", "--name", container(f"k6-{name}"), "--network", NAME, "--ip", f"{SUBNET}.{ip}",
         "--user", "0", "-v", f"{ROOT / 'load-tests'}:/scripts:ro", "-v", f"{work}:/out",
         "-e", "WAITFLOW_DEMO_USER_PASSWORD", *options, "grafana/k6:0.54.0", "run", "--quiet",
         "--out", f"json=/out/{name}.json", f"/scripts/{script}"],
        env=ENV, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, encoding="utf-8", errors="replace")


def finish(name, process, timeout=240):
    output, errors = process.communicate(timeout=timeout)
    if process.returncode:
        raise RuntimeError(f"k6 {name} 실패: {errors[-1500:]}")
    return output


def operations(path):
    rows = []
    with path.open(encoding="utf-8") as lines:
        for line in lines:
            item = json.loads(line)
            if item["type"] == "Point" and item["metric"] == "operation":
                data, tags = item["data"], item["data"]["tags"]
                when = dt.datetime.fromisoformat(re.sub(r"(\.\d{1,6})\d*", r"\1", data["time"])
                                                 .replace("Z", "+00:00")).timestamp()
                # k6는 응답을 받은 시각을 남긴다. 보낸 시각을 기준으로 구간을 나눈다.
                rows.append({"at": when - data["value"] / 1000, "ended": when, "ms": data["value"], "op": tags["op"], "outcome": tags["outcome"],
                             "code": tags.get("code", ""), "http": tags.get("http", "")})
    return sorted(rows, key=lambda row: row["at"])


def measure_functions(work):
    """로그인 유지와 로그인 시도 한도. 접속 IP를 나누려고 Container를 따로 쓴다."""
    session = k6("session", 50, "ha-traffic.js", work, SCENARIO="session")
    limits = {name: k6(name, 101 + index, "login-bruteforce.js", work, SCENARIO=name, ATTEMPTS=100)
              for index, name in enumerate(LIMIT_SCENARIOS)}
    finish("session", session)
    checks = Counter(row["outcome"] for row in operations(work / "session.json") if row["op"] == "me")
    result = {"session": dict(checks), "loginLimit": {}}
    for name, process in limits.items():
        summary = json.loads(finish(name, process))
        result["loginLimit"][name] = {key: summary[key] for key in
                                      ("attempts", "succeeded", "passwordRejected", "blocked", "other")}
    return result


def summarize(rows):
    table = defaultdict(Counter)
    for row in rows:
        table[row["op"]][row["outcome"]] += 1
    times = sorted(row["ms"] for row in rows)
    return {"byOperation": {op: dict(counts) for op, counts in sorted(table.items())},
            "requests": len(rows), "failed": sum(row["outcome"] in FAILED for row in rows),
            "unauthorized": sum(row["outcome"] == "unauthorized" for row in rows),
            "p50Ms": round(statistics.median(times), 1) if times else None,
            "p95Ms": round(times[int(len(times) * 0.95)], 1) if times else None,
            "maxMs": round(times[-1], 1) if times else None}


def proxy_log(since):
    retried, resent = Counter(), Counter()
    for line in docker("logs", "--since", f"{since:.3f}", container("frontend")).splitlines():
        if not line.startswith("MEASURE|"):
            continue
        _, _, method, _, _, address, _, connected, _ = line.split("|")
        if "," not in address:
            continue
        retried[method] += 1
        # 마지막이 아닌 시도가 연결까지 됐다면 요청이 서버에 닿았을 수 있다.
        if any(part.strip() != "-" for part in connected.split(",")[:-1]):
            resent[method] += 1
    return {"retriedByMethod": dict(retried), "resentAfterConnectByMethod": dict(resent)}


def consistency():
    overbooked, mismatched, duplicated, created = sql("""
        SELECT (SELECT count(*) FROM slots WHERE reserved_count > capacity),
               (SELECT count(*) FROM slots s WHERE reserved_count <>
                   (SELECT count(*) FROM reservations r WHERE r.slot_id = s.id AND r.status = 'RESERVED')),
               (SELECT count(*) FROM (SELECT 1 FROM reservations WHERE status = 'RESERVED'
                   GROUP BY user_id, slot_id HAVING count(*) > 1) AS d),
               (SELECT count(*) FROM reservations WHERE slot_id > 900000)""").split("|")
    return {"overbookedSlots": int(overbooked), "countMismatchedSlots": int(mismatched),
            "duplicateActiveReservations": int(duplicated), "reservationsCreatedTotal": int(created)}


def notifications():
    def drained():
        return sql("""SELECT (SELECT count(*) FROM notification_outbox WHERE status <> 'PUBLISHED')
            + (SELECT count(*) FROM notification_deliveries WHERE status NOT IN ('SENT', 'FAILED'))""") == "0"
    try:
        waited = wait_for("알림 처리", drained, 300)
    except RuntimeError:
        waited = None
    keys = Counter(line for line in docker("logs", container("receiver")).splitlines() if line.startswith("KEY|"))
    sent, failed, people = sql("""SELECT count(*) FILTER (WHERE status = 'SENT'),
        count(*) FILTER (WHERE status = 'FAILED'), count(DISTINCT waitlist_id) FROM notification_deliveries""").split("|")
    notified = sql("SELECT count(*) FROM waitlists WHERE notified_at IS NOT NULL")
    return {"drainedAfterSeconds": waited, "deliveriesSent": int(sent), "deliveriesFailed": int(failed),
            "distinctWaitlists": int(people), "waitlistsNotified": int(notified), "webhookRequests": sum(keys.values()),
            "failureReasons": sql("""SELECT coalesce(json_object_agg(reason, n), '{}') FROM (SELECT
                coalesce(last_error, '-') AS reason, count(*) AS n FROM notification_deliveries
                WHERE status = 'FAILED' GROUP BY 1) AS f"""),
            "webhookDuplicates": sum(count - 1 for count in keys.values())}


def measure_fault(fault, index, work):
    target, down, up = FAULTS[fault]
    since, before = docker_time(), consistency()["reservationsCreatedTotal"]
    process = k6(fault, 60 + index, "ha-traffic.js", work, SLOT_IDS=SLOTS)
    time.sleep(FAULT_AT)
    fault_at = docker_time()
    began = time.time()
    docker(*down, container(target))
    command_seconds = round(time.time() - began, 1)
    exit_code = docker("inspect", "-f", "{{.State.ExitCode}}", container(target)).strip()
    time.sleep(max(0, FAULT_SECONDS - (time.time() - began)))
    restored_at = docker_time()
    docker(*up, container(target))
    finish(fault, process)
    rows = operations(work / f"{fault}.json")
    phases = {"before": [row for row in rows if row["at"] < fault_at],
              "during": [row for row in rows if fault_at <= row["at"] < restored_at],
              "afterRestore": [row for row in rows if row["at"] >= restored_at]}
    failures = [row for row in rows if row["outcome"] in FAILED and row["at"] >= fault_at]
    during = [row["at"] - fault_at for row in failures if row["at"] < restored_at]
    created = consistency()
    accepted = sum(row["op"] in ("reserve", "confirm") and row["outcome"] == "ok" for row in rows)
    return {
        "target": target, "command": " ".join(down), "commandSeconds": command_seconds, "exitCode": exit_code,
        "downSeconds": round(restored_at - fault_at, 1),
        "phases": {name: summarize(items) for name, items in phases.items()},
        "failureCodes": dict(Counter(f"{row['op']} {row['http']} {row['code']}" for row in failures)),
        # 이 시각 뒤에 보낸 요청은 멈춘 서버가 돌아오기 전까지 모두 성공했다.
        "lastFailedRequestSentAfterSeconds": round(max(during), 2) if during else None,
        "lastFailureSeenAfterSeconds": round(max(row["ended"] for row in failures) - fault_at, 2) if failures else None,
        "slowAfterFault": sum(row["ms"] >= 1000 for row in rows if row["at"] >= fault_at),
        "failuresAfterRestore": sum(row["at"] >= restored_at for row in failures),
        "proxy": proxy_log(since),
        "consistency": created,
        "reservationsCreated": created["reservationsCreatedTotal"] - before,
        "reservationsAccepted": accepted,
        "notifications": notifications(),
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("label")
    parser.add_argument("image")
    parser.add_argument("--run", type=int, default=1)
    parser.add_argument("--faults", default=",".join(FAULTS), help="비우면 로그인 유지와 한도만 잰다")
    parser.add_argument("--nginx-conf", type=Path, default=ROOT / "frontend/nginx.conf")
    # 기본값 5는 Python HTTPServer의 기본값이다. Backend 2대는 동시에 최대 100개를 연결한다.
    parser.add_argument("--receiver-backlog", type=int, default=5, help="알림 수신기가 받아 둘 연결 수")
    parser.add_argument("--keep-output", type=Path, help="k6 원본과 Backend 로그를 남길 폴더")
    args = parser.parse_args()
    if docker("ps", "-aq", "--filter", f"name=^{NAME}"):
        raise SystemExit(f"{NAME} Container가 이미 있다. 다른 측정이 실행 중인지 먼저 확인한다.")

    started = dt.datetime.now(dt.timezone.utc)
    result = {"label": args.label, "run": args.run, "receiverBacklog": args.receiver_backlog, "startedAt": started.isoformat(timespec="seconds"),
              "imageId": docker("image", "inspect", "-f", "{{.Id}}", args.image).strip(), "faults": {}}
    with tempfile.TemporaryDirectory(prefix="waitflow-ha-") as temporary:
        work = args.keep_output.resolve() if args.keep_output else Path(temporary)
        work.mkdir(parents=True, exist_ok=True)
        try:
            setup(args.image, args.nginx_conf.resolve(), work, args.receiver_backlog)
            result["startup"] = {"duplicateDemoSlots": int(sql(
                "SELECT count(*) - count(DISTINCT (lower(service_name), start_at)) FROM slots"))}
            result.update(measure_functions(work))
            print(json.dumps({key: result[key] for key in ("startup", "session", "loginLimit")},
                             ensure_ascii=False), flush=True)
            for index, fault in enumerate(filter(None, args.faults.split(","))):
                if index:
                    wait_for("backend-1", lambda: backend_ready("backend-1"))
                item = result["faults"][fault] = measure_fault(fault, index, work)
                print(fault, json.dumps(item, ensure_ascii=False), flush=True)
            path = RESULTS / f"{started:%Y-%m-%d}_backend-ha_{args.label}_run-{args.run}.json"
            path.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        finally:
            if args.keep_output:
                for index in (1, 2):
                    (work / f"backend-{index}.log").write_text(
                        docker("logs", container(f"backend-{index}"), check=False), encoding="utf-8")
            names = docker("ps", "-a", "--filter", f"name=^{NAME}-", "--format", "{{.Names}}").split()
            if names:
                docker("rm", "-f", "-v", *names, check=False)
            docker("network", "rm", NAME, check=False)


if __name__ == "__main__":
    main()

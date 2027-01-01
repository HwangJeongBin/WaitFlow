"""장애 처리용 커넥션 풀 분리 전후를 같은 조건으로 한 회차씩 측정한다.

분리용 스택(compose.isolated.yaml), slack-relay.py, slow-partner.py가 떠 있어야 한다.
격리용 DB 볼륨을 지우고 다시 만들므로, 볼륨이 분리용 프로젝트의 것인지 먼저 확인한다.

예: python load-tests/measure-incident-pool.py shared-pool 1 --demo-dir ../incident-demo --raw-dir <폴더>
Backend가 1대(`backend`, 18080 포트)이던 데모 저장소의 정해진 이미지를 재는 도구다. 2대 구성에는 쓸 수 없다.
Backend 로그는 --raw-dir에만 두고, 결과 폴더에는 비밀값이 없는 JSON만 남긴다.
"""
import argparse
import ctypes
import datetime as dt
import json
import os
import re
import subprocess
import sys
import threading
import time
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RESULTS = ROOT / "docs/experiments/results"
PROJECT = "waitflow-isolated"
VOLUME = PROJECT + "_waitflow-postgres-data"
BACKEND, POSTGRES = PROJECT + "-backend-1", PROJECT + "-postgres-1"
RELAY = PROJECT + "-slack-relay"
BAD_PR = 2
SHARED = ("base-prev", "bcbdea8325e18520a339bff7c149dd820a958f8a",
          "bad-prev", "81890e76d2a134fa20d31ed992a040c21e098da4")
SPLIT = ("base", "ee540ef8cb3d4c97d5f74ef68704788b955eb7f4",
         "bad", "b660831ffe6696eea7a1d3a2725886bcf0826007")
# 조건: (바탕 이미지, 바탕 sha, 장애 이미지, 장애 sha), 장애 버전의 풀 크기
CONDITIONS = {
    "shared-pool": (SHARED, {"HikariPool-1": 10}),
    "split-pool": (SPLIT, {"HikariPool-1": 10, "incident": 3}),
    "shared-pool-13": (SHARED, {"HikariPool-1": 13}),
}
WATCH = """select 'T', to_char(clock_timestamp() at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US'),
 'incident', id, alert_name, '' from incidents
union all select 'T', to_char(clock_timestamp() at time zone 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US'),
 'task', id, type, status from incident_tasks where finished_at is not null
"""


class Aborted(Exception):
    pass


def run(*command, cwd=ROOT, env=None, data=None, check=True, timeout=900):
    done = subprocess.run(command, cwd=cwd, env={**os.environ, **(env or {})}, input=data,
                          capture_output=True, text=True, encoding="utf-8", errors="replace",
                          timeout=timeout)
    if check and done.returncode:
        raise Aborted(f"{' '.join(command[:4])} 실패: {done.stderr[-600:]}")
    return done.stdout


def sql(query):
    return run("docker", "exec", "-i", POSTGRES, "psql", "-U", "waitflow", "-d", "waitflow",
               "-v", "ON_ERROR_STOP=1", "-q", "-At", data=query).strip()


def rows(query):
    return json.loads(sql(f"select coalesce(json_agg(q), '[]') from ({query}) q"))


def http(url):
    with urllib.request.urlopen(url, timeout=10) as response:
        return response.read().decode()


def now():
    return dt.datetime.now(dt.timezone.utc)


def log(text):
    print(f"{dt.datetime.now():%H:%M:%S} {text}", flush=True)


def parse(value):
    time_ = dt.datetime.fromisoformat(value.replace("Z", "+00:00"))
    return time_ if time_.tzinfo else time_.replace(tzinfo=dt.timezone.utc)


def wait_for(check, seconds, what, interval=5):
    limit = time.time() + seconds
    while not check():
        if time.time() > limit:
            raise Aborted(f"{seconds}초 안에 끝나지 않음: {what}")
        time.sleep(interval)


def active_alerts():
    alerts = json.loads(http("http://localhost:19090/api/v1/alerts"))["data"]["alerts"]
    names = {a["labels"]["alertname"] for a in alerts}
    names |= {a["labels"]["alertname"] for a in json.loads(http("http://localhost:19093/api/v2/alerts"))}
    return sorted(names)


def silence_backend_down():
    """DB를 다시 만드는 동안 Backend가 1분 넘게 멈춰도 그 경보가 새 DB에 장애로 남지 않게 한다."""
    body = {"matchers": [{"name": "alertname", "value": "WaitflowBackendDown", "isRegex": False}],
            "startsAt": now().isoformat(), "endsAt": (now() + dt.timedelta(minutes=15)).isoformat(),
            "createdBy": "measure-incident-pool", "comment": "DB 초기화 동안만 사용"}
    request = urllib.request.Request("http://localhost:19093/api/v2/silences", json.dumps(body).encode(),
                                     {"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=10) as response:
        return json.loads(response.read())["silenceID"]


def expire_silence(silence):
    urllib.request.urlopen(urllib.request.Request(
        "http://localhost:19093/api/v2/silence/" + silence, method="DELETE"), timeout=10).close()


def queued():
    out = run("docker", "exec", PROJECT + "-rabbitmq-1", "rabbitmqctl", "list_queues", "-q",
              "--no-table-headers", "name", "messages")
    return {name: int(count) for name, count in (line.split() for line in out.splitlines() if line)}


def pools():
    text = http("http://localhost:18080/actuator/prometheus")
    return {name: int(float(value)) for name, value in
            re.findall(r'^hikaricp_connections_max\{.*pool="([^"]+)".*\} (\S+)$', text, re.M)}


def backend_setting(name):
    env = json.loads(run("docker", "inspect", BACKEND, "--format", "{{json .Config.Env}}"))
    return next((e.split("=", 1)[1] for e in env if e.startswith(name + "=")), None)


def deploy(args, image, sha=None, pool_size=None):
    """장애 버전만 외부 HTTP 주소가 있는 자기 커밋의 compose.yaml로 띄운다."""
    demo = Path(args.demo_dir).resolve()
    files = ["-f", "compose.yaml"]
    if sha:
        compose = Path(args.raw_dir) / "bad-compose.yaml"
        compose.write_text(run("git", "show", sha + ":compose.yaml", cwd=demo), encoding="utf-8")
        files = ["-f", str(compose)]
    files += ["-f", "compose.isolated.yaml"]
    if pool_size:
        override = Path(args.raw_dir) / "pool-override.yaml"
        override.write_text("services:\n  backend:\n    environment:\n"
                            f'      SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE: "{pool_size}"\n')
        files += ["-f", str(override)]
    run("docker", "tag", "waitflow-demo:" + image, PROJECT + "-backend")
    run("docker", "compose", "--project-directory", ".", "--env-file", str(ROOT / ".env"), *files,
        "--profile", "app", "up", "-d", "--no-build", "--no-deps", "--force-recreate", "--wait",
        "backend", cwd=demo, env={"WAITFLOW_PARTNER_BASE_URL": args.partner_url,
                                  "WAITFLOW_INCIDENT_NOTIFY_WEBHOOK_URL": args.relay_url})


def reset_database():
    label = run("docker", "volume", "inspect", VOLUME, "--format",
                '{{index .Labels "com.docker.compose.project"}}').strip()
    mounts = json.loads(run("docker", "inspect", POSTGRES, "--format", "{{json .Mounts}}"))
    names = [m["Name"] for m in mounts if m["Type"] == "volume"]
    if label != PROJECT or names != [VOLUME]:
        raise Aborted(f"초기화 대상이 분리용 볼륨이 아님: label={label}, mounts={names}")
    compose = ("docker", "compose", "-f", "compose.yaml", "-f", "compose.isolated.yaml")
    run("docker", "stop", BACKEND)
    run(*compose, "rm", "-sf", "postgres")
    run("docker", "volume", "rm", VOLUME)
    run(*compose, "up", "-d", "--no-deps", "--wait", "postgres")
    run("docker", "exec", PROJECT + "-redis-1", "redis-cli", "flushall")


def environment():
    host = json.loads(run("powershell", "-NoProfile", "-Command", (
        "$o=Get-CimInstance Win32_OperatingSystem; $p=Get-CimInstance Win32_Processor;"
        "@{cpu=$p.Name; logicalProcessors=$p.NumberOfLogicalProcessors; cpuLoadPercent=$p.LoadPercentage;"
        "totalMemoryMb=[int]($o.TotalVisibleMemorySize/1024);"
        "freeMemoryMb=[int]($o.FreePhysicalMemory/1024)} | ConvertTo-Json")))
    host["docker"] = run("docker", "info", "--format",
                         "{{.ServerVersion}} cpus={{.NCPU}} memory={{.MemTotal}}").strip()
    names = run("docker", "ps", "--format", "{{.Names}}").split()
    host["runningContainers"] = [name for name in names if name.startswith(PROJECT)]
    host["otherContainers"] = len(names) - len(host["runningContainers"])
    return host


class HostCpu:
    """PC 전체 CPU 사용률. 다른 프로그램이 측정에 끼어들었는지 회차마다 남긴다."""

    def __init__(self):
        self.previous = self.times()

    @staticmethod
    def times():
        idle, kernel, user = (ctypes.c_ulonglong() for _ in range(3))
        ctypes.windll.kernel32.GetSystemTimes(*(ctypes.byref(v) for v in (idle, kernel, user)))
        return idle.value, kernel.value + user.value

    def percent(self):
        current = self.times()
        idle, total = (a - b for a, b in zip(current, self.previous))
        self.previous = current
        return round(100 * (1 - idle / total)) if total else 0

    def sample(self, values, stop):
        self.percent()
        while not stop.wait(15):
            values.append(self.percent())


def wait_for_idle_host():
    cpu = HostCpu()

    def idle():
        cpu.percent()
        time.sleep(30)
        return cpu.percent() < 50

    wait_for(idle, 900, "PC의 CPU 사용률이 30초 평균 50% 아래로 내려가기", 1)


class Watcher:
    """0.2초마다 조회해 장애와 완료된 작업이 처음 보인 시각을 남긴다. 커밋 시각의 상한이다."""

    def __init__(self):
        self.seen, self.first_poll, self.last_poll = {}, None, None
        self.process = subprocess.Popen(
            ["docker", "exec", "-i", "-e", "PGAPPNAME=pool-watch", POSTGRES, "psql", "-U",
             "waitflow", "-d", "waitflow", "-q", "-At"], stdin=subprocess.PIPE,
            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, encoding="utf-8")
        self.process.stdin.write(WATCH + "\\watch i=0.2 c=6000\n")
        self.process.stdin.flush()
        threading.Thread(target=self.read, daemon=True).start()

    def read(self):
        for line in self.process.stdout:
            part = line.rstrip("\n").split("|")
            if len(part) == 6 and part[0] == "T":
                self.first_poll = self.first_poll or part[1]
                self.last_poll = part[1]
                self.seen.setdefault((part[2], int(part[3])), part[1] + "+00:00")

    def alive(self):
        return self.process.poll() is None

    def stop(self):
        sql("select pg_terminate_backend(pid) from pg_stat_activity where application_name='pool-watch'")
        self.process.wait(timeout=30)


def precheck(expected_pools, shas):
    state = {"pools": pools(), "alerts": active_alerts(), "queues": queued(),
             "aiEnabled": backend_setting("WAITFLOW_INCIDENT_AI_ENABLED"),
             "poolSizeOverride": backend_setting("SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE"),
             "deployments": rows("select git_sha, started_at from app_deployments order by id"),
             "incidents": int(sql("select count(*) from incidents"))}
    problems = []
    if state["pools"] != expected_pools:
        problems.append(f"풀 크기 {state['pools']}")
    if state["alerts"] or any(state["queues"].values()) or state["incidents"]:
        problems.append(f"남은 경보·메시지·장애 {state['alerts']} {state['queues']} {state['incidents']}")
    if [d["git_sha"] for d in state["deployments"]] != list(shas):
        problems.append(f"배포 기록 {state['deployments']}")
    if state["aiEnabled"] != "false":
        problems.append("AI가 꺼져 있지 않음")
    return state, problems


def first_exhaustion(text):
    pattern = r"^(\d{4}-\d\d-\d\dT[\d:.]+Z) .*?(\S+ - Connection is not available, request timed out.*)$"
    match = re.search(pattern, text, re.M)
    return (parse(match[1]), match[2]) if match else (None, None)


def slack_messages(since):
    out = subprocess.run(["docker", "logs", "--since", since.isoformat(), RELAY], capture_output=True,
                         text=True, encoding="utf-8", errors="replace")
    messages = []
    for line in (out.stdout + out.stderr).splitlines():
        match = re.match(r"slack (\S+) status=(\d+) (\[[^\]]+\]) (\S+)", line)
        if match:
            messages.append({"at": match[1], "status": int(match[2]), "kind": match[3],
                             "alert": match[4], "bypass": "데이터베이스에 기록하지 못해" in line})
    return messages


def summarize(result, watcher, text, started):
    first, message = first_exhaustion(text)
    result["firstExhaustion"] = {"at": first and first.isoformat(), "message": message}
    result["slack"] = slack_messages(started)
    incidents = rows("select id, alert_name, status, occurrence, started_at, created_at, issue_number,"
                     " changes from incidents order by id")
    tasks = rows("select id, incident_id, type, status, attempts, detail, created_at, finished_at"
                 " from incident_tasks order by id")
    for item in incidents:
        changes = json.loads(item.pop("changes") or "null")
        item["changesStatus"] = changes and changes.get("status")
        item["candidatePrs"] = [p["number"] for p in (changes or {}).get("pullRequests", [])]
        item["firstSeenAt"] = watcher.seen.get(("incident", item["id"]))
    for item in tasks:
        item["firstSeenAt"] = watcher.seen.get(("task", item["id"]))
    result["incidents"], result["tasks"] = incidents, tasks

    def after(value):
        return round((parse(value) - first).total_seconds(), 3) if value and first else None

    target = next((i for i in incidents if i["alert_name"] == "UnhandledException"), None)
    own = {t["type"]: t for t in tasks if target and t["incident_id"] == target["id"]}
    issue, collect = own.get("CREATE_ISSUE"), own.get("COLLECT_CHANGES")
    opened = [m for m in result["slack"] if m["kind"] == "[장애 발생]"
              and m["alert"] == "UnhandledException" and m["status"] == 200]
    result["seconds"] = {
        "recorded": after(target and target["created_at"]),
        "recordedVisible": after(target and target["firstSeenAt"]),
        "slack": after(opened[0]["at"]) if opened else None,
        "issue": after(issue["finished_at"]) if issue and issue["status"] == "DONE"
        and target["issue_number"] else None,
        "issueVisible": after(issue and issue["status"] == "DONE" and issue["firstSeenAt"]),
        "candidates": after(collect["finished_at"]) if collect and collect["status"] == "DONE" else None,
        "candidatesVisible": after(collect and collect["status"] == "DONE" and collect["firstSeenAt"]),
    }
    result["slackOpenedCount"] = len(opened)
    result["slackBypass"] = opened[0]["bypass"] if opened else None
    result["badPrIncluded"] = bool(target and BAD_PR in target["candidatePrs"])
    result["unhandledIncidentCount"] = sum(i["alert_name"] == "UnhandledException" for i in incidents)


def tasks_done():
    return sql("""select count(*) from incident_tasks t join incidents i on i.id = t.incident_id
        where i.alert_name = 'UnhandledException' and t.finished_at is not null
          and t.type in ('CREATE_ISSUE', 'COLLECT_CHANGES')
          and i.id = (select min(id) from incidents where alert_name = 'UnhandledException')""") == "2"


def measure(args, result):
    (base, base_sha, bad, bad_sha), expected = CONDITIONS[args.condition]
    if active_alerts() or sql("select count(*) from incidents where status='OPEN'"
                              " and alert_name <> 'UnhandledException'") != "0":
        log("앞 회차의 경보가 풀리기를 기다림")
        deploy(args, base)
        wait_for(lambda: not active_alerts() and sql(
            "select count(*) from incidents where status='OPEN' and alert_name<>'UnhandledException'")
            == "0", 1200, "앞 회차의 경보 해제", 10)
    wait_for(lambda: not any(queued().values()), 300, "RabbitMQ 큐 비우기")

    wait_for_idle_host()
    log("분리용 DB 볼륨 초기화")
    silence = silence_backend_down()
    try:
        reset_database()
        deploy(args, base)
        time.sleep(20)
        deploy(args, bad, bad_sha, 13 if args.condition == "shared-pool-13" else None)
        started = now()
        time.sleep(75)
        wait_for(lambda: not active_alerts(), 300, "배포 중 경보 해제")
    finally:
        expire_silence(silence)
    wait_for_idle_host()
    startup = re.search(r"Started WaitflowApplication in ([\d.]+) seconds", run("docker", "logs", BACKEND))
    result["startupSeconds"] = startup and float(startup[1])
    sql((ROOT / "load-tests/prepare-incident.sql").read_text(encoding="utf-8"))
    run("docker", "exec", PROJECT + "-redis-1", "redis-cli", "flushall")
    result["environment"] = environment()
    result["before"], problems = precheck(expected, (base_sha, bad_sha))
    if problems:
        raise Aborted("부하 전 검사 실패: " + "; ".join(problems))

    log(f"부하 시작 pools={result['before']['pools']}")
    watcher = Watcher()
    result["hostCpuPercent"], stop = [], threading.Event()
    threading.Thread(target=HostCpu().sample, args=(result["hostCpuPercent"], stop), daemon=True).start()
    result["loadStartedAt"] = now().isoformat()
    name = f"{result['name']}.k6.json"
    output = run("docker", "compose", "-f", "compose.yaml", "-f", "compose.isolated.yaml", "--profile",
                 "load-test", "run", "--rm", "--no-deps", "-T", "-e", "DURATION=" + args.duration, "k6",
                 "run", "--quiet", "--summary-export", "/results/" + name, "/scripts/incident-traffic.js",
                 check=False)
    result["loadEndedAt"] = now().isoformat()
    stop.set()
    (Path(args.raw_dir) / f"{result['name']}.k6.log").write_text(output, encoding="utf-8")
    log("부하 끝, 남은 작업 대기")
    summary_file = RESULTS / name
    summary = json.loads(summary_file.read_text(encoding="utf-8"))
    summary_file.unlink()
    summary.pop("setup_data", None)
    result["k6"] = summary["metrics"]
    try:
        wait_for(tasks_done, 300, "Issue 등록과 후보 수집", 2)
        result["unfinished"] = False
    except Aborted:
        result["unfinished"] = True
    time.sleep(2)
    result["watch"] = {"alive": watcher.alive(), "first": watcher.first_poll, "last": watcher.last_poll}
    watcher.stop()

    logs = subprocess.run(["docker", "logs", BACKEND], capture_output=True, text=True,
                          encoding="utf-8", errors="replace")
    text = logs.stdout + logs.stderr
    (Path(args.raw_dir) / f"{result['name']}.backend.log").write_text(text, encoding="utf-8")
    summarize(result, watcher, text, started)
    finish(result)


def finish(result):
    metrics = result["k6"]
    sent, ok = metrics["reservation_duration"]["count"], metrics["reservation_ok"]["count"]
    result["reservationFailurePercent"] = round(100 * (1 - ok / sent), 2)
    # 조회까지 합친 비율. INCIDENT_LOAD.md의 요청 실패율과 같은 값이다.
    result["requestFailurePercent"] = round(100 * metrics["http_req_failed"]["value"], 2)
    result["consistency"] = rows("""select
        (select count(*) from reservations r join slots s on s.id = r.slot_id
          where s.service_name = 'Incident Load') as reservations,
        (select count(*) from slots where reserved_count > capacity) as overbooked,
        (select count(*) from slots s where reserved_count <> (select count(*) from reservations r
          where r.slot_id = s.id and r.status = 'RESERVED')) as mismatched""")[0]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("condition", choices=CONDITIONS)
    parser.add_argument("run", type=int, help="0은 결과에서 빼는 준비 실행")
    parser.add_argument("--demo-dir", required=True)
    parser.add_argument("--raw-dir", required=True)
    parser.add_argument("--duration", default="6m")
    parser.add_argument("--partner-url", default="http://partner:8080")
    parser.add_argument("--relay-url", default="http://slack-relay:8080/")
    args = parser.parse_args()
    (_, base_sha, _, bad_sha), _ = CONDITIONS[args.condition]
    name = f"{dt.date.today()}_incident-pool_{args.condition}_run-{args.run}"
    target = RESULTS / f"{name}.json"
    if target.exists():
        sys.exit(f"이미 있는 결과를 덮어쓰지 않음: {target.name}")
    result = {"name": name, "condition": args.condition, "run": args.run, "warmup": args.run == 0,
              "duration": args.duration, "baseSha": base_sha, "badSha": bad_sha,
              "startedAt": now().isoformat(), "error": None}
    try:
        measure(args, result)
    except Exception as error:  # 실패한 회차도 이유와 함께 남긴다.
        result["error"] = f"{type(error).__name__}: {error}"
    result["endedAt"] = now().isoformat()
    target.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    log(json.dumps({key: result.get(key) for key in (
        "name", "error", "seconds", "slackBypass", "slackOpenedCount", "badPrIncluded", "unfinished",
        "reservationFailurePercent", "requestFailurePercent", "consistency", "watch", "startupSeconds",
        "hostCpuPercent")}, ensure_ascii=False))
    sys.exit(1 if result["error"] else 0)


if __name__ == "__main__":
    main()

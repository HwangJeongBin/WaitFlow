"""로그인 반복 요청 제한 전후를 같은 k6 조건으로 측정한다.

예: python load-tests/measure-login-limit.py before waitflow-login:before --runs 3

기존 Compose Stack과 볼륨을 쓰지 않는다. 전용 네트워크와 메모리 위의 빈 PostgreSQL을 새로 만들고,
끝나면 이 도구가 만든 Container와 네트워크만 지운다. 비밀번호는 실행할 때마다 새로 만들고 남기지 않는다.
"""
import argparse
import datetime as dt
import json
import os
import re
import secrets
import subprocess
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RESULTS = ROOT / "docs/experiments/results"
NAME = "waitflow-login-measure"
SUBNET = "10.231.79"
SCENARIOS = ["single-account", "spraying", "spoofed-ip", "admin", "burst", "normal"]
ENV = {**os.environ, "WAITFLOW_DEMO_USER_PASSWORD": secrets.token_urlsafe(18),
       "WAITFLOW_ADMIN_PASSWORD": secrets.token_urlsafe(18), "MSYS_NO_PATHCONV": "1"}


def docker(*args, data=None, check=True):
    done = subprocess.run(["docker", *args], env=ENV, input=data, capture_output=True,
                          text=True, encoding="utf-8", errors="replace", timeout=300)
    if check and done.returncode:
        raise RuntimeError(f"docker {args[0]} 실패: {done.stderr[-800:]}")
    return done.stdout


def start(name, ip, image, *options, alias=None):
    docker("run", "-d", "--rm", "--name", f"{NAME}-{name}", "--network", NAME, "--ip", f"{SUBNET}.{ip}",
           "--network-alias", alias or name, *options, image)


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


def start_backend(image):
    start("backend", 3, image,
          "-e", "WAITFLOW_DB_URL=jdbc:postgresql://postgres:5432/waitflow",
          "-e", "WAITFLOW_REDIS_HOST=redis",
          "-e", f"WAITFLOW_TRUSTED_PROXIES={SUBNET.replace('.', '[.]')}[.]2",
          "-e", "WAITFLOW_DEMO_USER_PASSWORD", "-e", "WAITFLOW_ADMIN_PASSWORD")
    wait_for("backend", lambda: docker("exec", f"{NAME}-backend", "wget", "-qO-",
                                       "http://localhost:8080/api/v1/slots"))


def server_statuses():
    """k6가 센 값과 따로, Backend가 스스로 센 401과 429 응답 수."""
    text = docker("exec", f"{NAME}-backend", "wget", "-qO-", "http://localhost:8080/actuator/prometheus")
    totals = {"401": 0, "429": 0}
    for labels, value in re.findall(r"^http_server_requests_seconds_count\{(.*)\} (\S+)$", text, re.M):
        status = re.search(r'status="(\d+)"', labels).group(1)
        if status in totals:
            totals[status] += int(float(value))
    return totals


def measure():
    running = {}
    for index, scenario in enumerate(SCENARIOS):
        running[scenario] = subprocess.Popen(
            ["docker", "run", "--rm", "--name", f"{NAME}-k6-{scenario}", "--network", NAME,
             "--ip", f"{SUBNET}.{101 + index}", "-v", f"{ROOT / 'load-tests'}:/scripts:ro",
             "-e", "WAITFLOW_DEMO_USER_PASSWORD", "-e", f"SCENARIO={scenario}",
             "grafana/k6:0.54.0", "run", "--quiet", "/scripts/login-bruteforce.js"],
            env=ENV, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, encoding="utf-8")
    results = {}
    for scenario, process in running.items():
        output, errors = process.communicate(timeout=180)
        if process.returncode:
            raise RuntimeError(f"{scenario} 실패: {errors[-800:]}")
        results[scenario] = json.loads(output)
    return results


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("label")
    parser.add_argument("image")
    parser.add_argument("--runs", type=int, default=3)
    parser.add_argument("--first-run", type=int, default=1, help="이어서 잴 때 시작할 회차 번호")
    args = parser.parse_args()
    if docker("ps", "-aq", "--filter", f"name=^{NAME}"):
        raise SystemExit(f"{NAME} Container가 이미 있다. 다른 측정이 실행 중인지 먼저 확인한다.")

    try:
        docker("network", "create", "--subnet", f"{SUBNET}.0/24", NAME)
        start("postgres", 4, "postgres:17-alpine", "--tmpfs", "/var/lib/postgresql/data",
              "-e", "POSTGRES_DB=waitflow", "-e", "POSTGRES_USER=waitflow", "-e", "POSTGRES_PASSWORD=waitflow")
        start("redis", 5, "redis:7-alpine")
        wait_for("postgres", lambda: docker("exec", f"{NAME}-postgres", "psql", "-h", "127.0.0.1",
                                            "-U", "waitflow", "-c", "select 1"))
        for number in range(args.first_run, args.first_run + args.runs):
            start_backend(args.image)
            if number == args.first_run:
                start("frontend", 2, "nginx:1.30.6-alpine", "-v",
                      f"{ROOT / 'frontend/nginx.conf'}:/etc/nginx/conf.d/default.conf:ro")
                docker("exec", "-i", f"{NAME}-postgres", "psql", "-U", "waitflow", "-v", "ON_ERROR_STOP=1",
                       data=(ROOT / "load-tests/prepare-spike.sql").read_text(encoding="utf-8"))
            started = dt.datetime.now(dt.timezone.utc)
            scenarios = measure()
            result = {"label": args.label, "run": number, "startedAt": started.isoformat(timespec="seconds"),
                      "imageId": docker("image", "inspect", "-f", "{{.Id}}", args.image).strip(),
                      "scenarios": scenarios, "serverResponses": server_statuses()}
            path = RESULTS / f"{started:%Y-%m-%d}_login-limit_{args.label}_run-{number}.json"
            path.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            print(f"{args.label} {number}회차", result["serverResponses"])
            for name, item in scenarios.items():
                print(f"  {name:15} 시도 {item['attempts']:3} 성공 {item['succeeded']:3} "
                      f"비밀번호 틀림 {item['passwordRejected']:3} 차단 {item['blocked']:3} 기타 {item['other']} "
                      f"p95 {item['durationMs']['p(95)']:.0f}ms", flush=True)
            remove("backend")
    finally:
        remove(*[f"k6-{scenario}" for scenario in SCENARIOS], "frontend", "backend", "redis", "postgres")
        docker("network", "rm", NAME, check=False)


if __name__ == "__main__":
    main()

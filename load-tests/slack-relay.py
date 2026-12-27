"""Slack Webhook 앞에서 요청을 그대로 넘기고 도착 시각만 기록한다. 주소는 출력하지 않는다."""
import json
import os
import urllib.error
import urllib.request
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

TARGET = os.environ["SLACK_WEBHOOK_URL"].strip()


def forward(body):
    request = urllib.request.Request(
        TARGET, data=body, headers={"Content-Type": "application/json"}
    )
    try:
        with urllib.request.urlopen(request, timeout=10) as response:
            return response.status, response.read()
    except urllib.error.HTTPError as error:
        return error.code, error.read()
    except OSError as error:
        return 502, type(error).__name__.encode()


class Handler(BaseHTTPRequestHandler):
    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        status, reply = forward(body)
        at = datetime.now(timezone.utc).isoformat(timespec="milliseconds")
        text = json.loads(body).get("text", "").replace("\n", " | ")
        print(f"slack {at} status={status} {text[:160]}", flush=True)
        self.send_response(status)
        self.send_header("Content-Length", str(len(reply)))
        self.end_headers()
        self.wfile.write(reply)

    def log_message(self, *args):
        pass


ThreadingHTTPServer(("", 8080), Handler).serve_forever()

#!/usr/bin/env python3
"""sleep_plan_server.py: serves plan.json to the Sleep Planner app.

GET /plan.json   (Authorization: Bearer <token>) -> current plan.
                 Rebuilt by sleep_plan_export.py if older than MAX_AGE_S,
                 or always with ?fresh=1 (rate-limited to once a minute).
GET /health      -> "ok" (no auth)

Token lives in ~/.hermes/sleep-plan/token (created on first start, 0600).
Bind address/port via SLEEP_PLAN_BIND / SLEEP_PLAN_PORT (default 0.0.0.0:8010).
"""
import hmac
import json
import os
import secrets
import subprocess
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

HERE = os.path.dirname(os.path.abspath(__file__))
EXPORTER = os.path.join(HERE, "sleep_plan_export.py")
DIR = os.path.expanduser("~/.hermes/sleep-plan")
PLAN = os.path.join(DIR, "plan.json")
TOKEN_FILE = os.path.join(DIR, "token")
MAX_AGE_S = 10 * 60
FRESH_MIN_S = 60
BIND = os.environ.get("SLEEP_PLAN_BIND", "0.0.0.0")
PORT = int(os.environ.get("SLEEP_PLAN_PORT", "8010"))

_lock = threading.Lock()
_last_build = [0.0]


def load_token():
    os.makedirs(DIR, mode=0o700, exist_ok=True)
    if not os.path.exists(TOKEN_FILE):
        with open(TOKEN_FILE, "w") as f:
            f.write(secrets.token_urlsafe(24))
        os.chmod(TOKEN_FILE, 0o600)
    with open(TOKEN_FILE) as f:
        return f.read().strip()


def age_s():
    try:
        return time.time() - os.path.getmtime(PLAN)
    except OSError:
        return 1e9


def plan_settings():
    try:
        with open(PLAN) as f:
            j = json.load(f)
        return j.get("wake_lead_min"), j.get("lead_overrides") or {}, j.get("day_alarms") or {}
    except Exception:
        return None, None, None


def parse_overrides(text, lo=15, hi=240):
    out = {}
    for part in (text or "").split(","):
        try:
            d, m = part.split(":")
            time.strptime(d, "%Y-%m-%d")
            out[d] = max(lo, min(hi, int(m)))
        except ValueError:
            continue
    return out


def rebuild(force, lead, overrides, alarms):
    with _lock:
        cur_lead, cur_over, cur_alarms = plan_settings()
        changed = (lead is not None and cur_lead != lead) or cur_over != overrides or cur_alarms != alarms
        if not changed:
            if not force and age_s() < MAX_AGE_S:
                return None
            if force and time.time() - _last_build[0] < FRESH_MIN_S:
                return None
        _last_build[0] = time.time()
        cmd = [sys.executable, EXPORTER] + (["--wake-lead", str(lead)] if lead else [])
        if overrides:
            cmd += ["--lead-overrides", ",".join(f"{d}:{m}" for d, m in sorted(overrides.items()))]
        if alarms:
            cmd += ["--day-alarms", ",".join(f"{d}:{m}" for d, m in sorted(alarms.items()))]
        r = subprocess.run(cmd, capture_output=True, text=True, timeout=600)
        return None if r.returncode == 0 else (r.stderr or r.stdout)[-400:]


class H(BaseHTTPRequestHandler):
    server_version = "sleep-plan/1"

    def log_message(self, fmt, *args):
        sys.stderr.write("%s %s\n" % (self.address_string(), fmt % args))

    def send(self, code, body, ctype="text/plain"):
        b = body.encode() if isinstance(body, str) else body
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(b)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        self.wfile.write(b)

    def do_GET(self):
        u = urlparse(self.path)
        if u.path == "/health":
            return self.send(200, "ok")
        if u.path != "/plan.json":
            return self.send(404, "not found")
        auth = self.headers.get("Authorization", "")
        if not hmac.compare_digest(auth.encode(), f"Bearer {TOKEN}".encode()):
            return self.send(401, "unauthorized")
        q = parse_qs(u.query)
        fresh = q.get("fresh") == ["1"]
        try:
            lead = max(15, min(240, int(q.get("wake_lead", [""])[0])))
        except ValueError:
            lead = None
        overrides = parse_overrides(q.get("lead_over", [""])[0])
        alarms = parse_overrides(q.get("day_alarms", [""])[0], 0, 1439)
        err = rebuild(fresh, lead, overrides, alarms)
        if not os.path.exists(PLAN):
            return self.send(503, "plan not built: " + (err or "unknown"))
        with open(PLAN, "rb") as f:
            data = f.read()
        self.send(200, data, "application/json")


if __name__ == "__main__":
    TOKEN = load_token()
    srv = ThreadingHTTPServer((BIND, PORT), H)
    print(f"sleep-plan serving on {BIND}:{PORT}", file=sys.stderr)
    srv.serve_forever()

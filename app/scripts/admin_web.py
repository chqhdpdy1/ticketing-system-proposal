"""Loopback-only deployment console for the WSL account that owns the sites."""
import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import fcntl
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import re
import secrets
import socket
import socketserver
import threading
import time

import site_manager as manager
from site_health import inspect_site


WEB = Path(__file__).with_name("console")
SOCKET = manager.STATE / "console.sock"
ASSETS = {"/": ("index.html", "text/html"), "/console.css": ("console.css", "text/css"),
          "/console.js": ("console.js", "text/javascript")}
CREATE_FIELDS = {"name", "slug", "template", "password", "port", "context", "bind", "url"}


def timestamp():
    return datetime.now(timezone.utc).isoformat()


class Sessions:
    """Only the owner-only Unix socket can mint a short-lived launch code."""

    def __init__(self):
        self.lock = threading.Lock()
        self.grants = {}
        self.sessions = {}

    def grant(self):
        with self.lock:
            now = time.monotonic()
            self.grants = {key: expiry for key, expiry in self.grants.items() if expiry > now}
            self.sessions = {key: expiry for key, expiry in self.sessions.items() if expiry > now}
            ticket = secrets.token_urlsafe(32)
            self.grants[ticket] = now + 90
            return ticket

    def exchange(self, ticket):
        with self.lock:
            if self.grants.pop(ticket, 0) <= time.monotonic():
                return None
            token = secrets.token_urlsafe(32)
            self.sessions[token] = time.monotonic() + 8 * 3600
            return token

    def valid(self, token):
        with self.lock:
            return self.sessions.get(token, 0) > time.monotonic()

    def logout(self, token):
        with self.lock:
            self.sessions.pop(token, None)


class Console:
    def __init__(self):
        self.sessions = Sessions()
        self.lock = threading.Lock()
        self.jobs = {}
        self.pending = {}
        self.operations = ThreadPoolExecutor(max_workers=3)
        self.probes = ThreadPoolExecutor(max_workers=4)

    def close(self):
        self.operations.shutdown()
        self.probes.shutdown()

    def overview(self):
        # The manager replaces the registry atomically. Slow Docker operations must
        # never prevent loading the dashboards of the remaining hosts.
        sites = manager.read_registry()
        with self.lock:
            return {"sites": [dict(manager.public_info(site), job=self.jobs.get(site["slug"]))
                              for site in sites.values()],
                    "demo": self.jobs.get("cinema") if "cinema" not in sites else None}

    def health(self, slug):
        site = manager.read_registry().get(slug)
        if not site:
            raise manager.ManagerError("등록된 사이트를 찾을 수 없습니다.")
        with self.lock:
            task = self.pending.get(slug)
            if not task or task.done():
                task = self.probes.submit(inspect_site, manager.public_info(site))
                self.pending[slug] = task
        return task.result(timeout=20)

    def action(self, request):
        if not isinstance(request, dict) or not all(isinstance(x, str) for x in request.values()):
            raise manager.ManagerError("입력 형식을 확인하세요.")
        action, slug = request.get("action"), request.get("slug")
        if action == "create":
            if set(request) - CREATE_FIELDS - {"action"}:
                raise manager.ManagerError("지원하지 않는 입력 항목입니다.")
            site = manager.register(request)
            slug = site["slug"]
            action = "start"
        elif action == "demo" and set(request) == {"action"}:
            slug = "cinema"
        elif (action not in ("stop", "start", "update") or set(request) != {"slug", "action"}
              or slug not in manager.read_registry()):
            raise manager.ManagerError("등록된 사이트와 작업을 확인하세요.")
        with self.lock:
            if self.jobs.get(slug, {}).get("status") == "running":
                if action == "demo":
                    return {"slug": slug}
                raise manager.ManagerError("이 사이트의 이전 작업이 진행 중입니다.")
            self.jobs[slug] = {"action": action, "status": "running", "at": timestamp()}
            self.operations.submit(self._run, action, slug)
        return {"slug": slug}

    def _run(self, action, slug):
        try:
            manager.execute({"action": action, "slug": slug})
            status = "done"
            message = {"stop": "사이트가 중지되었습니다.", "update": "선택한 사이트에 최신 버전을 반영했습니다."}.get(action, "사이트가 준비되었습니다.")
        except Exception:
            # Do not send command output, credentials, host paths or tracebacks to a browser.
            status = "error"
            message = "작업을 완료하지 못했습니다. Docker 연결과 포트, 각 서비스 상태를 확인한 뒤 다시 시도하세요."
        with self.lock:
            self.jobs[slug] = {"action": action, "status": status, "message": message, "at": timestamp()}


class WebHandler(BaseHTTPRequestHandler):
    # Neither launch codes nor payloads are logged.
    def log_message(self, format, *args):
        pass

    def setup(self):
        super().setup()
        self.connection.settimeout(12)

    def respond(self, status, payload, mime="application/json"):
        body = payload if isinstance(payload, bytes) else json.dumps(payload, ensure_ascii=False).encode()
        self.send_response(status)
        self.send_header("Content-Type", mime + "; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("Content-Security-Policy", "default-src 'self'; object-src 'none'; frame-ancestors 'none'; "
                         "base-uri 'none'; form-action 'none'")
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        self.route(False)

    def do_POST(self):
        self.route(True)

    def route(self, post):
        try:
            self.dispatch(post)
        except manager.DockerError:
            self.respond(503, {"error": "Docker에 연결할 수 없습니다. 호스트 설정을 확인하세요."})
        except manager.ManagerError as exc:
            self.respond(400, {"error": str(exc)})
        except (ValueError, TypeError):
            self.respond(400, {"error": "입력한 값과 포트 번호를 확인하세요."})
        except (BrokenPipeError, ConnectionResetError):
            pass
        except Exception:
            self.respond(503, {"error": "관리 서비스가 응답하지 않습니다. 잠시 후 다시 확인하세요."})

    def dispatch(self, post):
        host = f"127.0.0.1:{self.server.server_port}"
        origin = self.headers.get("Origin")
        if (self.headers.get("Host") != host or ((post or origin) and origin != "http://" + host)
                or self.headers.get("Sec-Fetch-Site") == "cross-site" and self.path.startswith("/api/")):
            return self.respond(403, {"error": "이 PC의 관리 화면에서만 요청할 수 있습니다."})
        if not post and self.path in ASSETS:
            file, mime = ASSETS[self.path]
            return self.respond(200, (WEB / file).read_bytes(), mime)

        console = self.server.console
        sessions = console.sessions
        auth = self.headers.get("Authorization", "")
        token = auth[7:] if auth.startswith("Bearer ") else ""
        exchange = post and self.path == "/api/session"
        if not exchange and not sessions.valid(token):
            return self.respond(401, {"error": "관리자로 실행.cmd를 다시 열어 주세요."})
        if post:
            length = int(self.headers.get("Content-Length", "0"))
            if (not 0 < length <= 8192 or self.headers.get("Transfer-Encoding")
                    or self.headers.get_content_type() != "application/json"):
                return self.respond(400, {"error": "요청 형식을 확인하세요."})
            data = json.loads(self.rfile.read(length))
            if exchange:
                key = sessions.exchange(token)
                return self.respond(200, {"token": key}) if key else self.respond(401, {"error": "접속 코드가 만료되었습니다."})
            if self.path == "/api/logout":
                sessions.logout(token)
                return self.respond(200, {})
            if self.path == "/api/action":
                return self.respond(202, console.action(data))
        elif self.path == "/api/sites":
            return self.respond(200, console.overview())
        elif match := re.fullmatch(r"/api/health/([a-z0-9-]{1,63})", self.path):
            return self.respond(200, console.health(match.group(1)))
        self.respond(404, {"error": "지원하지 않는 요청입니다."})


class LocalLauncher(socketserver.StreamRequestHandler):
    """IPC behind the WSL user's directory permissions. No HTTP login endpoint can issue grants."""

    def handle(self):
        self.request.settimeout(3)
        command = self.rfile.readline(32).strip()
        http = self.server.http
        if command == b"shutdown":
            self.wfile.write(b'{"stopping":true}\n')
            http.shutdown()
            return
        if command not in (b"open", b"open-demo"):
            return
        if command == b"open-demo" and "cinema" not in manager.read_registry():
            http.console.action({"action": "demo"})
        ticket = http.console.sessions.grant()
        url = f"http://127.0.0.1:{http.server_port}/#{ticket}"
        self.wfile.write((json.dumps({"url": url}) + "\n").encode())


def serve(port):
    manager.STATE.mkdir(parents=True, exist_ok=True, mode=0o700)
    with (manager.STATE / "console.lock").open("a") as lease:
        try:
            fcntl.flock(lease, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return
        try:
            http = ThreadingHTTPServer(("127.0.0.1", port), WebHandler)
        except OSError:
            http = ThreadingHTTPServer(("127.0.0.1", 0), WebHandler)
        with http:
            SOCKET.unlink(missing_ok=True)
            with socketserver.UnixStreamServer(str(SOCKET), LocalLauncher) as local:
                local.http = http
                http.console = Console()
                threading.Thread(target=local.serve_forever, daemon=True).start()
                try:
                    http.serve_forever()
                finally:
                    local.shutdown()
                    SOCKET.unlink(missing_ok=True)
                    http.console.close()


def local_request(command):
    deadline = time.monotonic() + (1 if command == "shutdown" else 12)
    while True:
        try:
            with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as stream:
                stream.settimeout(5)
                stream.connect(str(SOCKET))
                stream.sendall(command.encode() + b"\n")
                return json.loads(stream.makefile("rb").readline(4096))
        except (FileNotFoundError, ConnectionRefusedError):
            if time.monotonic() >= deadline:
                raise SystemExit("관리 서버에 연결할 수 없습니다. WSL Ubuntu 실행 상태를 확인하세요.")
            time.sleep(0.15)


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["serve", "open", "shutdown"])
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--no-demo", action="store_true")
    args = parser.parse_args()
    if args.command == "serve":
        serve(args.port)
    else:
        operation = "open-demo" if args.command == "open" and not args.no_demo else args.command
        print(json.dumps(local_request(operation)))

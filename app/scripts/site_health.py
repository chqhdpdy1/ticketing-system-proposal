"""Read-only checks on a registered site's Docker host, including remote contexts."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import http.client
import json
import re
import subprocess
import time

from site_manager import project


# Ask Docker only for fields used here. Full inspect data includes secrets and health logs.
# Before the first health check, Docker omits Health entirely. Dot lookup on
# that missing key would discard the DB and Redis results for the whole host.
INSPECT = ('{{index .Config.Labels "com.docker.compose.service"}}|{{.Id}}|{{.State.Status}}|'
           '{{.State.Running}}|{{.State.StartedAt}}|{{with (index .State "Health")}}{{.Status}}{{end}}')
SERVICES = ("app", "db", "redis")
SQL = """SELECT 1, split_part(current_setting('server_version'), ' ', 1),
    (SELECT count(*) FROM pg_stat_activity WHERE backend_type='client backend' AND pid <> pg_backend_pid()),
    current_setting('max_connections')::int, pg_database_size(current_database())"""


def _docker(context, deadline, *args, input_text=None):
    remaining = deadline - time.monotonic()
    if remaining <= 0:
        raise subprocess.TimeoutExpired("docker", 0)
    return subprocess.run(["docker", "--context", context, *args], check=True, input=input_text,
                          stdin=None if input_text else subprocess.DEVNULL,
                          stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                          text=True, encoding="utf-8", timeout=remaining).stdout.strip()


def _status(state, detail, running=False, started=None, latency=None, **metrics):
    return dict(state=state, detail=detail, running=running, startedAt=started, latencyMs=latency, **metrics)


def _check(service, site, command, container):
    cid, status, running, started, health = container
    running = running == "true"
    if started.startswith("0001-"):
        started = None
    if status in ("created", "restarting"):
        return _status("starting", "컨테이너 시작 대기 중", running, started)
    if status != "running" or not running:
        detail = "컨테이너 일시 정지" if status == "paused" else "컨테이너 중지"
        return _status("stopped", detail, running, started)

    begin = time.monotonic()
    metrics = {}
    try:
        if service == "app":
            reply = json.loads(command("exec", cid, "curl", "-fs", "--max-time", "2",
                                       "--noproxy", "*", "http://127.0.0.1:8080/api/ready"))
            if not isinstance(reply, dict) or reply.get("ready") is not True:
                raise ValueError()
            if reply.get("slug") != site["slug"]:
                return _status("unhealthy", "등록한 사이트와 서버 식별자 불일치", True, started)
            detail = "서버 응답 및 DB 연결 정상"
        elif service == "db":
            fields = command("exec", "--env", "PGCONNECT_TIMEOUT=2", "--env",
                             "PGOPTIONS=-cstatement_timeout=2000 -cdefault_transaction_read_only=on",
                             cid, "psql", "-XwAt", "-U", "ticketing", "-d", "ticketing", "-c", SQL)
            result, version, connections, capacity, size = fields.split("|")
            if result != "1" or not re.fullmatch(r"\d+(?:\.\d+)*", version):
                raise ValueError()
            metrics = dict(version=version, connections=int(connections), maxConnections=int(capacity),
                           sizeBytes=int(size))
            detail = "SELECT 1 응답 정상"
        else:
            # Batch read-only requests in one connection. A limited Redis ACL can
            # deny either statistic while PING still confirms service availability.
            lines = command("exec", "-i", cid, "redis-cli", "--raw",
                            input_text="PING\nINFO memory\nDBSIZE\n").splitlines()
            if not lines or lines[0] != "PONG":
                raise ValueError()
            for line in lines[1:]:
                if re.fullmatch(r"used_memory:[0-9]{1,20}", line):
                    metrics["memoryBytes"] = int(line.split(":")[1])
            if re.fullmatch(r"[0-9]{1,20}", lines[-1]):
                metrics["keys"] = int(lines[-1])
            detail = "PING 응답 정상"
    except (OSError, subprocess.TimeoutExpired):
        return _status("unknown", "상태 확인 시간 초과 또는 Docker 연결 실패", True, started)
    except (ValueError, subprocess.CalledProcessError):
        if health == "starting":
            return _status("starting", "서비스 시작 중", True, started)
        failure = {"app": "서버 또는 DB 연결 확인 실패", "db": "SQL 응답 확인 실패", "redis": "PING 응답 확인 실패"}
        return _status("unhealthy", failure[service], True, started)
    latency = round((time.monotonic() - begin) * 1000)
    return _status("healthy", detail, True, started, latency, **metrics)


def visitor_address(site, app_state, deadline):
    """Check only the exact local endpoint. Never follow redirects or contact external URLs."""
    port = site.get("port")
    if (site["context"] != "default" or site.get("bind") != "127.0.0.1" or not isinstance(port, int)
            or site.get("url") != f"http://127.0.0.1:{port}"):
        return "자동 확인 불가 · 사이트 열기로 확인"
    remaining = deadline - time.monotonic()
    if app_state != "healthy" or remaining <= 0:
        return "서버 미준비 또는 점검 시간 초과 · 확인 불가"
    connection = http.client.HTTPConnection("127.0.0.1", port, timeout=min(2, remaining))
    try:
        connection.request("GET", "/api/ready")
        response = connection.getresponse()
        data = json.loads(response.read(4096)) if response.status == 200 else None
        if isinstance(data, dict) and data.get("ready") is True and data.get("slug") == site["slug"]:
            return "로컬 서버 응답 확인 · 외부 접근 및 게시 여부 미확인"
    except (OSError, http.client.HTTPException, ValueError):
        pass
    finally:
        connection.close()
    return "로컬 주소 응답 확인 실패"


def inspect_site(site):
    """Return a JSON-ready snapshot. All checks share one deadline per site."""
    context = site["context"]
    deadline = time.monotonic() + (5 if context == "default" else 9)

    def command(*args, **kwargs):
        return _docker(context, deadline, *args, **kwargs)

    services = {}
    try:
        ids = command("ps", "-aq", "--no-trunc", "--filter",
                      "label=com.docker.compose.project=" + project(site["slug"])).split()
        containers = {}
        if ids:
            for row in command("container", "inspect", "--format", INSPECT, *ids).splitlines():
                name, cid, status, running, started, health = row.split("|")
                if name in SERVICES and cid in ids:
                    containers.setdefault(name, []).append((cid, status, running, started, health))
        with ThreadPoolExecutor(max_workers=len(SERVICES)) as pool:
            checks = {}
            for name in SERVICES:
                matches = containers.get(name, [])
                if not matches:
                    services[name] = _status("missing", "설치된 컨테이너 없음")
                elif len(matches) > 1:
                    services[name] = _status("unknown", "컨테이너 교체 중 또는 중복 감지")
                else:
                    checks[name] = pool.submit(_check, name, site, command, matches[0])
            for name, check in checks.items():
                services[name] = check.result()
    except (OSError, subprocess.SubprocessError, ValueError):
        services = {name: _status("unknown", "Docker 호스트 상태 확인 실패") for name in SERVICES}

    for metric in ("version", "connections", "maxConnections", "sizeBytes"):
        services["db"].setdefault(metric, None)
    for metric in ("memoryBytes", "keys"):
        services["redis"].setdefault(metric, None)
    services["visitorAddress"] = visitor_address(site, services["app"]["state"], deadline)
    services["checkedAt"] = datetime.now(timezone.utc).isoformat(timespec="seconds")
    return services

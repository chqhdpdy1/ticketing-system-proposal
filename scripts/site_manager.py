"""Per-site deployment manager. Run on Linux or in WSL, with Docker Compose v2."""
import argparse
import contextlib
import fcntl
import getpass
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import re
import secrets
import socket
import subprocess
import sys
import tempfile
import time
from urllib.parse import urlsplit


ROOT = Path(__file__).resolve().parents[1]
STATE = Path(os.environ.get("XDG_STATE_HOME") or Path.home() / ".local/state") / "ticketing-tool"
IMAGE = "ticketing-site:local"
DEFAULT_CONTEXT = "default"
RESERVED = {"admin", "platform", "api", "assets", "login", "logout"}


class ManagerError(Exception):
    pass


@contextlib.contextmanager
def lock(filename):
    STATE.mkdir(mode=0o700, parents=True, exist_ok=True)
    with (STATE / filename).open("a") as handle:
        fcntl.flock(handle, fcntl.LOCK_EX)
        yield


def read_registry():
    path = STATE / "sites.json"
    if not path.exists():
        return {}
    with path.open(encoding="utf-8") as handle:
        return json.load(handle)


def save_registry(sites):
    with tempfile.NamedTemporaryFile(mode="w", dir=STATE, encoding="utf-8", delete=False) as handle:
        try:
            json.dump(sites, handle, ensure_ascii=False, indent=2)
            handle.flush()
            os.fsync(handle.fileno())
            os.replace(handle.name, STATE / "sites.json")
        finally:
            Path(handle.name).unlink(missing_ok=True)


def docker(context, args, env=None, check=True):
    run = subprocess.run(["docker", "--context", context, *args], cwd=ROOT,
                         env=env, stdin=subprocess.DEVNULL, capture_output=True,
                         text=True, encoding="utf-8", errors="replace")
    if check and run.returncode:
        message = (run.stderr.strip() or run.stdout.strip() or "Docker 명령에 실패했습니다.")[-2500:]
        for key in ("SITE_ADMIN_PASSWORD", "SITE_DB_PASSWORD"):
            if env and env.get(key):
                message = message.replace(env[key], "***")
        raise ManagerError(message)
    return run


def project(slug):
    return "ticketing-site-" + slug


def public_info(site):
    return {key: site[key] for key in ("slug", "name", "template", "context", "port", "url", "bind")}


def validate(request, demo):
    slug, name = request.get("slug", ""), request.get("name", "").strip()
    if not re.fullmatch(r"[a-z0-9]+(?:-[a-z0-9]+)*", slug) or len(slug) > 63 or slug in RESERVED:
        raise ManagerError("식별자는 소문자·숫자와 중간 하이픈으로 1~63자까지 입력하세요.")
    if slug == "cinema" and not demo:
        raise ManagerError("cinema는 기본 시연용 식별자입니다.")
    if not name or len(name) > 80 or any(ord(c) < 32 for c in name):
        raise ManagerError("사이트 이름을 1~80자로 입력하세요.")
    if request.get("template") not in ("goods", "cinema"):
        raise ManagerError("지원하는 템플릿은 cinema와 goods입니다.")
    password = request.get("password", "")
    if not demo and (not password.strip() or len(password) < 8 or len(password.encode("utf-8")) > 72 or any(ord(c) < 32 for c in password)):
        raise ManagerError("사이트 관리자 비밀번호는 8자 이상, UTF-8 72바이트 이하로 입력하세요.")
    context = request.get("context") or DEFAULT_CONTEXT
    if not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}", context):
        raise ManagerError("WSL에 설정된 Docker context 이름을 입력하세요.")
    address = request.get("bind") or "127.0.0.1"
    try:
        ipaddress.IPv4Address(address)
    except ValueError as error:
        raise ManagerError("공개 포트를 연결할 서버의 IPv4 주소를 입력하세요.") from error
    raw_url = (request.get("url") or "").strip().rstrip("/")
    if raw_url:
        parts = urlsplit(raw_url)
        if (parts.scheme not in ("http", "https") or not parts.hostname or parts.path or parts.query
                or parts.fragment or parts.username or parts.password or any(c.isspace() for c in raw_url)):
            raise ManagerError("공개 주소는 경로 없이 http 또는 https 주소를 입력하세요.")
        _ = parts.port
    if (context != DEFAULT_CONTEXT or address != "127.0.0.1") and not raw_url:
        raise ManagerError("원격 서버 또는 외부 바인딩에는 방문자가 사용할 공개 주소가 필요합니다.")
    return slug, name, context, address, raw_url


def choose_port(context, slug, sites, requested):
    # Include stopped registered sites and live ports on the selected Docker host.
    used = {entry["port"] for entry in sites.values() if entry["context"] == context}
    rows = docker(context, ["ps", "--format", '{{.Label "com.docker.compose.project"}}|{{.Ports}}']).stdout
    existing = set()
    for row in rows.splitlines():
        owner, _, ports = row.partition("|")
        bound = {int(value) for value in re.findall(r":(\d+)->", ports)}
        if owner == project(slug):
            existing.update(bound)
        else:
            used.update(bound)
    candidates = [int(requested)] if requested else range(8080, 65536)
    for port in candidates:
        if not 1 <= port <= 65535 or port in used:
            continue
        if context == DEFAULT_CONTEXT and port not in existing:
            with socket.socket() as probe:
                try:
                    probe.bind(("127.0.0.1", port))
                except OSError:
                    continue
        return port
    raise ManagerError("해당 호스트에서 사용할 수 있는 포트를 선택하세요.")


def register(request, demo=False):
    slug, name, context, address, url = validate(request, demo)
    with lock("registry.lock"):
        sites = read_registry()
        if slug in sites:
            if demo:
                return sites[slug]
            raise ManagerError("이미 등록된 식별자입니다. 기존 사이트의 시작 버튼을 사용하세요.")
        if not demo:
            owner = "label=com.docker.compose.project=" + project(slug)
            for args in (["ps", "-aq"], ["volume", "ls", "-q"], ["network", "ls", "-q"]):
                if docker(context, [*args, "--filter", owner]).stdout.strip():
                    raise ManagerError("이 호스트에 같은 이름의 독립 배포가 이미 존재합니다. 다른 식별자를 선택하세요.")
        port = choose_port(context, slug, sites, request.get("port"))
        site = dict(slug=slug, name=name, template=request["template"], context=context, bind=address,
                    port=port, url=url or f"http://127.0.0.1:{port}", demo=demo,
                    admin_password=request["password"],
                    db_password="ticketing-demo-local" if demo else secrets.token_urlsafe(32))
        if any(entry["url"] == site["url"] for entry in sites.values()):
            raise ManagerError("이미 등록된 공개 주소입니다.")
        sites[slug] = site
        save_registry(sites)
        return site


def lookup(slug):
    with lock("registry.lock"):
        site = read_registry().get(slug)
    if not site:
        raise ManagerError("등록된 사이트가 없습니다. 관리자에서 사이트를 먼저 만드세요.")
    return site


def source_digest():
    files = [ROOT / p for p in ("Dockerfile", ".dockerignore", "build.gradle", "settings.gradle",
                                "frontend/index.html", "frontend/package.json", "frontend/package-lock.json")]
    for directory in ("src", "frontend/src"):
        files.extend(entry for entry in (ROOT / directory).rglob("*") if entry.is_file())
    digest = hashlib.sha256()
    for entry in sorted(files):
        digest.update(entry.relative_to(ROOT).as_posix().encode() + b"\0")
        digest.update(hashlib.sha256(entry.read_bytes()).digest())
    return digest.hexdigest()


def ensure_image(site):
    context = site["context"]
    with lock("image-" + context + ".lock"):
        version = source_digest()
        label = "org.ticketing.source"
        inspect = docker(context, ["image", "inspect", "--format", '{{index .Config.Labels "' + label + '"}}', IMAGE], check=False)
        if inspect.returncode or inspect.stdout.strip() != version:
            compose(site, ["build", "app"], source_hash=version)


def compose(site, args, source_hash=None):
    env = os.environ.copy()
    env.update(SITE_IMAGE=IMAGE, SITE_SLUG=site["slug"], SITE_NAME=site["name"],
               SITE_TEMPLATE=site["template"], SITE_DEMO=str(site["demo"]).lower(), SITE_PORT=str(site["port"]),
               SITE_BIND=site["bind"], SITE_ADMIN_PASSWORD=site.get("admin_password", ""), SITE_DB_PASSWORD=site["db_password"])
    if source_hash:
        env["SITE_SOURCE_HASH"] = source_hash
    return docker(site["context"], ["compose", "-f", "compose.site.yaml", "-p", project(site["slug"]), *args], env)


def start(site):
    with lock("run-" + site["slug"] + ".lock"):
        site = lookup(site["slug"])
        ensure_image(site)
        up = ["up", "-d", "--no-build", "--wait", "--wait-timeout", "180"]
        compose(site, up)
        if not site["demo"] and "admin_password" in site:
            # Flyway has saved the hash. Drop the bootstrap secret from both the
            # registry and the long-lived container, including on a later retry.
            with lock("registry.lock"):
                sites = read_registry()
                site = sites[site["slug"]]
                site.pop("admin_password", None)
                save_registry(sites)
            compose(site, up)
        result = compose(site, ["exec", "-T", "app", "curl", "-fsS", "http://127.0.0.1:8080/api/ready"])
        ready = json.loads(result.stdout)
        if ready.get("ready") is not True or ready.get("slug") != site["slug"]:
            raise ManagerError("서버가 보고한 사이트 식별자가 등록 정보와 일치하지 않습니다.")
    return public_info(site)


def keep_local_engine_alive():
    """WSL shuts down after its last Windows client exits. Hold one client for active local apps."""
    STATE.mkdir(mode=0o700, parents=True, exist_ok=True)
    with (STATE / "wsl-keeper.lock").open("a") as handle:
        try:
            fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return
        while True:
            running = docker(DEFAULT_CONTEXT, ["ps", "--filter", "label=com.docker.compose.service=app",
                                               "--format", '{{.Label "com.docker.compose.project"}}'])
            if not any(line.startswith("ticketing-site-") for line in running.stdout.splitlines()):
                return
            time.sleep(5)


def execute(request):
    action = request.get("action")
    if action == "list":
        with lock("registry.lock"):
            return [public_info(site) for site in read_registry().values()]
    if action == "demo":
        return start(register({"slug": "cinema", "name": "스텔라 시네마", "template": "cinema", "password": "admin"}, demo=True))
    if action == "create":
        site = register(request)
        # Keep credentials and port on partial failure so Start can safely retry.
        return start(site)
    if action not in ("start", "stop", "status", "address"):
        raise ManagerError("알 수 없는 작업입니다.")
    site = lookup(request["slug"])
    if action == "start":
        return start(site)
    if action == "stop":
        with lock("run-" + site["slug"] + ".lock"):
            compose(site, ["stop"])
    if action == "status":
        run = docker(site["context"], ["ps", "-a", "--filter", "label=com.docker.compose.project=" + project(site["slug"]),
                                        "--filter", "label=com.docker.compose.service=app", "--format", "{{.Status}}"])
        return {**public_info(site), "status": run.stdout.strip() or "생성 대기"}
    return public_info(site)


def main():
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    for action in ("demo", "list", "ui", "wsl-keepalive"):
        commands.add_parser(action)
    for action in ("address", "status", "start", "stop"):
        commands.add_parser(action).add_argument("slug")
    create = commands.add_parser("create")
    create.add_argument("slug")
    create.add_argument("--name", required=True)
    create.add_argument("--template", required=True, choices=("cinema", "goods"))
    create.add_argument("--port", type=int)
    create.add_argument("--context", default=DEFAULT_CONTEXT)
    create.add_argument("--bind", default="127.0.0.1")
    create.add_argument("--url")
    request = vars(parser.parse_args())
    if request["action"] == "wsl-keepalive":
        keep_local_engine_alive()
        return
    if request["action"] == "ui":
        request = json.load(sys.stdin)
    elif request["action"] == "create":
        request["password"] = getpass.getpass("사이트 admin 초기 비밀번호: ")
    result = execute(request)
    print(json.dumps(result, ensure_ascii=False))


if __name__ == "__main__":
    try:
        main()
    except (ManagerError, OSError, ValueError, KeyError) as error:
        sys.exit(str(error))

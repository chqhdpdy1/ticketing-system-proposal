"""Local web console acceptance test. Run python -B test/admin_dashboard_flow.py.

Requires Python Playwright and Chrome on Windows (Chromium on Linux), with
Docker Compose in WSL Ubuntu or Linux. Uses its own registry, image and site.
"""
from contextlib import contextmanager
import json
import os
from pathlib import Path
import re
import subprocess
from urllib.parse import urlsplit
from uuid import uuid4

from playwright.sync_api import expect, sync_playwright
from independent_sites import Browser


ROOT = Path(__file__).resolve().parents[1]
WSL = ["wsl.exe", "-d", "Ubuntu", "-u", "root", "--"] if os.name == "nt" else []
DOCKER = WSL + ["docker", "--context", "default"]


def docker(*args):
    return subprocess.check_output([*DOCKER, *args], cwd=ROOT, text=True, encoding="utf-8").strip()


def resources(slug, kind, service=None):
    filters = ["--filter", "label=com.docker.compose.project=ticketing-site-" + slug]
    if service:
        filters.extend(["--filter", "label=com.docker.compose.service=" + service])
    return docker(kind, "ls", "-aq" if kind == "container" else "-q", *filters).split()


@contextmanager
def private_state():
    # The WSL process owns the temporary Linux directory until stdin closes.
    keeper = """import sys, tempfile
with tempfile.TemporaryDirectory(prefix='ticketing-dashboard-', dir='/tmp') as state:
    print(state, flush=True)
    sys.stdin.read()
"""
    with subprocess.Popen([*WSL, "python3", "-c", keeper], cwd=ROOT, stdin=subprocess.PIPE,
                          stdout=subprocess.PIPE, text=True, encoding="utf-8") as child:
        state = child.stdout.readline().strip()
        if not re.fullmatch(r"/tmp/ticketing-dashboard-[a-z0-9_]+", state):
            raise RuntimeError("Expected a unique temporary directory in the Docker environment")
        yield state


def open_console(command):
    # The local launcher waits for this registry's private socket.
    output = subprocess.check_output([*command, "open", "--no-demo"], cwd=ROOT,
                                     timeout=20, text=True, encoding="utf-8")
    url = json.loads(output)["url"]
    parts = urlsplit(url)
    if parts.scheme != "http" or parts.hostname != "127.0.0.1" or not parts.port or not parts.fragment:
        raise RuntimeError("Unexpected local launch address")
    return url


@contextmanager
def dashboard(slug):
    image = "ticketing-dashboard:" + slug
    cleanup = (("container", "rm", "-f", "-v"), ("network", "rm"), ("volume", "rm"))
    if any(resources(slug, args[0]) for args in cleanup) or docker("image", "ls", "-q", image):
        raise RuntimeError("Refusing to reuse existing resources")
    with private_state() as state:
        command = [*WSL, "env", "XDG_STATE_HOME=" + state, "TICKETING_SITE_IMAGE=" + image,
                   "python3", "-B", "scripts/admin_web.py"]
        server = subprocess.Popen([*command, "serve", "--port", "0"], cwd=ROOT, stdout=subprocess.DEVNULL)
        try:
            yield open_console(command)
        finally:
            if server.poll() is None:
                subprocess.run([*command, "shutdown"], cwd=ROOT, timeout=20, check=False)
                server.wait(timeout=60)
            # Only resources bearing this run's exact, unique Compose project label.
            for kind, *args in cleanup:
                ids = resources(slug, kind)
                if ids:
                    docker(kind, *args, *ids)
            if docker("image", "ls", "-q", image):
                docker("image", "rm", image)


def exercise(page, url, slug):
    page.set_default_timeout(15000)
    page_errors = []
    page.on("pageerror", lambda failure: page_errors.append(str(failure)))
    locked = page.locator("#locked")
    services = page.locator("#services")
    refresh = page.get_by_role("button", name="지금 새로고침")
    page.goto(url.split("#", 1)[0])
    expect(locked).to_be_visible()
    expect(services).not_to_be_visible()
    page.goto("about:blank")
    page.goto(url)
    expect(page.locator("#emptyHeading")).to_be_visible()
    expect(page.locator("#count")).to_have_text("0")
    page.get_by_role("button", name="새 사이트", exact=True).click()
    assert not urlsplit(page.url).fragment
    dialog = page.get_by_role("dialog")
    dialog.locator('[name="name"]').fill("상태 점검용 마켓")
    dialog.locator('[name="slug"]').fill(slug)
    dialog.locator('[name="template"]').select_option("goods")
    password = dialog.locator('[name="password"]')
    expect(dialog.locator('#passwordHint')).to_contain_text('admin / admin')
    dialog.locator('summary').click()
    dialog.locator('[name="url"]').fill('https://market.example')
    assert not password.evaluate('input => input.checkValidity()')
    password.fill("admin")
    assert not password.evaluate('input => input.checkValidity()')
    dialog.locator('[name="url"]').fill('')
    assert password.evaluate('input => input.checkValidity()')
    password.fill('')
    assert password.evaluate('input => input.checkValidity()')
    dialog.get_by_role("button", name="생성 및 시작").click()
    expect(services).to_be_visible(timeout=300000)
    expect(page.locator("#slug")).to_have_text(slug)
    cards = {key: services.locator(f'[data-service="{key}"]') for key in ("app", "db", "redis")}
    # First boot restarts the app after removing the bootstrap password.
    # Do not simulate an outage while Compose is still recreating it.
    expect(page.get_by_role("button", name="사이트 중지", exact=True)).to_be_enabled(timeout=300000)
    for card in cards.values():
        expect(card).to_have_attribute("data-state", "healthy", timeout=300000)
    store = Browser(page.locator("#url").inner_text())
    assert store.call("/api/ready")["slug"] == slug
    store.login("admin", "admin")
    site, = store.call("/api/admin/sites")
    assert site["slug"] == slug and site["publicationState"] == "DRAFT"
    assert store.call("/api/admin/sites/" + site["id"] + "/events") == []
    print("PASS: local default operator can manage an empty draft site", flush=True)
    print("PASS: isolated site created, app, PostgreSQL and Redis healthy", flush=True)

    # A real DB outage must be visible even when the app cannot serve requests.
    volumes = resources(slug, "volume")
    assert volumes
    database, = resources(slug, "container", "db")
    docker("stop", "-t", "5", database)
    expect(cards["db"]).to_have_attribute("data-state", "stopped", timeout=45000)
    expect(cards["redis"]).to_have_attribute("data-state", "healthy")
    docker("start", database)
    refresh.click()
    for card in cards.values():
        expect(card).to_have_attribute("data-state", "healthy", timeout=60000)
    print("PASS: auto-refresh detected PostgreSQL outage, manual refresh and recovery", flush=True)

    page.get_by_role("button", name="사이트 중지", exact=True).click(timeout=60000)
    dialog.get_by_role("button", name="중지하기").click()
    for card in cards.values():
        expect(card).to_have_attribute("data-state", "stopped", timeout=60000)
    page.get_by_role("button", name="사이트 시작", exact=True).click()
    for card in cards.values():
        expect(card).to_have_attribute("data-state", "healthy", timeout=180000)
    assert resources(slug, "volume") == volumes
    page.reload()
    expect(cards["db"]).to_have_attribute("data-state", "healthy", timeout=30000)
    page.get_by_role("button", name="로그아웃").click()
    expect(locked).to_be_visible()
    page.reload()
    expect(locked).to_be_visible()
    expect(services).not_to_be_visible()
    assert not page_errors, page_errors
    print("PASS: confirmed stop, restart, session reload and logout", flush=True)


if __name__ == "__main__":
    test_slug = "qa-web-" + uuid4().hex[:16]
    with dashboard(test_slug) as address, sync_playwright() as playwright:
        browser = playwright.chromium.launch(channel="chrome" if WSL else None)
        try:
            exercise(browser.new_page(locale="ko-KR"), address, test_slug)
        finally:
            browser.close()

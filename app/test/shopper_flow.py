"""Browser acceptance test on two disposable sites. Run python test/shopper_flow.py.

Requires Playwright for Python, Chrome on Windows (or Playwright Chromium on
Linux), and Docker Compose in WSL Ubuntu or Linux. No external site URL is used.
"""
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone
import os
from pathlib import Path
import re
import secrets
import subprocess
import time
from urllib.error import HTTPError
from uuid import uuid4

from playwright.sync_api import expect, sync_playwright

from independent_sites import Browser


ROOT = Path(__file__).resolve().parents[1]
WSL = ["wsl.exe", "-d", "Ubuntu", "-u", "root", "--"] if os.name == "nt" else []
DOCKER = WSL + ["docker", "--context", "default"]


def stock_goods(admin):
    site, = admin.call("/api/admin/sites")
    path = "/api/admin/sites/" + site["id"]
    now = datetime.now(timezone.utc)
    sale = admin.call(path + "/events", "POST", dict(title="별빛 마켓",
        openAt=(now - timedelta(hours=1)).isoformat(), closeAt=(now + timedelta(days=1)).isoformat()), 201)
    item = admin.call(path + f"/events/{sale['id']}/items", "POST", dict(
        externalRef="postcard", name="별빛 엽서", unitPrice=7500, maxPerOrder=3, totalQty=5), 201)
    admin.call(path + f"/items/{item['id']}", "PATCH", {"version": 0, "status": "ACTIVE"})
    admin.call(path + "/publish", "POST", {"version": 0})
    # SalesJobs initializes a new event's queue asynchronously on its next tick.
    check = admin.base + f"/api/sites/{site['slug']}/events/{sale['id']}/queue/me"
    deadline = time.monotonic() + 10
    while True:
        try:
            with admin.client.open(check, timeout=5):
                return
        except HTTPError as error:
            if error.code != 503 or time.monotonic() >= deadline:
                raise
            error.close()
            time.sleep(0.2)


@contextmanager
def site(run, template):
    project = f"shopper-{run}-{template}"
    cinema = template == "cinema"
    slug = "cinema" if cinema else project
    config = dict(SITE_IMAGE=f"ticketing-shopper:{run}", SITE_DB_PASSWORD=secrets.token_hex(),
                  SITE_ADMIN_PASSWORD=secrets.token_hex(), SITE_DEMO=str(cinema).lower(),
                  SITE_SLUG=slug, SITE_NAME=project, SITE_TEMPLATE=template,
                  SITE_BIND="127.0.0.1", SITE_PORT="0")
    env = os.environ | config
    if WSL:
        env["WSLENV"] = ":".join(config)

    def compose(*args):
        command = DOCKER + ["compose", "-f", "compose.site.yaml", "-p", project, *args]
        try:
            return subprocess.check_output(command, env=env, cwd=ROOT, text=True, encoding="utf-8").strip()
        except subprocess.CalledProcessError as failure:
            print(failure.output[-4000:])
            raise

    try:
        compose("up", "-d", "--wait", "--wait-timeout", "180", "--build" if cinema else "--no-build")
        address = compose("port", "app", "8080")
        if not re.fullmatch(r"127\.0\.0\.1:[1-9]\d*", address):
            raise RuntimeError("Expected a disposable loopback port, got " + address)
        admin = Browser("http://" + address)
        if admin.call("/api/ready")["slug"] != slug:
            raise RuntimeError("Wrong installation at " + address)
        admin.login("admin", config["SITE_ADMIN_PASSWORD"])
        if not cinema:
            stock_goods(admin)
        if admin.call(f"/api/sites/{slug}/catalog")["site"]["name"] != project:
            raise RuntimeError("Unexpected store name at " + address)
        yield admin
    finally:
        compose("down", "--volumes")


def sign_in(page, username, password, register=False):
    action = "회원가입" if register else "로그인"
    page.locator("header").get_by_role("button", name=action, exact=True).click()
    dialog = page.get_by_role("dialog")
    dialog.locator('input[name="username"]').fill(username)
    dialog.locator('input[name="password"]').fill(password)
    if register:
        dialog.locator('input[name="confirmation"]').fill(password)
    dialog.get_by_role("button", name="가입하고 로그인" if register else action, exact=True).click()
    expect(page.locator("header")).to_contain_text("내 정보")


def purchase(page, admin, cinema):
    username, password = "buyer_" + secrets.token_hex(4), secrets.token_hex(12)
    title = "별이 내리는 밤" if cinema else "별빛 엽서"
    amount = "12,000원" if cinema else "15,000원"
    quantity = "1매" if cinema else "2개"
    method = "네이버페이" if cinema else "알리페이"
    wallet = "내 티켓함" if cinema else "내 구매함"
    history = "예매·결제 내역" if cinema else "결제 내역"
    page.set_default_timeout(15000)
    page.goto(admin.base)
    sign_in(page, username, password, register=True)

    if cinema:
        page.locator(".movie-card").filter(has_text=title).first.locator("a").first.click()
        # Use a future date even when the last screening of the day has ended.
        page.locator(".dates button").nth(1).click()
        page.get_by_role("button", name="예매하기").click()
        page.locator(".slots button:enabled").first.click()
        page.locator(".seats").get_by_role("button", name="A1", exact=True).click()
    else:
        page.get_by_role("button", name="구매하기").click()
        page.get_by_role("spinbutton").fill("2")
    page.get_by_role("button", name="결제로 이동").click()
    methods = page.get_by_role("radiogroup", name="결제수단 선택")
    for option in ("신용카드", "네이버페이", "카카오페이", "토스페이", "알리페이", "계좌이체"):
        expect(methods.get_by_text(option, exact=True)).to_be_visible(timeout=15000)
    methods.get_by_text(method, exact=True).click()
    expect(methods.get_by_role("radio", name=method)).to_be_checked()
    page.get_by_role("button", name=amount + " 결제하기").click()
    expect(page.get_by_role("heading", name="결제 완료")).to_be_visible()
    body = page.locator("body")
    for value in (title, quantity, amount, method):
        expect(body).to_contain_text(value)
    expect(page.locator("code:visible")).to_have_count(0)
    page.get_by_role("button", name=wallet, exact=True).click()
    expect(page.get_by_role("heading", name=wallet, exact=True)).to_be_visible()
    for value in (title, quantity, "A1" if cinema else amount):
        expect(body).to_contain_text(value)
    page.get_by_text("티켓 번호 보기" if cinema else "수령증 보기", exact=True).click()
    code = page.locator("details code").inner_text()
    assert code.strip()
    page.get_by_role("button", name=history, exact=True).click()
    for value in (method, amount, title):
        expect(body).to_contain_text(value)
    header = page.locator("header")
    header.get_by_text("내 정보", exact=True).click()
    expect(body).to_contain_text(username)
    header.get_by_text("로그아웃", exact=True).click()
    expect(header).to_contain_text("회원가입")
    expect(body).not_to_contain_text(username)
    sign_in(page, username, password)
    page.reload()
    header.get_by_text("내 정보", exact=True).click()
    page.get_by_role("button", name=history, exact=True).click()
    for value in (method, amount, title):
        expect(body).to_contain_text(value)
    page.get_by_role("button", name=wallet, exact=True).click()
    expect(page.locator("details code")).to_have_text(code, timeout=15000)
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")

    # Existing purchases must still be available after the public catalog closes.
    store, = admin.call("/api/admin/sites")
    admin.call("/api/admin/sites/" + store["id"] + "/unpublish", "POST", {"version": store["version"]})
    page.reload()
    expect(page.locator("details code")).to_have_text(code)
    page.get_by_role("button", name="로그아웃").click()
    expect(page.get_by_role("button", name="회원가입")).to_have_count(0)
    page.locator('input[name="username"]').fill(username)
    page.locator('input[name="password"]').fill(password)
    page.get_by_role("button", name="로그인", exact=True).click()
    page.get_by_role("navigation").get_by_role("button", name=wallet, exact=True).click()
    expect(page.locator("details code")).to_have_text(code)
    print("PASS: suspended catalog, own purchases only", flush=True)


def main():
    run = uuid4().hex[:12]
    # Keep WSL alive while the Windows browser interacts with the containers.
    keeper = subprocess.Popen(WSL + ["cat"], stdin=subprocess.PIPE) if WSL else None
    try:
        with sync_playwright() as playwright:
            browser = playwright.chromium.launch(channel="chrome" if WSL else None)
            for template, width in (("cinema", 1440), ("goods", 390)):
                with site(run, template) as admin:
                    page = browser.new_page(viewport={"width": width, "height": 900}, locale="ko-KR")
                    purchase(page, admin, template == "cinema")
                    page.close()
                    print("PASS:", template, "registration, payment, purchases and sign-in recovery", flush=True)
            browser.close()
    finally:
        subprocess.run(DOCKER + ["image", "rm", f"ticketing-shopper:{run}"], cwd=ROOT, check=False)
        if keeper:
            keeper.communicate()


if __name__ == "__main__":
    main()

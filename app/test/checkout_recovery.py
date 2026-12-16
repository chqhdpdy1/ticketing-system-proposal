"""Checkout regressions on disposable installations. Run python test/checkout_recovery.py."""
import secrets
import subprocess
from uuid import uuid4

from playwright.sync_api import expect, sync_playwright
from shopper_flow import DOCKER, ROOT, WSL, sign_in, site


def button(page, name):
    return page.get_by_role("button", name=name, exact=True)


def sql(run, template, query):
    # Restrict time changes to the exact temporary Compose project created below.
    project = f"shopper-{run}-{template}"
    ps = DOCKER + ["ps", "-q", "--filter", "label=com.docker.compose.project=" + project,
                   "--filter", "label=com.docker.compose.service=db"]
    db, = subprocess.check_output(ps, text=True).strip().splitlines()
    cmd = DOCKER + ["exec", "-i", db, "psql", "-v", "ON_ERROR_STOP=1", "-U", "ticketing", "-d", "ticketing", "-Atq"]
    return subprocess.check_output(cmd, input=query, text=True).strip()


def customer(browser, admin):
    page = browser.new_page(locale="ko-KR", timezone_id="Asia/Seoul")
    page.set_default_timeout(15000)
    page.goto(admin.base)
    sign_in(page, "customer_" + secrets.token_hex(4), secrets.token_hex(12), True)
    return page


def choose_seat(page, day, slot=""):
    page.locator(".movie-card").filter(has_text="별이 내리는 밤").locator("a").first.click()
    page.locator(".dates button").nth(day).click()
    button(page, "예매하기").click()
    page.locator(".slots button:enabled").filter(has_text=slot).first.click()
    button(page.locator(".seats"), "A1").click()


def back_and_resume(run, browser, admin, template):
    page = customer(browser, admin)
    if template == "cinema":
        choose_seat(page, 1)
    else:
        button(page, "구매하기").click()
    button(page, "결제로 이동").click()
    expect(page.get_by_role("radiogroup")).to_be_visible()
    hold_url = page.url
    count = "SELECT count(*) FROM hold WHERE status='ACTIVE'"
    assert sql(run, template, count) == "1"
    page.go_back()
    expect(button(page, "결제 계속하기")).to_be_visible()
    page.reload()
    button(page, "결제 계속하기").click()
    expect(page.get_by_role("radiogroup")).to_be_visible()
    assert page.url == hold_url
    assert sql(run, template, count) == "1"
    other = customer(browser, admin)
    other.goto(hold_url)
    expect(other.get_by_role("alert")).to_contain_text("선점이 종료")
    other.close()
    page.reload()
    button(page, "선점 취소").click()
    expect(page.get_by_role("radiogroup")).to_have_count(0)
    assert sql(run, template, count) == "0"
    page.close()
    print("PASS:", template, "back, reload, owner isolation, resume without duplicate, release")


def closed_screening(run, browser, admin):
    page = customer(browser, admin)
    event = "10000000-0000-0000-0000-000000000001"
    def cinema(sql_text):
        return sql(run, "cinema", sql_text + " WHERE event_id='" + event + "'")
    cinema("UPDATE screening SET starts_at=clock_timestamp()+interval '60 seconds'")
    page.reload()
    slot = cinema("SELECT to_char(starts_at at time zone 'Asia/Seoul','HH24:MI') FROM screening")
    choose_seat(page, 0, slot)
    cinema("UPDATE screening SET starts_at=clock_timestamp()-interval '1 second'")
    sessions = admin.call("/api/sites/cinema/catalog")["sessions"]
    assert not next(s for s in sessions if s["eventId"] == event)["open"]
    with page.expect_response(lambda r: r.url.endswith("/queue") and r.request.method == "POST") as response:
        button(page, "결제로 이동").click()
    assert response.value.status == 409 and response.value.json()["code"] == "EVENT_CLOSED"
    expect(page.get_by_role("alert")).to_contain_text("예매가 마감")
    expect(button(page, "결제로 이동")).to_be_disabled()
    assert sql(run, "cinema", "SELECT count(*) FROM hold WHERE status='ACTIVE'") == "0"
    page.close()
    print("PASS: no new reservation from stale screen after showtime")


def paused_product(run, browser, admin):
    page = customer(browser, admin)
    store, = admin.call("/api/admin/sites")
    item, = admin.call("/api/sites/" + store["slug"] + "/catalog")["items"]
    button(page, "구매하기").click()
    button(page, "결제로 이동").click()
    expect(page.get_by_role("radiogroup")).to_be_visible()
    path = "/api/admin/sites/" + store["id"] + "/items/" + item["id"]
    version = admin.call(path)["version"]
    assert admin.call(path, "PATCH", {"version": version, "status": "PAUSED"})["status"] == "PAUSED"
    button(page, "7,500원 결제하기").click()
    expect(page.get_by_role("heading", name="결제 완료")).to_be_visible()
    page.reload()
    expect(page.locator(".paid-product")).to_contain_text("별빛 엽서")
    button(page, "내 구매함").click()
    expect(page.locator(".owned")).to_contain_text("별빛 엽서")
    assert sql(run, "goods", "SELECT count(*) FROM orders WHERE status='PAID'") == "1"
    page.close()
    print("PASS: paused product, receipt reload, wallet and exactly one payment")


def long_wait(browser, admin):
    page = customer(browser, admin)
    button(page, "구매하기").click()
    # Accelerate just the one-second queue polling window.
    page.evaluate("""() => {
        const timer = window.setTimeout.bind(window);
        window.setTimeout = (fn, ms, ...args) => timer(fn, ms === 1000 ? 30 : ms, ...args);
    }""")
    def wait(route):
        wait.count += 1
        route.fulfill(json={"status": "WAITING", "position": max(1, 51 - wait.count)})
    wait.count = 0
    page.route("**/queue", wait)
    page.route("**/queue/me", wait)
    button(page, "결제로 이동").click()
    expect(page.get_by_text("대기 순번 1번", exact=True)).to_be_visible()
    button(page, "대기 중단").click()
    expect(button(page, "결제로 이동")).to_be_enabled()
    expect(page.get_by_role("alert")).to_have_count(0)
    page.close()
    print("PASS: waiting beyond 45 polls and stopping")


def main():
    run = uuid4().hex[:12]
    try:
        with sync_playwright() as pw:
            browser = pw.chromium.launch(channel="chrome" if WSL else None)
            with site(run, "cinema") as cinema:
                back_and_resume(run, browser, cinema, "cinema")
                closed_screening(run, browser, cinema)
            with site(run, "goods") as goods:
                back_and_resume(run, browser, goods, "goods")
                long_wait(browser, goods)
                paused_product(run, browser, goods)
            browser.close()
    finally:
        subprocess.run(DOCKER + ["image", "rm", f"ticketing-shopper:{run}"], cwd=ROOT, stdout=subprocess.DEVNULL)


if __name__ == "__main__":
    main()

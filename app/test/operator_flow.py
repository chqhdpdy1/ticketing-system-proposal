"""Exercise both /admin workspaces. Run python -B test/operator_flow.py.

Requires the same Playwright, Chrome and Docker setup as admin_dashboard_flow.
Each install has its own temporary registry, image, Compose project and DB.
"""
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone
import re
import secrets
from struct import pack
from urllib.parse import urlsplit
from uuid import uuid4
from zlib import compress, crc32

from playwright.sync_api import expect, sync_playwright

from admin_dashboard_flow import WSL, dashboard
from independent_sites import Browser
from shopper_flow import sign_in


KOREA = timezone(timedelta(hours=9))
NAV = 'nav[aria-label="사이트 운영 메뉴"]'


def local_time(days):
    return (datetime.now(KOREA) + timedelta(days=days)).strftime("%Y-%m-%dT%H:%M")


def button(container, label):
    return container.get_by_role("button", name=label, exact=True)


def fill(container, **fields):
    for name, value in fields.items():
        container.locator(f'[name="{name}"]').fill(str(value))


def tab(page, key):
    page.locator(f'{NAV} button[data-tab="{key}"]').click()


def save(page, container, label, method, suffix):
    with page.expect_response(lambda r: r.request.method == method and
                              urlsplit(r.url).path.endswith(suffix)) as pending:
        button(container, label).click()
    response = pending.value
    assert response.ok, f"{method} {suffix}: HTTP {response.status} {response.text()[:200]}"
    expect(page.get_by_role("dialog")).not_to_be_visible()
    return response.json()


@contextmanager
def installation(browser, template):
    slug = "qa-operator-" + uuid4().hex[:16]
    name = "운영 시험관" if template == "cinema" else "운영 시험점"
    password = secrets.token_hex(12) if template == "goods" else ""
    with dashboard(slug) as launch_url:
        console = browser.new_page(locale="ko-KR")
        console.goto(launch_url)
        button(console, "새 사이트").click()
        dialog = console.get_by_role("dialog")
        fill(dialog, name=name, slug=slug, password=password)
        dialog.locator('[name="template"]').select_option(template)
        button(dialog, "생성 및 시작").click()
        expect(console.locator("#slug")).to_have_text(slug, timeout=60000)
        # The installer must have finished removing the bootstrap secret.
        expect(button(console, "사이트 중지")).to_be_enabled(timeout=300000)
        expect(console.locator("#total")).to_have_text("전체 정상", timeout=60000)
        link = console.locator("#adminLink").get_attribute("href")
        if not re.fullmatch(r"http://127\.0\.0\.1:[1-9]\d*/admin", link or ""):
            raise AssertionError("Expected the private test installation")
        base = link.removesuffix("/admin")
        if Browser(base).call("/api/ready")["slug"] != slug:
            raise AssertionError("Refusing to modify another installation")
        console.close()

        context = browser.new_context(locale="ko-KR", timezone_id="Asia/Seoul",
                                      viewport={"width": 1440, "height": 930})
        # Exercise the same UUID fallback as a plain HTTP address on a LAN.
        context.add_init_script("Object.defineProperty(crypto, 'randomUUID', {value: undefined})")
        page = context.new_page()
        errors = []
        page.on("pageerror", lambda error: errors.append(str(error)))
        page.set_default_timeout(12000)
        try:
            page.goto(link)
            fill(page, username="admin", password=password or "admin")
            button(page, "로그인").click()
            expect(page.locator(NAV)).to_be_visible()
            expect(page.locator("body")).to_contain_text(name)
            site, = page.request.get(base + "/api/admin/sites").json()
            assert site["slug"] == slug and site["publicationState"] == "DRAFT"
            assert site["templateKey"] == template
            yield page, base, site
            assert not errors, errors
        finally:
            context.close()


def publish(page, base, site):
    tab(page, "settings")
    saved = save(page, page, "게시", "POST", "/publish")
    assert saved["publicationState"] == "PUBLISHED"
    return Browser(base).call("/api/sites/" + site["slug"] + "/catalog")


def photo_file(red):
    """Small, deterministic PNGs without a fixture directory or imaging dependency."""
    def chunk(kind, data):
        return pack(">I", len(data)) + kind + data + pack(">I", crc32(kind + data))

    pixel = b"\xff\x00\x00" if red else b"\x00\x00\xff"
    pixels = (b"\0" + pixel * 48) * 32
    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", pack(">IIBBBBB", 48, 32, 8, 2, 0, 0, 0))
           + chunk(b"IDAT", compress(pixels)) + chunk(b"IEND", b""))
    return {"name": "postcard.png", "mimeType": "image/png", "buffer": png}


def check_photo(image, red):
    # Decode the actual image. The original and replacement have the same filename,
    # and a visible <img> alone would not catch stale data or broken links.
    expect(image).to_be_visible()
    image.scroll_into_view_if_needed()
    rgb = image.evaluate("""async img => {
        await img.decode();
        const ctx = document.createElement('canvas').getContext('2d');
        ctx.drawImage(img, 0, 0, 1, 1);
        return [...ctx.getImageData(0, 0, 1, 1).data].slice(0, 3);
    }""")
    assert rgb[0 if red else 2] > 200 and rgb[2 if red else 0] < 50, rgb


def choose_photo(dialog, red, *, poster=False):
    field = "poster" if poster else "photo"
    label = "포스터 미리보기" if poster else "상품 사진 미리보기"
    dialog.locator(f'input[type="file"][name="{field}"]').set_input_files(photo_file(red))
    expect(button(dialog, "사진 삭제")).to_be_enabled()
    check_photo(dialog.get_by_alt_text(label), red)


def goods(page, base, site):
    expect(page.locator(f'{NAV} [data-tab="schedule"]')).to_have_count(0)
    tab(page, "products")
    dialog = page.get_by_role("dialog")
    button(page, "판매 이벤트 등록").click()
    fill(dialog, title="주말 판매", openAt=local_time(-1), closeAt=local_time(2))
    save(page, dialog, "이벤트 저장", "POST", "/events")

    # A second paused item verifies that adding photos remains optional.
    button(page, "상품 등록").click()
    fill(dialog, ref="plain", name="무지 카드", price=1000, limit=1, total=2)
    plain = save(page, dialog, "상품 등록", "POST", "/items")
    assert plain["status"] == "PAUSED" and not plain.get("imageUrl")

    button(page, "상품 등록").click()
    fill(dialog, ref="summer", name="여름 엽서", description="여름 풍경",
         price=3500, limit=2, total=5)
    dialog.locator('input[type="file"]').set_input_files(
        {"name": "broken.png", "mimeType": "image/png", "buffer": b"invalid"})
    expect(dialog.get_by_role("alert")).to_be_visible()
    expect(button(dialog, "상품 등록")).to_be_disabled()
    choose_photo(dialog, red=True)
    product = save(page, dialog, "상품 등록", "POST", "/items")
    assert product["status"] == "PAUSED"
    photo = product["imageUrl"]
    assert photo.startswith("/") and not urlsplit(photo).netloc
    row = page.get_by_role("row").filter(has_text="여름 엽서")
    check_photo(row.locator("img"), red=True)
    button(row, "수정").click()
    dialog.locator('select[name="status"]').select_option("ACTIVE")
    changed = save(page, dialog, "상품 정보 저장", "PATCH", "/items/" + product["id"])
    assert changed["status"] == "ACTIVE" and changed["imageUrl"] == photo
    Browser(base).call(photo, status=404)
    preview = page.context.new_page()
    try:
        preview.goto(base + "/admin/preview/" + site["id"])
        check_photo(preview.locator(f'main img[src="{photo}"]:visible').first, red=True)
    finally:
        preview.close()
    button(row, "재고 조정").click()
    fill(dialog, total=7, reason="추가 입고")
    save(page, dialog, "재고 저장", "PUT", "/inventory")
    item, = publish(page, base, site)["items"]
    assert item["name"] == "여름 엽서" and item["availableQty"] == 7
    assert item["imageUrl"] == photo
    return item


def replace_photo(page, buyer, base, item):
    first = item["imageUrl"]
    check_photo(buyer.locator(f'main img[src="{first}"]:visible').first, red=True)
    tab(page, "products")
    row = page.get_by_role("row").filter(has_text=item["name"])
    button(row, "수정").click()
    dialog = page.get_by_role("dialog")
    choose_photo(dialog, red=False)
    changed = save(page, dialog, "상품 정보 저장", "PATCH", "/items/" + item["id"])
    second = changed["imageUrl"]
    assert second and second != first
    Browser(base).call(first, status=404)
    check_photo(row.locator("img"), red=False)
    buyer.reload()
    check_photo(buyer.locator(f'main img[src="{second}"]:visible').first, red=False)
    return second


def remove_photo(page, buyer, base, site, item, photo):
    row = page.get_by_role("row").filter(has_text=item["name"])
    dialog = page.get_by_role("dialog")
    button(row, "수정").click()
    button(dialog, "사진 삭제").click()
    expect(dialog.get_by_alt_text("상품 사진 미리보기")).not_to_be_visible()
    removed = save(page, dialog, "상품 정보 저장", "PATCH", "/items/" + item["id"])
    assert not removed.get("imageUrl")
    expect(row.locator("img")).to_have_count(0)
    item, = Browser(base).call("/api/sites/" + site["slug"] + "/catalog")["items"]
    assert not item.get("imageUrl")
    Browser(base).call(photo, status=404)
    buyer.goto(base)
    expect(button(buyer, "구매하기")).to_be_enabled()
    expect(buyer.locator(f'main img[src="{photo}"]')).to_have_count(0)


def cinema(browser, page, base, site):
    tab(page, "schedule")
    dialog = page.get_by_role("dialog")
    button(page, "작품 등록").click()
    fill(dialog, slug="lake", title="호숫가", genre="드라마", synopsis="호수에서 만난 두 사람의 이야기.")
    expect(dialog.locator('[name="artwork"]')).to_have_count(0)
    expect(dialog.get_by_text("기본 포스터")).to_have_count(0)
    choose_photo(dialog, red=True, poster=True)
    save(page, dialog, "작품 등록", "POST", "/movies")
    button(page, "회차 등록").click()
    dialog.locator('[name="movieSlug"]').select_option("lake")
    fill(dialog, auditorium="2관", startsAt=local_time(2), seatCount=12, price=12000)
    save(page, dialog, "회차 등록", "POST", "/screenings")

    draft, = page.request.get(base + "/api/admin/sites/" + site["id"] + "/preview").json()["movies"]
    poster = draft["posterUrl"]
    assert poster.startswith("/") and not urlsplit(poster).netloc
    Browser(base).call(poster, status=404)
    preview = page.context.new_page()
    try:
        preview.goto(base + "/admin/preview/" + site["id"])
        check_photo(preview.locator(f'.movie-card img[src="{poster}"]'), red=True)
    finally:
        preview.close()

    catalog = publish(page, base, site)
    movie, = catalog["movies"]
    screening, = catalog["sessions"]
    assert movie["title"] == "호숫가" and screening["slug"] == "lake"
    assert screening["available"] == 12 and screening["auditorium"] == "2관"
    assert movie["posterUrl"] == poster and movie["artwork"] == 0

    # Use a fresh browser context so the operator's preview rights cannot mask a broken public image.
    viewer = browser.new_page(locale="ko-KR")
    try:
        viewer.goto(base)
        card = viewer.locator(".movie-card").filter(has_text="호숫가")
        check_photo(card.locator(f'img[src="{poster}"]'), red=True)
        tab(page, "schedule")
        edit = button(page.get_by_role("article").filter(has_text="호숫가"), "수정")
        catalog_path = "/api/sites/" + site["slug"] + "/catalog"
        edit.click()
        check_photo(dialog.get_by_alt_text("포스터 미리보기"), red=True)
        fill(dialog, genre="가족 드라마")
        save(page, dialog, "작품 수정", "PUT", "/movies/lake")
        updated, = Browser(base).call(catalog_path)["movies"]
        assert updated["genre"] == "가족 드라마" and updated["posterUrl"] == poster

        edit.click()
        choose_photo(dialog, red=False, poster=True)
        save(page, dialog, "작품 수정", "PUT", "/movies/lake")
        replaced, = Browser(base).call(catalog_path)["movies"]
        replacement = replaced["posterUrl"]
        assert replacement and replacement != poster
        Browser(base).call(poster, status=404)
        viewer.reload()
        check_photo(card.locator(f'img[src="{replacement}"]'), red=False)

        edit.click()
        button(dialog, "사진 삭제").click()
        expect(dialog.get_by_alt_text("포스터 미리보기")).not_to_be_visible()
        expect(dialog.locator('[name="artwork"]')).to_have_count(0)
        save(page, dialog, "작품 수정", "PUT", "/movies/lake")
        restored, = Browser(base).call(catalog_path)["movies"]
        assert not restored.get("posterUrl") and restored["artwork"] == 0
        Browser(base).call(replacement, status=404)
        viewer.reload()
        expect(card.locator(".art-0")).to_be_visible()
        expect(card.locator("img")).to_have_count(0)
        button(page, "작품 등록").click()
        fill(dialog, slug="river", title="강가", genre="드라마", synopsis="강가에서 만난 이웃들.")
        save(page, dialog, "작품 등록", "POST", "/movies")
        viewer.reload()
        plain = viewer.locator(".movie-card").filter(has_text="강가")
        expect(plain.locator(".art-0")).to_be_visible()
        expect(plain.locator("img")).to_have_count(0)
    finally:
        viewer.close()


def sale_and_records(browser, page, base, site, item):
    # Buy from a separate browser session; the operator must stay signed in.
    buyer = browser.new_page(locale="ko-KR")
    try:
        buyer.goto(base)
        photo = replace_photo(page, buyer, base, item)
        image = buyer.locator(f'main img[src="{photo}"]:visible').first
        sign_in(buyer, "market_buyer", secrets.token_hex(12), register=True)
        button(buyer, "구매하기").click()
        expect(button(buyer, "결제로 이동")).to_be_enabled()
        check_photo(image, red=False)
        button(buyer, "결제로 이동").click()
        button(buyer, "3,500원 결제하기").click()
        expect(buyer.get_by_role("heading", name="결제 완료")).to_be_visible()
        check_photo(image, red=False)
        button(buyer, "내 구매함").click()
        expect(buyer.get_by_role("heading", name="내 구매함")).to_be_visible()
        check_photo(image, red=False)
        remove_photo(page, buyer, base, site, item, photo)
    finally:
        buyer.close()

    tab(page, "customers")
    page.get_by_placeholder("아이디로 검색").fill("market_")
    customer = page.get_by_role("row").filter(has_text="market_buyer")
    button(customer, "상세 보기").click()
    dialog = page.get_by_role("dialog")
    expect(dialog).to_contain_text("여름 엽서")
    for action, status in [("구매 제한", "구매 제한"), ("구매 제한 해제", "구매 가능")]:
        button(dialog, action).click()
        button(dialog, "변경 확인").click()
        expect(dialog.locator(".ops-pill").first).to_have_text(status)
    button(dialog, "닫기").click()
    expect(customer).to_contain_text("구매 가능")
    tab(page, "orders")
    expect(page.locator("main")).to_contain_text("여름 엽서")
    expect(page.locator("main")).to_contain_text("market_buyer")
    button(page, "상세 보기").click()
    expect(dialog).to_contain_text("3,500원")
    button(dialog, "닫기").click()
    tab(page, "audit")
    button(page.get_by_role("row").filter(has_text="재고 조정"), "상세 보기").click()
    expect(dialog).to_contain_text("추가 입고")
    button(dialog, "닫기").click()
    tab(page, "overview")
    stats = page.request.get(base + "/api/admin/sites/" + site["id"] + "/overview").json()
    assert stats["customerCount"] == 1 and stats["paidCount"] == 1 and stats["revenue"] == 3500
    expect(page.locator(".ops-metrics")).to_contain_text("3,500원")


def main():
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(channel="chrome" if WSL else None)
        try:
            for template in ("goods", "cinema"):
                with installation(browser, template) as (page, base, site):
                    if template == "goods":
                        item = goods(page, base, site)
                        sale_and_records(browser, page, base, site, item)
                    else:
                        cinema(browser, page, base, site)
                    tab(page, "members")
                    expect(page.locator("main")).to_contain_text("admin")
                    page.set_viewport_size({"width": 390, "height": 844})
                    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
                    print("PASS: operator", template, "registration, publication and management", flush=True)
        finally:
            browser.close()


if __name__ == "__main__":
    main()

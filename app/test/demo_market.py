"""Install an optional, fresh local sample shop through the same APIs as the UI."""
import argparse
from base64 import b64encode
from datetime import datetime, timedelta, timezone
import json
import os
import sys

from independent_sites import Browser, ROOT

sys.path.insert(0, str(ROOT / "scripts"))
import site_manager


def install(slug):
    sample = ROOT / "examples/kookmin-market"
    products = json.loads((sample / "catalog.json").read_text(encoding="utf-8"))
    for item in products:
        photo = (sample / item.pop("photo")).read_bytes()
        item["imageDataUrl"] = "data:image/jpeg;base64," + b64encode(photo).decode("ascii")

    # Creation rejects existing slugs and Docker projects. Never import into an existing store.
    site = site_manager.execute(dict(action="create", slug=slug, name="국민 마켓", template="goods"))
    admin = Browser(site["url"])
    if admin.call("/api/ready")["slug"] != slug:
        raise RuntimeError("사이트 식별자가 일치하지 않습니다.")
    admin.login("admin", "admin")
    store, = admin.call("/api/admin/sites")
    if store["slug"] != slug or store["templateKey"] != "goods" or store["publicationState"] != "DRAFT":
        raise RuntimeError("새 수량형 사이트에서만 실행할 수 있습니다.")
    api = "/api/admin/sites/" + store["id"]
    now = datetime.now(timezone.utc)
    events = {}
    for item in products:
        group = item.pop("event")
        if group not in events:
            event = admin.call(api + "/events", "POST", dict(title=group,
                openAt=(now - timedelta(minutes=1)).isoformat(),
                closeAt=(now + timedelta(days=365)).isoformat()), 201)
            events[group] = event["id"]
        created = admin.call(f"{api}/events/{events[group]}/items", "POST", item, 201)
        admin.call(f"{api}/items/{created['id']}", "PATCH", dict(version=created["version"], status="ACTIVE"))
    admin.call(api + "/publish", "POST", dict(version=store["version"]))
    items = admin.call(f"/api/sites/{slug}/catalog")["items"]
    if len(items) != len(products) or not all(item.get("imageUrl") for item in items):
        raise RuntimeError("게시된 상품 수와 사진을 확인하세요.")
    print(f"국민 마켓 · 분류 {len(events)}개 · 사진이 있는 상품 {len(items)}개 · {site['url']}/")


if __name__ == "__main__":
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--slug", default="kookmin-market")
    try:
        install(parser.parse_args().slug)
    except site_manager.ManagerError as error:
        raise SystemExit(str(error))

"""Run the deployment manager against two disposable local Docker projects (Linux/WSL)."""
import http.cookiejar
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
import time
from datetime import datetime, timedelta, timezone
from urllib import error, parse, request
from uuid import uuid4


ROOT = Path(__file__).resolve().parents[1]


class Browser:
    def __init__(self, base):
        self.base = base
        self.cookies = http.cookiejar.CookieJar()
        self.client = request.build_opener(request.HTTPCookieProcessor(self.cookies))

    def call(self, path, method="GET", body=None, status=200, form=False, extra=None):
        data = None
        headers = {}
        if method != "GET":
            me = self.call("/api/me")
            headers[me["csrfHeader"]] = me["csrfToken"]
            headers["Idempotency-Key"] = str(uuid4())
        if body is not None:
            data = (parse.urlencode(body) if form else json.dumps(body)).encode()
            headers["Content-Type"] = "application/x-www-form-urlencoded" if form else "application/json"
        req = request.Request(self.base + path, data=data, method=method, headers=headers | (extra or {}))
        try:
            response = self.client.open(req, timeout=10)
        except error.HTTPError as failure:
            response = failure
        with response:
            payload = response.read()
            if response.status != status:
                raise AssertionError(f"{method} {path} expected {status}, got {response.status}: {payload[:350]!r}")
            if payload and "json" in response.headers.get("Content-Type", ""):
                return json.loads(payload)

    def login(self, username, password, status=204):
        self.call("/login", "POST", {"username": username, "password": password}, status, form=True)


def manage(env, action, slug, **params):
    run = subprocess.run([sys.executable, "scripts/site_manager.py", "ui"], cwd=ROOT,
                         input=json.dumps(dict(action=action, slug=slug, **params)), env=env,
                         text=True, stdout=subprocess.PIPE, check=True)
    return json.loads(run.stdout)


def prepare(env, slug, template):
    password = secrets.token_urlsafe(18)
    site = manage(env, "create", slug, name=slug, template=template, password=password)
    admin = Browser(site["url"])
    assert admin.call("/api/ready")["slug"] == slug
    admin.login("admin", password)
    sites = admin.call("/api/admin/sites")
    assert len(sites) == 1 and sites[0]["slug"] == slug and sites[0]["publicationState"] == "DRAFT"
    admin.call(f"/api/sites/{slug}/catalog", status=404)
    return admin, "/api/admin/sites/" + sites[0]["id"]


def run(env, a, b):
    ca, manage_a = prepare(env, a, "cinema")
    cb, manage_b = prepare(env, b, "goods")
    print("Two isolated site installations started", flush=True)
    assert {c.name for c in ca.cookies}.isdisjoint(c.name for c in cb.cookies)
    assert ca.call(manage_a + "/cinema")["movies"] == []
    now = datetime.now(timezone.utc)
    ca.call(manage_a + "/cinema/movies", "POST", dict(slug="independent-film", title="Film A",
            genre="Drama", minutes=90, rating="ALL", synopsis="A", artwork=0, popularity=1), 201)
    ca.call(manage_a + "/cinema/screenings", "POST", dict(movieSlug="independent-film", auditorium="1",
            startsAt=(now + timedelta(days=2)).isoformat(), seatCount=2, price=1000), 201)
    ca.call(manage_a + "/publish", "POST", {"version": 0})
    assert ca.call(f"/api/sites/{a}/catalog")["sessions"][0]["available"] == 2
    cb.call(f"/api/sites/{a}/catalog", status=404)

    event = cb.call(manage_b + "/events", "POST", dict(title="Sale B", openAt=(now-timedelta(hours=1)).isoformat(),
                    closeAt=(now+timedelta(days=1)).isoformat()), 201)["id"]
    item = cb.call(manage_b + f"/events/{event}/items", "POST", dict(externalRef="pass", name="B pass",
                   unitPrice=1200, maxPerOrder=2, totalQty=5), 201)["id"]
    cb.call(manage_b + f"/items/{item}", "PATCH", {"version": 0, "status": "ACTIVE"})
    cb.call(manage_b + "/publish", "POST", {"version": 0})
    shop = f"/api/sites/{b}"
    buyer = Browser(cb.base)
    password = secrets.token_urlsafe(18)
    buyer.call(shop + "/accounts", "POST", {"username":"ticket_buyer", "password":password}, 201)
    buyer.login("ticket_buyer", password)
    Browser(ca.base).login("ticket_buyer", password, 401)
    manage(env, "stop", a)
    assert "Exited" in manage(env, "status", a)["status"]
    print("A stopped; B continues through admission, purchase and fulfillment", flush=True)
    purchase = shop + f"/events/{event}"
    deadline = time.monotonic() + 15
    queue = buyer.call(purchase + "/queue", "POST")
    while not queue.get("leaseToken") and time.monotonic() < deadline:
        time.sleep(0.2)
        queue = buyer.call(purchase + "/queue/me")
    hold = buyer.call(purchase + "/holds", "POST", {"saleItemId":item,"quantity":1}, 201,
                      extra={"X-Queue-Token":queue["leaseToken"]})
    cb.call(manage_b + "/unpublish", "POST", {"version":1})
    buyer.call(purchase + "/queue", "POST", status=404)
    order = buyer.call(shop + "/orders", "POST", {"holdId":hold["holdId"]}, 201)["orderId"]
    buyer.call(shop + f"/orders/{order}/pay", "POST", {"mockResult":"APPROVED"})
    deadline = time.monotonic() + 15
    while buyer.call(shop + f"/orders/{order}")["fulfillmentStatus"] != "ISSUED":
        if time.monotonic() >= deadline:
            raise AssertionError("B did not issue the paid order in time")
        time.sleep(0.2)
    result = buyer.call(shop + f"/orders/{order}/fulfillment")
    assert result["kind"] == "GOODS_RECEIPT"
    manage(env, "start", a)
    assert Browser(ca.base).call(f"/api/sites/{a}/catalog")["sessions"][0]["available"] == 2
    stock = cb.call(manage_b + f"/items/{item}")
    assert stock["soldQty"] == 1 and stock["availableQty"] == 4
    print("PASS: draft, publication, accounts, sessions, stock, outage and restart isolation")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="ticketing-test-") as directory:
        env = os.environ | {"XDG_STATE_HOME": directory}
        prefix = "verify-" + uuid4().hex[:12]
        slugs = [prefix + "-a", prefix + "-b"]
        try:
            run(env, *slugs)
        finally:
            # Only remove resources carrying the unique Compose project labels from this run.
            for slug in slugs:
                label = "com.docker.compose.project=ticketing-site-" + slug
                for kind, list_flags, delete in (
                    ("container", ["-a"], ["rm", "-f", "-v"]), ("network", [], ["rm"]), ("volume", [], ["rm"])
                ):
                    ids = subprocess.check_output(["docker", "--context", "default", kind, "ls", *list_flags,
                                                   "-q", "--filter", "label="+label], text=True).split()
                    if ids:
                        subprocess.run(["docker", "--context", "default", kind, *delete, *ids], check=True,
                                       stdout=subprocess.DEVNULL)

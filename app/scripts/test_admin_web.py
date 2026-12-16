"""HTTP boundary and session tests. They never contact Docker or the user's registry."""
import http.client
import json
import threading
import unittest
from unittest.mock import Mock, patch

import admin_web as web


class ConsoleTests(unittest.TestCase):
    def setUp(self):
        self.console = web.Console()
        self.server = web.ThreadingHTTPServer(("127.0.0.1", 0), web.WebHandler)
        self.server.console = self.console
        self.host = '127.0.0.1:' + str(self.server.server_port)
        worker = threading.Thread(target=self.server.serve_forever, args=(0.02,), daemon=True)
        worker.start()
        self.addCleanup(self.console.close)
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        self.site = {"name": "가상 사이트", "slug": "demo", "template": "goods", "port": 8190,
                     "context": "default", "bind": "127.0.0.1", "url": "http://127.0.0.1:8190",
                     "admin_password": "test-admin-redact", "db_password": "test-db-redact"}
        self.enterContext(patch.object(web.manager, "read_registry", return_value={"demo": self.site}))

    def call(self, path, token="", body=None, status=200, **headers):
        connection = http.client.HTTPConnection(self.host, timeout=3)
        try:
            options = {"Authorization": "Bearer " + token, "Content-Type": "application/json"}
            if body is not None:
                options["Origin"] = "http://" + self.host
            options.update(headers)
            connection.request("GET" if body is None else "POST", path,
                               None if body is None else json.dumps(body), options)
            response = connection.getresponse()
            content = response.read().decode()
            self.assertEqual(response.status, status, content)
            self.assertEqual(response.getheader("Cache-Control"), "no-store")
            self.assertIsNone(response.getheader("Access-Control-Allow-Origin"))
            self.assertNotIn(self.site["admin_password"], content)
            self.assertNotIn(self.site["db_password"], content)
            return json.loads(content)
        finally:
            connection.close()

    def test_launch_prepares_only_an_unregistered_demo(self):
        launcher = Mock()
        launcher.rfile.readline.return_value = b"open-demo\n"
        with patch.object(web.manager, "read_registry", return_value={"cinema": {}}):
            web.LocalLauncher.handle(launcher)
            launcher.server.http.console.action.assert_not_called()
        web.LocalLauncher.handle(launcher)
        launcher.server.http.console.action.assert_called_once_with({"action": "demo"})

    def test_update_registered_site_only(self):
        with patch.object(self.console.operations, "submit") as submit:
            with self.assertRaises(web.manager.ManagerError):
                self.console.action({"action": "update", "slug": "other"})
            self.console.action({"action": "update", "slug": "demo"})
            submit.assert_called_once_with(self.console._run, "update", "demo")

    def test_one_use_login_local_only_and_logout(self):
        self.call("/api/sites", status=401)
        grant = self.console.sessions.grant()
        self.call("/api/sites", grant, status=401)
        token = self.call("/api/session", grant, {})["token"]
        self.call("/api/session", grant, {}, status=401)
        self.call("/api/sites", token, status=403, Host="elsewhere.invalid")
        self.call("/api/action", token, {"action": "stop", "slug": "demo"}, 403,
                  Origin="http://127.0.0.1:8190")
        self.assertEqual(self.call("/api/sites", token)["sites"][0]["slug"], "demo")
        self.call("/api/logout", token, {})
        self.call("/api/sites", token, status=401)

    def test_check_only_registered_sites_and_reject_unexpected_operations(self):
        token = self.console.sessions.exchange(self.console.sessions.grant())
        with patch.object(web, "inspect_site", return_value={"app": {"state": "healthy"}}) as inspect:
            self.call("/api/health/demo", status=401)
            self.call("/api/health/unknown", token, status=400)
            inspect.assert_not_called()
            self.call("/api/health/demo", token)
            inspect.assert_called_once_with(web.manager.public_info(self.site))
        with patch.object(web.manager, "execute") as execute:
            for command in ({"action":"shutdown"}, {"action":"start","slug":"unknown"},
                            {"action":"stop","slug":"demo","context":"other"},
                            {"action":"create","demo":"true"}, {"action":"create","slug":123}):
                self.call("/api/action", token, command, 400)
            execute.assert_not_called()

    def test_docker_errors_and_private_files_are_never_returned(self):
        token = self.console.sessions.exchange(self.console.sessions.grant())
        self.call("/../site_manager.py", token, status=404)
        failure = web.manager.DockerError(self.site["db_password"])
        with patch.object(web.manager, "register", side_effect=failure):
            self.call("/api/action", token, {"action":"create"}, 503)

    def test_expiry(self):
        with patch.object(web.time, "monotonic", return_value=10):
            grant = self.console.sessions.grant()
            token = self.console.sessions.exchange(self.console.sessions.grant())
        with patch.object(web.time, "monotonic", return_value=101):
            self.assertIsNone(self.console.sessions.exchange(grant))
            self.assertTrue(self.console.sessions.valid(token))
        with patch.object(web.time, "monotonic", return_value=10+3600*8):
            self.assertFalse(self.console.sessions.valid(token))


if __name__ == "__main__":
    unittest.main()

import json
from pathlib import Path
from subprocess import CompletedProcess
import tempfile
import unittest
from unittest.mock import patch

import site_manager as manager


class ManagerTest(unittest.TestCase):
    def setUp(self):
        state = tempfile.TemporaryDirectory()
        self.addCleanup(state.cleanup)
        self.enterContext(patch.object(manager, "STATE", Path(state.name) / "private"))
        self.calls = []
        self.projects = set()

        def docker(context, args, env=None, check=True):
            self.calls.append((context, args, env))
            out = ""
            if args[:3] == ["volume", "ls", "-q"]:
                out = "old_volume" if args[-1].split("=")[-1] in self.projects else ""
            if "exec" in args:
                out = json.dumps({"ready": True, "slug": env["SITE_SLUG"]})
            return CompletedProcess(args, 0, out, "")

        self.enterContext(patch.object(manager, "docker", docker))

    def make(self, slug, port):
        return manager.execute(dict(action="create", slug=slug, name=slug, template="goods",
                                    password="operator-password", port=port))

    def test_separate_resources_and_private_credentials(self):
        first = self.make("sale-a", 19001)
        second = self.make("sale-b", 19002)
        self.assertNotEqual(first["url"], second["url"])
        self.assertNotIn("password", json.dumps(manager.execute({"action": "list"})))
        self.assertNotIn("admin_password", manager.lookup("sale-a"))
        self.assertEqual(self.calls[-1][2]["SITE_ADMIN_PASSWORD"], "")
        self.assertEqual((manager.STATE / "sites.json").stat().st_mode & 0o777, 0o600)
        self.assertNotEqual(manager.lookup("sale-a")["db_password"], manager.lookup("sale-b")["db_password"])
        manager.execute({"action": "stop", "slug": "sale-a"})
        _, args, _ = self.calls[-1]
        self.assertIn("ticketing-site-sale-a", args)
        self.assertEqual(args[-1], "stop")
        self.assertIn("sale-b", manager.read_registry())

    def test_remote_ports_belong_to_docker_host(self):
        self.make("sale-a", 19001)
        with self.assertRaises(manager.ManagerError):
            self.make("sale-b", 19001)
        result = manager.execute(dict(action="create", slug="sale-b", name="B", template="cinema", password="password-b",
                                      context="remote-b", url="https://sale-b.example", port=19001))
        self.assertEqual(result["context"], "remote-b")
        self.assertTrue(any(context == "remote-b" and "up" in args for context, args, _ in self.calls))

    def test_occupied_project_and_retry_after_partial_failure(self):
        self.projects.add("ticketing-site-old")
        with self.assertRaises(manager.ManagerError):
            self.make("old", 19003)
        self.assertNotIn("old", manager.read_registry())
        with patch.object(manager, "start", side_effect=manager.ManagerError("offline")):
            with self.assertRaises(manager.ManagerError):
                self.make("retry", 19003)
        password = manager.lookup("retry")["db_password"]
        self.assertEqual(manager.lookup("retry")["admin_password"], "operator-password")
        manager.execute({"action": "start", "slug": "retry"})
        self.assertEqual(password, manager.lookup("retry")["db_password"])
        self.assertNotIn("admin_password", manager.lookup("retry"))


if __name__ == "__main__":
    unittest.main()

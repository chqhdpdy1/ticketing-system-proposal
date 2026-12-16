import json
from pathlib import Path
from subprocess import CompletedProcess
import tempfile
import unittest
from unittest.mock import patch

import site_manager as manager


class DockerTest(unittest.TestCase):
    def test_host_timeout(self):
        with patch.object(manager.subprocess, "run", side_effect=manager.subprocess.TimeoutExpired("docker", 15)) as run:
            with self.assertRaises(manager.DockerError):
                manager.docker("remote-a", ["ps"])
            self.assertEqual(run.call_args.kwargs["timeout"], 15)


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
        self.enterContext(patch.object(manager, "source_digest", return_value="test-source"))

    def make(self, slug, port):
        return manager.execute(dict(action="create", slug=slug, name=slug, template="goods",
                                    password="operator-password", port=port))

    def test_start_reuses_image_and_only_target_is_updated(self):
        self.make("sale-a", 19001)
        self.make("sale-b", 19002)
        previous = manager.lookup("sale-a")
        self.calls.clear()
        with patch.object(manager, "source_digest", return_value="new-source") as source:
            manager.execute(dict(action="start", slug="sale-a"))
            source.assert_not_called()
            manager.execute(dict(action="update", slug="sale-a"))
        images = [env["SITE_IMAGE"] for _, args, env in self.calls if "up" in args]
        self.assertEqual(images, [previous["image"], "ticketing-site:src-new-source"])
        self.assertEqual(manager.lookup("sale-a")["version"], "new-source")
        self.assertEqual(manager.lookup("sale-b")["version"], previous["version"])

    def test_failed_update_preserves_previous_version(self):
        self.make("sale-a", 19001)
        previous = manager.lookup("sale-a")
        with patch.object(manager, "latest_image", return_value=dict(previous, image="bad", version="bad")), \
                patch.object(manager, "compose", side_effect=manager.DockerError("failed")):
            with self.assertRaises(manager.DockerError):
                manager.execute(dict(action="update", slug="sale-a"))
        self.assertEqual(manager.lookup("sale-a"), previous)

    def test_legacy_deployment_pins_installed_image(self):
        self.make("sale-a", 19001)
        sites = manager.read_registry()
        del sites["sale-a"]["image"], sites["sale-a"]["version"]
        manager.save_registry(sites)
        digest = "a" * 64
        responses = [CompletedProcess([], 0, out, "") for out in ("container", "sha256:" + digest, "")]
        with patch.object(manager, "docker", side_effect=responses), \
                patch.object(manager, "compose", return_value=CompletedProcess([], 0, '{"ready":true,"slug":"sale-a"}')):
            manager.execute(dict(action="start", slug="sale-a"))
        self.assertEqual(manager.lookup("sale-a")["image"], "ticketing-site:id-" + digest)

    def test_remote_probe_does_not_hold_registry_lock(self):
        def probe(context, args):
            with (manager.STATE / "registry.lock").open("a") as handle:
                manager.fcntl.flock(handle, manager.fcntl.LOCK_EX | manager.fcntl.LOCK_NB)
            return CompletedProcess(args, 0, "", "")
        with patch.object(manager, "docker", side_effect=probe) as docker:
            manager.register(dict(slug="remote", name="Remote", template="goods", context="host",
                                  url="https://example.org", password="password"))
            self.assertTrue(docker.called)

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

    def test_local_default_and_custom_operator_password_on_first_start_only(self):
        cases = [({}, "admin"), ({"password": ""}, "admin"),
                 ({"url": "http://localhost:19212", "password": "admin"}, "admin"),
                 ({"password": "my-password"}, "my-password")]
        for i, (fields, expected) in enumerate(cases):
            with self.subTest(i=i):
                self.calls.clear()
                slug = f"local-{i}"
                manager.execute(dict(action="create", name=slug, slug=slug, template="goods", **fields))
                first, final = [env for _, args, env in self.calls if "up" in args]
                self.assertEqual(first["SITE_ADMIN_PASSWORD"], expected)
                self.assertEqual(first["SITE_LOCAL_ADMIN"], str(expected == "admin").lower())
                self.assertEqual(first["SITE_DEMO"], "false")
                self.assertNotIn("admin_password", manager.lookup(slug))
                self.assertEqual(final["SITE_ADMIN_PASSWORD"], "")
                self.assertEqual(final["SITE_LOCAL_ADMIN"], "false")

    def test_only_local_default_can_be_short_or_omitted(self):
        for destination in [
            {"context": "remote", "url": "http://127.0.0.1:8180"},
            {"bind": "0.0.0.0", "url": "http://localhost"},
            {"url": "https://localhost.example"},
        ]:
            for password in ("", "admin"):
                with self.subTest(destination=destination, password=password), self.assertRaises(manager.ManagerError):
                    manager.register(dict(name="Market", slug="market", template="goods", password=password, **destination))
        for password in ("test", "ADMIN", "        "):
            with self.assertRaises(manager.ManagerError):
                manager.register(dict(name="Market", slug="market", template="goods", password=password))
        self.assertFalse(self.calls)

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

from datetime import datetime, timezone
import json
import subprocess
import threading
import unittest
from unittest.mock import patch

import site_health as health


START = "2026-12-15T16:01:01.944614444Z"
SECRET = "private-registry-key"


class SiteHealthTest(unittest.TestCase):
    def setUp(self):
        self.site = dict(context="remote-a", slug="hall-a", db_password=SECRET)
        self.rows = {name: f"{name}|id-{name}|running|true|{START}|healthy"
                     for name in health.SERVICES}
        self.replies = {
            "app": '{"ready":true,"slug":"hall-a"}',
            "db": "1|17.12|10|100|9508531",
            "redis": "PONG\n# Memory\nused_memory:1234567\nused_memory_rss:9999999\n42",
        }
        self.commands = []
        self.parallel = None
        self.enterContext(patch.object(health.subprocess, "run", side_effect=self.run_docker))

    def test_visitor_probe_is_local_only_and_checks_identity(self):
        deadline = health.time.monotonic() + 5
        site = dict(self.site, context="default", bind="127.0.0.1", port=8190, url="http://127.0.0.1:8190")
        with patch.object(health.http.client, "HTTPConnection") as connect:
            for external in (dict(site, context="remote"), dict(site, url="https://example.org"),
                             dict(site, url="http://127.0.0.1:8191")):
                self.assertIn("확인 불가", health.visitor_address(external, "healthy", deadline))
            connect.assert_not_called()
            response = connect.return_value.getresponse.return_value
            response.status = 200
            response.read.return_value = b'{"ready":true,"slug":"other"}'
            self.assertIn("실패", health.visitor_address(site, "healthy", deadline))
            response.read.return_value = b'{"ready":true,"slug":"hall-a"}'
            self.assertIn("서버 응답 확인", health.visitor_address(site, "healthy", deadline))

    def run_docker(self, command, **options):
        self.commands.append(command)
        self.assertEqual(command[:3], ["docker", "--context", "remote-a"])
        self.assertNotIn(SECRET, str(command))
        self.assertGreater(options["timeout"], 0)
        self.assertLessEqual(options["timeout"], 9)
        self.assertEqual(options["stderr"], subprocess.DEVNULL)
        if command[3] == "ps":
            self.assertIn("label=com.docker.compose.project=ticketing-site-hall-a", command)
            output = "\n".join("id-" + name for name in self.rows)
        elif command[3] == "container":
            self.assertEqual(command[4:6], ["inspect", "--format"])
            self.assertNotIn(".Env", command[6])
            self.assertNotIn(".Log", command[6])
            output = "\n".join(self.rows.values())
        else:
            self.assertEqual(command[3], "exec")
            if self.parallel:
                self.parallel.wait(timeout=3)
            name = next(arg[3:] for arg in command if arg.startswith("id-"))
            if name == "redis":
                self.assertEqual(options["input"], "PING\nINFO memory\nDBSIZE\n")
            if name == "db":
                self.assertIn("SELECT 1", command[-1])
                self.assertIn("default_transaction_read_only=on", " ".join(command))
            output = self.replies[name]
            if isinstance(output, Exception):
                raise output
        return subprocess.CompletedProcess(command, 0, output)

    def snapshot(self):
        result = health.inspect_site(self.site)
        self.assertNotIn(SECRET, json.dumps(result))
        self.assertEqual(datetime.fromisoformat(result["checkedAt"]).tzinfo, timezone.utc)
        return result

    def test_parallel_checks_correct_context_and_measurements(self):
        self.parallel = threading.Barrier(3)
        result = self.snapshot()
        for name in health.SERVICES:
            self.assertEqual(result[name]["state"], "healthy")
            self.assertTrue(result[name]["running"])
            self.assertEqual(result[name]["startedAt"], START)
            self.assertIsInstance(result[name]["latencyMs"], int)
        self.assertEqual(result["db"]["version"], "17.12")
        self.assertEqual(result["db"]["connections"], 10)
        self.assertEqual(result["db"]["maxConnections"], 100)
        self.assertEqual(result["db"]["sizeBytes"], 9508531)
        self.assertEqual(result["redis"]["memoryBytes"], 1234567)
        self.assertEqual(result["redis"]["keys"], 42)

    def test_app_running_but_database_not_ready(self):
        self.replies["app"] = subprocess.CalledProcessError(22, SECRET)
        self.rows["db"] = f"db|id-db|exited|false|{START}|unhealthy"
        result = self.snapshot()
        self.assertTrue(result["app"]["running"])
        self.assertEqual(result["app"]["state"], "unhealthy")
        self.assertEqual(result["db"]["state"], "stopped")
        self.assertFalse(result["db"]["running"])
        self.assertIsNone(result["db"]["sizeBytes"])
        self.assertEqual(result["redis"]["state"], "healthy")
        self.assertEqual(sum(c[3] == "exec" for c in self.commands), 2)

    def test_wrong_site_failed_sql_and_optional_redis_statistics(self):
        self.replies.update(app='{"ready":true,"slug":"hall-b"}', db=SECRET,
                            redis=f"PONG\nNOPERM {SECRET}\nNOPERM {SECRET}")
        result = self.snapshot()
        self.assertEqual(result["app"]["state"], "unhealthy")
        self.assertEqual(result["db"]["state"], "unhealthy")
        self.assertEqual(result["redis"]["state"], "healthy")
        self.assertIsNone(result["redis"]["memoryBytes"])
        self.assertIsNone(result["redis"]["keys"])

    def test_new_application_container_before_first_health_check(self):
        self.rows["app"] = 'app|id-app|created|false|0001-01-01T00:00:00Z|'
        result = self.snapshot()
        self.assertEqual(result["app"]["state"], "starting")
        self.assertIsNone(result["app"]["startedAt"])
        self.assertEqual(result["db"]["state"], "healthy")
        self.assertEqual(result["redis"]["state"], "healthy")

    def test_starting_cannot_mask_unrelated_probe_errors(self):
        self.rows["app"] = self.rows["app"].replace("healthy", "starting")
        self.replies.update(app='{"ready":false}', db=subprocess.TimeoutExpired(SECRET, 3), redis=SECRET)
        result = self.snapshot()
        self.assertEqual(result["app"]["state"], "starting")
        self.assertEqual(result["db"]["state"], "unknown")
        self.assertEqual(result["redis"]["state"], "unhealthy")

    def test_missing_containers_are_distinct_from_host_errors(self):
        self.rows.clear()
        result = self.snapshot()
        self.assertTrue(all(result[name]["state"] == "missing" for name in health.SERVICES))
        self.assertEqual(len(self.commands), 1)
        for error in (OSError(SECRET), subprocess.TimeoutExpired(SECRET, 3),
                      subprocess.CalledProcessError(1, SECRET)):
            with patch.object(health.subprocess, "run", side_effect=error):
                result = self.snapshot()
                self.assertTrue(all(result[name]["state"] == "unknown" for name in health.SERVICES))


if __name__ == "__main__":
    unittest.main()

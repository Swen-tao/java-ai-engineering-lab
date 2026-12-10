"""Regression checks for evidence validation; external Maven/Java are simulated."""
import contextlib
import importlib.util
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch


class VerifyEvidenceTest(unittest.TestCase):
    def run_fixture(self, *, skipped=0, smoke=True, status="SHIPPED"):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            module = root / "module"
            (module / "scripts").mkdir(parents=True)
            outside = root / "outside"
            outside.mkdir()
            spec = importlib.util.spec_from_file_location("verify_under_test", Path(__file__).with_name("verify.py"))
            verify = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(verify)
            verify.__file__ = str(module / "scripts" / "verify.py")

            def simulated_process(command, cwd, env, **kwargs):
                self.assertNotIn("OPENAI_API_KEY", env)
                self.assertNotIn("LAB_ALLOW_LIVE_API", env)
                if "verify" in command:
                    reports = Path(cwd) / "target" / "surefire-reports"
                    reports.mkdir(parents=True)
                    (reports / "TEST-fixture.xml").write_text(
                        f'<testsuite name="fixture" tests="29" failures="0" errors="0" skipped="{skipped}"/>')
                    (reports.parent / "agent-context-lab-0.1.0-SNAPSHOT.jar").touch()
                if "-jar" in command and smoke:
                    path = Path(next(a.split("=", 1)[1] for a in command if a.startswith("--lab.evidence-dir=")))
                    if not path.is_absolute():
                        path = Path(cwd) / path
                    run = path / "fixture-startup"
                    run.mkdir(parents=True)
                    (run / "run.json").write_text(json.dumps({"mode": "OFFLINE_TOOL_CHECK", "success": True,
                        "realModelVerified": False, "result": {"modelCalls": 0, "toolCalls": 1}}))
                    (run / "request-response.json").write_text(json.dumps({"toolResult": {
                        "orderId": "A1001", "status": status, "description": "已发货"}}))
                return subprocess.CompletedProcess(command, 0, 'fixture Java/Maven output\n')

            previous = Path.cwd()
            try:
                os.chdir(outside)
                with patch.object(sys, "argv", ["verify.py", "--evidence-dir", "reports"]), \
                     patch.object(subprocess, "run", simulated_process), \
                     patch.object(verify.platform, "platform", return_value="fixture OS"), \
                     patch.dict(os.environ, {"OPENAI_API_KEY": "fake-key", "LAB_ALLOW_LIVE_API": "true"}), \
                     contextlib.redirect_stdout(io.StringIO()):
                    code = verify.main()
                run = next((outside / "reports").iterdir())
                saved = json.loads((run / "metrics.json").read_text())
                startup_exists = bool(list((run / "offline-startup").glob("*/run.json")))
                return code, saved, startup_exists
            finally:
                os.chdir(previous)

    def test_relative_evidence_path_remains_at_callers_location(self):
        code, saved, startup_exists = self.run_fixture()
        self.assertEqual(0, code)
        self.assertTrue(saved["success"])
        self.assertTrue(startup_exists)

    def test_all_skipped_tests_are_not_a_pass(self):
        code, saved, _ = self.run_fixture(skipped=29)
        self.assertEqual(1, code)
        self.assertFalse(saved["success"])

    def test_exit_zero_without_startup_evidence_is_not_a_pass(self):
        code, saved, _ = self.run_fixture(smoke=False)
        self.assertEqual(1, code)
        self.assertFalse(saved["success"])

    def test_wrong_order_fact_is_not_a_pass(self):
        code, saved, _ = self.run_fixture(status="CANCELLED")
        self.assertEqual(1, code)
        self.assertFalse(saved["success"])


if __name__ == "__main__":
    unittest.main()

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


JUNIT_BASELINE = 115


class VerifyEvidenceTest(unittest.TestCase):
    def run_fixture(self, *, skipped=0, smoke=True, status="SHIPPED", change=None,
                    report=None, python_output="Ran 10 tests in 0.1s\n\nOK\n", maven_version=0,
                    junit_count=JUNIT_BASELINE):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            module = root / "module"
            (module / "scripts").mkdir(parents=True)
            sources = module / "src/test/java/lab"
            sources.mkdir(parents=True)
            (sources / "FixtureTest.java").touch()
            outside = root / "outside"
            outside.mkdir()
            spec = importlib.util.spec_from_file_location("verify_under_test", Path(__file__).with_name("verify.py"))
            verify = importlib.util.module_from_spec(spec)
            spec.loader.exec_module(verify)
            verify.__file__ = str(module / "scripts" / "verify.py")

            def simulated_process(command, cwd, env, **kwargs):
                self.assertNotIn("OPENAI_API_KEY", env)
                self.assertNotIn("LAB_ALLOW_LIVE_API", env)
                if "unittest" in command:
                    return subprocess.CompletedProcess(command, 0, python_output)
                if command[0] in ("mvn", "mvn.cmd") and "-version" in command:
                    return subprocess.CompletedProcess(command, maven_version, "fixture Maven\n")
                if "verify" in command:
                    reports = Path(cwd) / "target" / "surefire-reports"
                    reports.mkdir(parents=True)
                    cases = "".join(f'<testcase name="t{i}" classname="lab.FixtureTest">'
                                    + ("<skipped/>" if i < skipped else "") + "</testcase>" for i in range(junit_count))
                    xml = (f'<testsuite name="lab.FixtureTest" tests="{junit_count}" failures="0" errors="0" skipped="{skipped}">'
                           f'<properties/>{cases}</testsuite>')
                    file = reports / "TEST-lab.FixtureTest.xml"
                    file.write_text(xml, encoding="utf-8")
                    if report:
                        report(file, xml, sources)
                    (reports.parent / "agent-context-lab-0.1.0-SNAPSHOT.jar").touch()
                if "-jar" in command and smoke:
                    path = Path(next(a.split("=", 1)[1] for a in command if a.startswith("--lab.evidence-dir=")))
                    if not path.is_absolute():
                        path = Path(cwd) / path
                    trace = "7a54098d-a785-4ef4-ae5b-73d236427a95"
                    run = path / ("fixture-" + trace)
                    run.mkdir(parents=True)
                    mode = "OFFLINE_TOOL_CHECK"
                    result = dict(traceId=trace, success=True, errorType=None, modelCalls=0, toolCalls=1)
                    records = {
                        "run-start": dict(mode=mode, runtimeTraceId=trace, state="STARTED", model=None),
                        "run": dict(mode=mode, traceId=trace, success=True, errorType=None, provider=None, model=None,
                                    realModelVerified=False, result=dict(result, steps=[],
                                        tokens=dict(input=None, output=None, total=None))),
                        "metrics": dict(result, mode=mode, iterations=0, inputTokens=None, outputTokens=None,
                                        totalTokens=None, costUsd=None),
                        "request-response": dict(mode=mode, traceId=trace, steps=[],
                            toolRequest=dict(name="lookupOrder", arguments=dict(orderId="A1001")),
                            toolResult=dict(orderId="A1001", status=status, description="已发货")),
                    }
                    if change:
                        change(records)
                    for name, record in records.items():
                        (run / (name + ".json")).write_text(json.dumps(record), encoding="utf-8")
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
                saved = json.loads((run / "metrics.json").read_text(encoding="utf-8"))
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
        code, saved, _ = self.run_fixture(skipped=JUNIT_BASELINE)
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

    def test_inconsistent_startup_is_rejected(self):
        for path, value in [
            ("run-start.runtimeTraceId", "other"), ("run.result.traceId", "other"),
            ("metrics.traceId", "other"), ("request-response.traceId", "other"),
            ("request-response.mode", "SCRIPTED_TEST"),
            ("request-response.toolRequest.arguments.orderId", "A1002"),
            ("run.result.success", False), ("metrics.modelCalls", 1),
            ("run-start.model", "unexpected"), ("run.provider", "unexpected"), ("run.model", "unexpected"),
            ("metrics.iterations", 1), ("metrics.iterations", False),
            ("run.result.modelCalls", False), ("run.result.toolCalls", True),
            ("run.result.toolCalls", 1.0),
        ]:
            def mutate(records):
                keys = path.split(".")
                for key in keys[:-1]:
                    records = records[key]
                records[keys[-1]] = value

            with self.subTest(path=path, value=value):
                code, saved, _ = self.run_fixture(change=mutate)
                self.assertEqual(1, code)
                self.assertFalse(saved["smoke_evidence_verified"])

    def test_one_uncollected_junit_case_fails_even_with_consistent_xml(self):
        code, saved, _ = self.run_fixture(junit_count=JUNIT_BASELINE - 1)
        self.assertEqual(JUNIT_BASELINE - 1, saved["tests"]["tests"])
        self.assertEqual(1, code)
        self.assertFalse(saved["success"])
        self.assertTrue(saved["junit_evidence_errors"])

    def test_offline_usage_requires_explicit_nulls(self):
        for section, fields in (("metrics", ("inputTokens", "outputTokens", "totalTokens", "costUsd")),
                                ("tokens", ("input", "output", "total"))):
            for field in fields:
                for value in (0.01 if field == "costUsd" else 1, False, "missing"):
                    def change(records):
                        target = records["metrics"] if section == "metrics" else records["run"]["result"]["tokens"]
                        if value == "missing":
                            del target[field]
                        else:
                            target[field] = value

                    with self.subTest(section=section, field=field, value=value):
                        code, saved, _ = self.run_fixture(change=change)
                        self.assertEqual(1, code)
                        self.assertFalse(saved["smoke_evidence_verified"])

    def test_incomplete_surefire_reports_leave_failed_metrics(self):
        for label, edit in [
            ("missing suite", lambda f, xml, src: (src / "MissingTest.java").touch()),
            ("duplicate suite", lambda f, xml, src: f.with_name("TEST-copy.xml").write_text(xml)),
            ("duplicate case", lambda f, xml, src: f.write_text(xml.replace('name="t1"', 'name="t0"'))),
            ("inflated", lambda f, xml, src: f.write_text(xml.replace(f'tests="{JUNIT_BASELINE}"',
                                                                      f'tests="{JUNIT_BASELINE + 1}"'))),
            ("truncated", lambda f, xml, src: f.write_text(xml[:-1])),
            ("missing count", lambda f, xml, src: f.write_text(xml.replace('errors="0"', ""))),
            ("invalid count", lambda f, xml, src: f.write_text(xml.replace(f'tests="{JUNIT_BASELINE}"', 'tests="?"'))),
            ("hidden skip", lambda f, xml, src: f.write_text(xml.replace("</testcase>", "<skipped/></testcase>", 1))),
            ("hidden failure", lambda f, xml, src: f.write_text(xml.replace("</testcase>", "<failure/></testcase>", 1))),
        ]:
            with self.subTest(label=label):
                code, saved, _ = self.run_fixture(report=edit)
                self.assertEqual(1, code)
                self.assertFalse(saved["success"])
                self.assertTrue(saved["junit_evidence_errors"])

    def test_python_zero_exit_still_requires_complete_results(self):
        for output in ("", "Ran 0 tests in 0s\nOK", "Ran 1 test in 0s\nOK", "Ran 7 tests in 0s\nOK",
                       "Ran 8 tests in 0s\nOK (skipped=1)", "Ran 9 tests in 0s\nOK",
                       "Ran 10 tests in 0s\nOK (skipped=1)"):
            with self.subTest(output=output):
                code, saved, _ = self.run_fixture(python_output=output)
                self.assertEqual(1, code)
                self.assertFalse(saved["success"])
                self.assertFalse(saved["python_tests_verified"])

    def test_failed_maven_version_is_not_a_pass(self):
        code, saved, _ = self.run_fixture(maven_version=1)
        self.assertEqual(1, code)
        self.assertFalse(saved["success"])


if __name__ == "__main__":
    unittest.main()

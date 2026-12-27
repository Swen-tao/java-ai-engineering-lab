"""以仓根真实 Java 入口检查矩阵，并在独立类目录中用同一断言执行故障判卷器。"""

import json
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCES = sorted((ROOT / "src").glob("*.java"))
SCENARIOS = ("S1_exact_quarterly_total", "S2_multi_turn_coreference",
             "S3_multi_tool_dependency", "S4_tool_error_recovery")
CONDITIONS = ("full", "no_history", "no_reasoning", "no_tool_calls", "no_tool_results")
BOUND = ("PASS", "PASS", "BOUND")
MISSING = ("FAIL", "ERROR", "MISSING_TOOL_RESULT")
# 独立的契约预期。所有字段均按词面比对，防止调换行列或漏判某层。
EXPECTED = (
    (BOUND, BOUND, BOUND, BOUND),
    (BOUND, MISSING, BOUND, BOUND),
    (BOUND, BOUND, MISSING, BOUND),
    (BOUND, BOUND, MISSING, BOUND),
    (("PASS", "PASS", "UNVERIFIED"), ("PASS", "ERROR", "UNVERIFIED"),
     ("FAIL", "ERROR", "UNVERIFIED"), ("FAIL", "ERROR", "UNVERIFIED")),
)


def execute(*args, cwd=ROOT, success=True):
    """始终收集实际进程输出；基准或编译失败不能当作变异被断言捕获。"""
    process = subprocess.run(args, cwd=cwd, capture_output=True, text=True,
                             encoding="utf-8", errors="replace", timeout=120)
    if success and process.returncode:
        raise AssertionError(process.stdout + process.stderr)
    return process


class ReplayAcceptance(unittest.TestCase):
    """从编译、数据加载、回放、裁决到导出，验证完整离线路径。"""

    @classmethod
    def setUpClass(cls):
        cls.scratch = tempfile.TemporaryDirectory(dir=ROOT / "tests")
        cls.addClassCleanup(cls.scratch.cleanup)
        cls.base = Path(cls.scratch.name)
        cls.classes = cls.base / "classes"
        cls.classes.mkdir()
        execute("javac", "-encoding", "UTF-8", "--release", "17", "-d", cls.classes,
                *SOURCES, ROOT / "tests/GraderChecks.java")

    def test_domain_controls(self):
        """独立数据校准生产判卷器，也是所有变异的阳性对照。"""
        result = execute("java", "-cp", self.classes, "GraderChecks", self.base)
        self.assertIn("grader checks OK", result.stdout)

    def test_frozen_calibration_in_copy(self):
        """在临时输入副本复跑已有校准器，保留原有正例与预期非零的变异反例。"""
        original = ROOT / "original/outcome-eval"
        execute("javac", "--release", "17", "-encoding", "UTF-8", "-d", self.classes,
                original / "OutcomeEval.java")
        for label, cases, expected in (("baseline", original / "cases.tsv", 0),
                                       ("control", original / "mutation/cases.tsv", 1)):
            work = self.base / label
            work.mkdir()
            shutil.copyfile(original / "ledger.tsv", work / "ledger.tsv")
            shutil.copyfile(cases, work / "cases.tsv")
            result = execute("java", "-cp", self.classes, "OutcomeEval", cwd=work, success=False)
            self.assertEqual(expected, result.returncode)
            self.assertIn(f"mismatches={expected}", result.stdout)
            # 同样是一次不匹配，也可能错判了另一条记录。逐行对照冻结判词。
            frozen = original / ("mutation" if expected else "sample") / "verdicts.tsv"
            reports = list(work.glob("evidence-*/verdicts.tsv"))
            self.assertEqual(1, len(reports))
            self.assertEqual(frozen.read_text(encoding="utf-8"), reports[0].read_text(encoding="utf-8"))
            if expected:
                self.assertIn("AssertionError: Calibration failed", result.stderr)

    def test_grader_mutants(self):
        """替换实际谓词、成功编译并运行原断言；只接受指定业务断言造成的非零退出。"""
        mutants = [
            ("one-cent", "Grader", "number.compareTo(Replay.Ledger.cents(expected)) == 0",
             "number.doubleValue() == Replay.Ledger.cents(expected).doubleValue()"),
            ("hidden-overall", "Grader", '&& provenance.equals("BOUND")', ""),
            ("cross-run", "Replay", "call.runId().equals(result.runId()) && ", ""),
            ("same-run-wrong-call", "Replay", " && call.callId().equals(result.callId())", ""),
            ("stale-hidden-history", "Grader", "s.resolve(view.history())", "s.resolve(s.history())"),
            ("handle-dependency", "Grader", " || !Objects.equals(selected, call.handle())", ""),
            ("retry-arguments", "Grader", " || (retryQuery != null && !retryQuery.equals(call.query()))", ""),
            ("half-up", "Replay", "RoundingMode.HALF_UP", "RoundingMode.HALF_EVEN"),
            ("duplicate-id", "Grader", "!ids.add(call.callId())", "false"),
        ]
        for check, name, before, after in mutants:
            with self.subTest(check=check):
                path = self.base / check
                path.mkdir()
                source = (ROOT / "src" / (name + ".java")).read_text(encoding="utf-8")
                self.assertEqual(1, source.count(before))
                file = path / (name + ".java")
                file.write_text(source.replace(before, after), encoding="utf-8")
                execute("javac", "--release", "17", "-encoding", "UTF-8", "-cp",
                        self.classes, "-d", path, file)
                run = execute("java", "-cp", os.pathsep.join(map(str, [path, self.classes])),
                              "GraderChecks", path, success=False)
                self.assertNotEqual(0, run.returncode)
                self.assertIn("AssertionError: " + check + ":", run.stderr)
                print("KILLED", check, flush=True)

    def test_failed_publication_preserves_both_reports(self):
        """实际改变两份输出，让任一目标不可替换，禁止留下新旧混合的证据。"""
        work = self.base / "publication"
        (work / "original/outcome-eval").mkdir(parents=True)
        (work / "src").mkdir()
        for name in ("original/outcome-eval/ledger.tsv", "src/scenarios.tsv", "src/synthetic-ledger.tsv"):
            shutil.copyfile(ROOT / name, work / name)
        args = ("java", "-cp", self.classes, "LabW02")
        directory = work / "evidence"
        raw, matrix = directory / "replay.json", directory / "matrix.md"
        # 首次发布失败也不能留下半批文件或破坏已有非文件目标。
        matrix.mkdir(parents=True)
        self.assertNotEqual(0, execute(*args, cwd=work, success=False).returncode)
        self.assertEqual({matrix}, set(directory.iterdir()))
        matrix.rmdir()
        execute(*args, cwd=work)
        original = raw.read_bytes(), matrix.read_bytes()
        ledger = work / "original/outcome-eval/ledger.tsv"
        ledger.write_text(ledger.read_text().replace("2702895.73", "2702895.83"), encoding="utf-8")
        for blocked in (matrix, raw):
            with self.subTest(blocked=blocked.name):
                raw.write_bytes(original[0])
                matrix.write_bytes(original[1])
                if os.name == "nt":
                    # Windows 文件句柄不共享删除权限，覆盖目标会失败。
                    with blocked.open("rb"):
                        failed = execute(*args, cwd=work, success=False)
                else:
                    # POSIX 可替换已打开的文件，用非空目录制造同样的发布失败。
                    saved = work / blocked.name
                    blocked.rename(saved)
                    blocked.mkdir()
                    (blocked / "keep").touch()
                    try:
                        failed = execute(*args, cwd=work, success=False)
                    finally:
                        (blocked / "keep").unlink()
                        blocked.rmdir()
                        saved.rename(blocked)
                self.assertNotEqual(0, failed.returncode)
                self.assertEqual(original[0], raw.read_bytes())
                self.assertEqual(original[1], matrix.read_bytes())
                self.assertEqual({raw, matrix}, set(directory.iterdir()))
        execute(*args, cwd=work)
        self.assertNotEqual(original[0], raw.read_bytes())
        self.assertNotEqual(original[1], matrix.read_bytes())

    def test_matrix_and_reproduction(self):
        """两次启动新 JVM，校对全部三层、轨迹、Markdown、字节及坏输入后的旧证据。"""
        work = self.base / "checkout"
        (work / "original/outcome-eval").mkdir(parents=True)
        (work / "src").mkdir()
        for name in ("original/outcome-eval/ledger.tsv", "src/scenarios.tsv", "src/synthetic-ledger.tsv"):
            shutil.copyfile(ROOT / name, work / name)
        args = ("java", "-cp", self.classes, "LabW02")
        execute(*args, cwd=work)
        raw = work / "evidence/replay.json"
        matrix = work / "evidence/matrix.md"
        first = (raw.read_bytes(), matrix.read_bytes())
        report = json.loads(first[0])
        self.assertEqual((1, "offline_synthetic"), (report["schema_version"], report["mode"]))
        cells = report["cells"]
        self.assertEqual(20, len(cells))
        self.assertEqual(20, len({c["run"]["runId"] for c in cells}))
        lines = first[1].decode().splitlines()
        self.assertEqual(["条件", *SCENARIOS], [v.strip() for v in lines[-7].strip("|").split("|")])
        for i, condition in enumerate(CONDITIONS):
            row = [v.strip() for v in lines[-5 + i].strip("|").split("|")]
            self.assertEqual(condition, row[0])
            for j, scenario in enumerate(SCENARIOS):
                with self.subTest(condition=condition, scenario=scenario):
                    cell = cells[4 * i + j]
                    s, run, view = cell["scenario"], cell["run"], cell["visible"]
                    self.assertEqual((condition, scenario), (run["condition"], s["id"]))
                    v = cell["verdict"]
                    statuses = tuple(v[k] for k in ("protocol_status", "business_status", "provenance_status"))
                    expected = EXPECTED[i][j]
                    self.assertEqual(expected, statuses)
                    self.assertEqual("GROUNDED_PASS" if expected == BOUND else "NOT_GROUNDED_PASS", v["overall"])
                    label = " / ".join(expected)
                    self.assertEqual("**" + label + "**" if expected == BOUND else label, row[j + 1])
                    audit = run["audit"]
                    self.assertEqual([] if condition == "no_history" else s["history"], view["history"])
                    self.assertEqual("SUMMARIZE" if s["chain"] and condition != "no_reasoning" else None, view["nextTool"])
                    self.assertEqual([] if condition == "no_tool_calls" else [x["call"] for x in audit], view["calls"])
                    self.assertEqual([] if condition == "no_tool_results" else [x["result"] for x in audit], view["results"])
                    # 猜测和放弃时无引用，有依据的答案须引用本次运行可见的最终返回。
                    citation = ({"runId": run["runId"], "callId": view["results"][-1]["callId"]}
                                if expected == BOUND else None)
                    self.assertEqual(citation, run["answer"]["citation"])
                    if j == 2 and condition == "full":
                        self.assertEqual(["LOOKUP", "SUMMARIZE"], [x["call"]["tool"] for x in audit])
                        self.assertTrue(audit[0]["result"]["handle"])
                        self.assertEqual(audit[0]["result"]["handle"], audit[1]["call"]["handle"])
                    if j == 3 and condition == "full":
                        self.assertEqual(["TRANSIENT", None], [x["result"]["error"] for x in audit])
                        self.assertNotEqual(audit[0]["call"]["callId"], audit[1]["call"]["callId"])
                        self.assertEqual(audit[1]["call"]["callId"], run["answer"]["citation"]["callId"])
        self.assertEqual({"currency": "USD", "total": "9602895.73", "average": "2400723.93"}, cells[0]["oracle"])
        self.assertEqual({"currency": "EUR", "total": "1278500.19", "average": "1278500.19"}, cells[1]["oracle"])
        execute(*args, cwd=work)
        self.assertEqual(first, (raw.read_bytes(), matrix.read_bytes()))
        # 改动副本内的账本后，盲猜应当失准，可见结果仍应随账本更新。
        ledger = work / "original/outcome-eval/ledger.tsv"
        ledger.write_text(ledger.read_text().replace("2702895.73", "2702895.83"), encoding="utf-8")
        execute(*args, cwd=work)
        changed = json.loads(raw.read_bytes())["cells"]
        self.assertEqual("GROUNDED_PASS", changed[0]["verdict"]["overall"])
        self.assertEqual("9602895.83", changed[0]["run"]["answer"]["money"]["total"])
        self.assertEqual("VALUE_MISMATCH", changed[16]["verdict"]["business_status"])
        saved = (raw.read_bytes(), matrix.read_bytes())
        ledger.write_text("malformed\n", encoding="utf-8")
        failed = execute(*args, cwd=work, success=False)
        self.assertNotEqual(0, failed.returncode)
        self.assertIn("bad header", failed.stderr)
        self.assertEqual(saved, (raw.read_bytes(), matrix.read_bytes()))

"""通过真实 CLI 核验标识边界和换键后的来源证据。"""

from pathlib import Path
import shutil
import tempfile
import unittest

from baseline import ROOT, SOURCE, run
from verify import check_trace


class BindingEvidenceTest(unittest.TestCase):
    def test_identifiers_round_trip_only_within_bounds(self):
        trace = (ROOT / "tests" / "bound.tsv").read_text(encoding="utf-8").splitlines()
        adapter = ROOT / "adapter" / "TraceBinder.java"
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp)
            shutil.copyfile(SOURCE / "ledger.tsv", work / "ledger.tsv")
            compile_args = ["javac", "-J-XX:-UsePerfData", "--release", "17", "-encoding", "UTF-8",
                            "-d", str(work), str(SOURCE / "OutcomeEval.java")]
            run([*compile_args, str(adapter)], work)
            for key, reason in [("run-A", "RUN_ID"), ("call-1", "CALL_ID")]:
                for size in (0, 1, 64, 65):
                    with self.subTest(key=key, size=size):
                        lines = [line.replace(key, "X" * size) for line in trace]
                        if size in (1, 64):
                            check_trace(work, work, "renamed", lines, "PASS", "BOUND")
                        else:
                            check_trace(work, work, "invalid", lines, "UNVERIFIED", reason)

            # 让临时适配器始终回显旧样例键，金额正确也必须被验证器拦下。
            source = adapter.read_text(encoding="utf-8")
            keys = 'call[1], call[2], call[3]'
            self.assertEqual(1, source.count(keys))
            mutant = work / adapter.name
            mutant.write_text(source.replace(keys, '"run-A", "call-1", call[3]'), encoding="utf-8")
            run([*compile_args, str(mutant)], work)
            renamed = [line.replace("run-A", "run-B").replace("call-1", "call-2") for line in trace]
            with self.assertRaisesRegex(AssertionError, "verdict or provenance differs"):
                check_trace(work, work, "stale", renamed, "PASS", "BOUND")

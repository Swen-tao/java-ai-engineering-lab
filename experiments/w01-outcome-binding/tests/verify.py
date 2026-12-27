"""复跑冻结基线，再通过适配器的真实文件入口验证合成轨迹。仅依赖 Python 标准库和 JDK 17。"""

from pathlib import Path
import shutil
import tempfile

from baseline import EVIDENCE, ROOT, SOURCE, baseline, java_args, run


def check_trace(work: Path, classes: Path, name: str, lines: list[str], business: str, evidence: str) -> None:
    """通过同一个 CLI 断言核验正式适配器和故意放过错误答案的临时副本。"""
    trace_file = work / f"{name}.tsv"
    trace_file.write_text("\n".join(lines) + "\n", encoding="utf-8")
    output = run([*java_args(work), "-cp", str(classes), "TraceBinder", trace_file.name],
                 work, 0 if business == "PASS" else 1)
    bound = evidence == "BOUND"
    row = ["PASS" if bound else "FAIL", business, evidence]
    if bound:
        run_id, call_id = lines[1].split("\t")[1:3]
        row += [run_id, call_id, "quarterly_report"]
    else:
        row += ["-", "-", "-"]
    if output.splitlines()[-2:] != ["protocol\tbusiness\tevidence\trun_id\tcall_id\ttool_name", "\t".join(row)]:
        raise AssertionError(f"{name}: verdict or provenance differs")


def check_survivor_guard(work: Path, lines: list[str]) -> None:
    """在临时目录故意让 ANSWER_VALUE 变成 PASS，要求正常入口的变异断言失败。"""
    mutant = work / "survivor"
    mutant.mkdir()
    source = (ROOT / "adapter" / "TraceBinder.java").read_text(encoding="utf-8")
    judge = "OutcomeEval.judge(replay, oracle)"
    if source.count(judge) != 1:
        raise AssertionError("update the intentional mutant for this adapter")
    changed = source.replace(judge, judge + '.replace("ANSWER_VALUE", "PASS")')
    (mutant / "TraceBinder.java").write_text(changed, encoding="utf-8")
    run(["javac", "-J-XX:-UsePerfData", "--release", "17", "-encoding", "UTF-8", "-d", str(mutant),
         str(SOURCE / "OutcomeEval.java"), str(mutant / "TraceBinder.java")], work)
    try:
        check_trace(work, mutant, "survivor_guard", lines, "ANSWER_VALUE", "BOUND")
    except AssertionError as exc:
        if str(exc) != "expected exit 1, got 0":
            raise
        print(f"PASS survivor_guard (caught failing assertion: {exc})")
    else:
        raise AssertionError("test accepted a surviving mutation")


def adapter_tests(work: Path) -> None:
    """每个用例从相同正常轨迹独立变更一项，检查退出码、三列判词与可追溯键。"""
    run(["javac", "-J-XX:-UsePerfData", "--release", "17", "-encoding", "UTF-8",
         "-cp", str(work), "-d", str(work), str(ROOT / "adapter" / "TraceBinder.java")], work)
    shutil.copyfile(SOURCE / "ledger.tsv", work / "ledger.tsv")
    trace = (ROOT / "tests" / "bound.tsv").read_text(encoding="utf-8").splitlines()
    header, call, result, answer = trace
    cent_mutation = [header, call, result, answer.replace("2400723.93", "2400723.94")]
    cases = [
        ("bound", trace, "PASS", "BOUND"),
        ("cross_run", [header, call, result.replace("run-A", "run-B"), answer], "UNVERIFIED", "RUN_ID"),
        ("missing_call_id", [header, call, result.replace("call-1", ""), answer], "UNVERIFIED", "CALL_ID"),
        ("wrong_tool", [header, call, result.replace("quarterly_report", "order_lookup"), answer],
         "UNVERIFIED", "TOOL_NAME"),
        ("wrong_call_id", [header, call, result.replace("call-1", "call-2"), answer], "UNVERIFIED", "CALL_ID"),
        ("foreign_final", [header, call, result, answer.replace("run-A", "run-B")], "UNVERIFIED", "RUN_ID"),
        ("duplicate_result", [header, call, result, result, answer], "UNVERIFIED", "TRACE_SHAPE"),
        ("other_tool_pair", [line.replace("quarterly_report", "order_lookup") for line in trace],
         "UNVERIFIED", "TOOL_NAME"),
        ("empty_payload", [header, call, result.replace("S7,9602895.73,2400723.93", ""), answer],
         "UNVERIFIED", "PAYLOAD_SHAPE"),
        ("tool_cent", [header, call, result.replace("2400723.93", "2400723.94"), answer], "TOOL_VALUE", "BOUND"),
        ("answer_cent", cent_mutation, "ANSWER_VALUE", "BOUND"),
        ("trailing_zero", [header, call, result, answer + "0"], "PASS", "BOUND"),
    ]
    for name, lines, business, evidence in cases:
        check_trace(work, work, name, lines, business, evidence)
        print(f"PASS {name}")
    check_survivor_guard(work, cent_mutation)
    print(f"original=9 mutation=1 adapter={len(cases)} survivor_guard=1 fail=0 skip=0 not_run=0")


if __name__ == "__main__":
    EVIDENCE.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=EVIDENCE) as tmp:
        work = Path(tmp)
        baseline(work)
        adapter_tests(work)

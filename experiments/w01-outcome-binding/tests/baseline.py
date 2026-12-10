"""在隔离目录运行冻结的 Java 主入口，按行比对随包判卷表与账本 oracle。"""

from pathlib import Path
import os
import shutil
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / "original" / "outcome-eval"
EVIDENCE = ROOT / "evidence"
POLICY = ROOT / "tests" / "offline.policy"


def run(args: list[str], cwd: Path, expected: int = 0) -> str:
    """保留命令、合并的原始输出及退出码；非预期退出使整套验收失败。"""
    env = os.environ.copy()
    for key in ("JDK_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVAC_OPTIONS", "CLASSPATH"):
        env.pop(key, None)
    result = subprocess.run(args, cwd=cwd, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    output = result.stdout.decode("utf-8", errors="replace").replace("\r\n", "\n")
    print(f"$ {subprocess.list2cmdline(args)}\ncwd={cwd}")
    print(output, end="" if output.endswith("\n") else "\n")
    print(f"exit={result.returncode}", flush=True)
    if result.returncode != expected:
        raise AssertionError(f"expected exit {expected}, got {result.returncode}")
    return output


def java_args(work: Path) -> list[str]:
    """只授权 JVM 本地文件操作；工具链进程不授予套接字权限。"""
    return ["java", "-XX:-UsePerfData", "-Dfile.encoding=UTF-8", f"-Djava.io.tmpdir={work}",
            "-Djava.security.manager", f"-Djava.security.policy=={POLICY.as_uri()}"]


def baseline(work: Path) -> None:
    """编译原源码，验证九行基线、独立账本值及仅一行变异的具体失败。"""
    version = run(["java", "-XX:-UsePerfData", "-version"], work)
    compiler = run(["javac", "-J-XX:-UsePerfData", "-version"], work)
    if 'version "17' not in version or not compiler.startswith("javac 17"):
        raise RuntimeError("JDK 17 required")
    run(["javac", "-J-XX:-UsePerfData", "--release", "17", "-encoding", "UTF-8",
         "-d", str(work), str(SOURCE / "OutcomeEval.java")], work)
    for suite, case_dir, reference, exit_code in [
        ("original", SOURCE, SOURCE / "sample", 0),
        ("mutation", SOURCE / "mutation", SOURCE / "mutation", 1),
    ]:
        cwd = work / suite
        cwd.mkdir()
        shutil.copyfile(case_dir / "cases.tsv", cwd / "cases.tsv")
        shutil.copyfile(SOURCE / "ledger.tsv", cwd / "ledger.tsv")
        run([*java_args(cwd), "-cp", str(work), "OutcomeEval"], cwd, exit_code)
        [report] = cwd.glob("evidence-*")
        rows = (report / "verdicts.tsv").read_text().splitlines()
        if len(rows) != 10 or rows != (reference / "verdicts.tsv").read_text().splitlines():
            raise AssertionError(f"{suite}: verdicts differ")
        oracle = (report / "oracle.tsv").read_text().splitlines()
        if oracle != (SOURCE / "sample" / "oracle.tsv").read_text().splitlines():
            raise AssertionError(f"{suite}: oracle differs")
        print("oracle:", *oracle, sep="\n")
        if suite == "mutation" and rows[1].split("\t")[3:] != ["ANSWER_VALUE", "PASS", "false"]:
            raise AssertionError("one-cent mutation survived")


if __name__ == "__main__":
    EVIDENCE.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=EVIDENCE) as tmp:
        baseline(Path(tmp))

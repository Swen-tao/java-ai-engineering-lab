#!/usr/bin/env python3
"""Rebuild and test W01 with Maven offline, then retain actual command outputs.

Run from any directory. Dependencies must already have been downloaded once.
No model API call is made; live credentials are removed from child processes.
"""
import argparse
import datetime as dt
import json
import os
from pathlib import Path
import platform
import subprocess
import sys
import time
import uuid
import xml.etree.ElementTree as ET


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--maven", default="mvn.cmd" if os.name == "nt" else "mvn")
    parser.add_argument("--repo", help="Optional existing local Maven repository")
    parser.add_argument("--evidence-dir", type=Path)
    args = parser.parse_args()
    module = Path(__file__).resolve().parents[1]
    root = (args.evidence_dir or module.parent / "evidence" / "w01-agent-foundation").expanduser().resolve()
    now = dt.datetime.now(dt.timezone.utc)
    run = root / (now.strftime("%Y%m%dT%H%M%SZ") + "_verify_" + uuid.uuid4().hex[:8])
    run.mkdir(parents=True, exist_ok=False)
    env = dict(os.environ)
    # Default tests cannot inherit authorisation or credentials for a live run.
    for name in list(env):
        if name.startswith(("OPENAI_", "LAB_ALLOW_LIVE_API", "SPRING_AI_")):
            env.pop(name)
    java = str(Path(env["JAVA_HOME"]) / "bin" / ("java.exe" if os.name == "nt" else "java")) if env.get("JAVA_HOME") else "java"
    commands = []

    def execute(command, output_file):
        began = dt.datetime.now(dt.timezone.utc).isoformat()
        start = time.monotonic()
        try:
            process = subprocess.run(command, cwd=module, env=env, stdout=subprocess.PIPE,
                                     stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
            code, output = process.returncode, process.stdout
        except OSError as error:
            code, output = 127, f"EXECUTABLE_UNAVAILABLE: {type(error).__name__}\n"
        commands.append({"argv": command, "cwd": str(module), "started_at_utc": began,
                         "exit_code": code, "duration_seconds": round(time.monotonic() - start, 3)})
        (run / output_file).write_text(output, encoding="utf-8")
        return code, output

    java_code, java_version = execute([java, "-version"], "java-version.txt")
    execute([args.maven, "-version"], "maven-version.txt")
    python_test_code, _ = execute([sys.executable, "-m", "unittest", "discover", "-s", "scripts",
                                   "-p", "test_*.py", "-v"], "python-test-output.txt")
    command = [args.maven, "-o", "-B", "-ntp"]
    if args.repo:
        command.append("-Dmaven.repo.local=" + str(Path(args.repo).resolve()))
    command += ["clean", "verify"]
    build_code, _ = execute(command, "java-test-output.txt")
    suites = []
    if build_code == 0:
        reports = run / "surefire-reports"
        reports.mkdir()
        for report in sorted((module / "target" / "surefire-reports").glob("TEST-*.xml")):
            suite = ET.parse(report).getroot()
            suites.append({"name": suite.get("name"), **{key: int(suite.get(key, "0"))
                           for key in ("tests", "failures", "errors", "skipped")}})
            # XML properties can contain host configuration; retain test cases and results only.
            properties = suite.find("properties")
            if properties is not None:
                suite.remove(properties)
            ET.ElementTree(suite).write(reports / report.name, encoding="utf-8", xml_declaration=True)
    jar = module / "target" / "agent-context-lab-0.1.0-SNAPSHOT.jar"
    smoke_code = None
    if build_code == 0 and jar.is_file():
        smoke_code, _ = execute([java, "-Duser.timezone=UTC", "-jar", str(jar),
                                 "--lab.evidence-dir=" + str(run / "offline-startup")], "offline-startup-output.txt")
    smoke_verified = False
    try:
        saved_runs = list((run / "offline-startup").glob("*/run.json"))
        if len(saved_runs) == 1:
            saved = json.loads(saved_runs[0].read_text(encoding="utf-8"))
            trajectory = json.loads(saved_runs[0].with_name("request-response.json").read_text(encoding="utf-8"))
            smoke_verified = (saved["mode"] == "OFFLINE_TOOL_CHECK" and saved["success"] is True
                and saved["realModelVerified"] is False and saved["result"]["modelCalls"] == 0
                and saved["result"]["toolCalls"] == 1 and trajectory["toolResult"] == {
                    "orderId": "A1001", "status": "SHIPPED", "description": "已发货"})
    except (OSError, ValueError, KeyError, TypeError):
        pass
    totals = {key: sum(s[key] for s in suites) for key in ("tests", "failures", "errors", "skipped")}
    success = (java_code == 0 and build_code == 0 and smoke_code == 0 and smoke_verified and python_test_code == 0
               and totals["tests"] > 0 and not totals["failures"] and not totals["errors"] and not totals["skipped"])
    metadata = {"mode": "OFFLINE_VERIFICATION", "started_at_utc": now.isoformat(),
                "finished_at_utc": dt.datetime.now(dt.timezone.utc).isoformat(), "success": success,
                "build_exit_code": build_code, "smoke_exit_code": smoke_code,
                "smoke_evidence_verified": smoke_verified, "python_tests_exit_code": python_test_code,
                "tests": totals, "suites": suites, "real_model_status": "NOT_RUN",
                "real_model_calls": 0, "real_api_cost_usd": 0, "real_model_tokens": None,
                "model_latency_ms": None, "python_original_status": "NOT_RUN",
                "system": platform.platform(), "python": sys.version.split()[0]}
    (run / "metrics.json").write_text(json.dumps(metadata, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    (run / "commands.json").write_text(json.dumps(commands, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    (run / "commands.txt").write_text("\n".join(json.dumps(c["argv"], ensure_ascii=False)
                   + f"  # exit={c['exit_code']}" for c in commands) + "\n", encoding="utf-8")
    (run / "environment.md").write_text(
        f"# 实际验证环境\n\n- UTC: {now.isoformat()}\n- OS: {platform.platform()}\n"
        f"- Python: {sys.version.split()[0]}\n- Spring Boot: 4.2.0\n- Spring AI: 2.1.0\n"
        "- JUnit Jupiter: 5.14.5\n- Provider/Model: 未调用\n\n"
        "Java/Maven 的实际版本见相邻原始输出；主仓基线见交付包 BASELINE.json。\n\n```text\n"
        + java_version + "```\n", encoding="utf-8")
    (run / "original-experiment-output.json").write_text(json.dumps({
        "status": "NOT_RUN", "reason": "本轮仅Java子任务；原始Python真实模型实验未执行。"}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    (run / "conclusion.md").write_text(
        "# 实际验证结论\n\n"
        f"- 离线构建与确定性测试：{'PASS' if success else 'FAIL 或 BLOCKED，见原始输出'}。\n"
        f"- Tests: {totals['tests']}，failures: {totals['failures']}，errors: {totals['errors']}，skipped: {totals['skipped']}。\n"
        f"- 默认应用启动退出码：{smoke_code}；OFFLINE_TOOL_CHECK/A1001/零模型调用证据校验：{smoke_verified}。\n"
        f"- Python 证据收集脚本回归测试退出码：{python_test_code}。\n"
        "- 真实模型与原始 Python 实验：NOT_RUN；不能据此确认真实工具选择、模型质量或消融结论。\n"
        "- W01 整体未完成；本结果只验收 Java 离线工程基线。\n", encoding="utf-8")
    print(json.dumps({"success": success, "evidence": str(run), "tests": totals}, ensure_ascii=False))
    return 0 if success else 1


if __name__ == "__main__":
    raise SystemExit(main())

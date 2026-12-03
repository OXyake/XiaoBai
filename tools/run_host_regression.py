#!/usr/bin/env python3
"""Record host unittest commands, inventory, source hashes and raw output.

Each suite runs in its own process; no device commands are executed.
"""
import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[1]
SUITES = {
    "lifecycle": ("tests", "*lifecycle*.py"),
    "main": ("tests", "test*.py"),
    "offline-core": ("offline-core/tests", "test*.py"),
    "module-api": ("module-api/tests", "test*.py"),
    "weather": ("weather-module/tests", "test*.py"),
}


def fingerprints():
    files = {}
    for directory in ("tests", "device/tests", "offline-core", "module-api", "player", "hardware-module", "weather-module", "tools"):
        for path in sorted((ROOT / directory).rglob("*")):
            if any(p in {"__pycache__", "build", "evidence"} for p in path.relative_to(ROOT).parts):
                continue
            if path.is_file() and path.suffix in {".py", ".java", ".aidl", ".sh", ".xml", ".jar"}:
                files[str(path.relative_to(ROOT))] = hashlib.sha256(path.read_bytes()).hexdigest()
    return files


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--suites", nargs="+", choices=SUITES, default=["main", "offline-core", "module-api", "weather"])
    parser.add_argument("--apk", action="store_true", help="Enable existing real APK packaging tests")
    args = parser.parse_args()
    if len(set(args.suites)) != len(args.suites) or ("main" in args.suites and "lifecycle" in args.suites):
        parser.error("Select non-overlapping suites to keep totals unique")
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    before = fingerprints()
    (output / "source-before.json").write_text(json.dumps(before, indent=2) + "\n")
    env = os.environ.copy()
    env.pop("XIAOBAI_LIFECYCLE_SOURCE_ROOT", None)
    env["XIAOBAI_TEST_APK"] = "1" if args.apk else "0"
    receipt = {
        "started_utc": datetime.now(timezone.utc).isoformat(),
        "cwd": str(ROOT), "python": sys.version, "executable": sys.executable,
        "java": subprocess.run(["java", "-version"], capture_output=True, text=True).stderr.strip(),
        "apk_tests": args.apk, "device_test": False, "suites": [],
    }
    for name in args.suites:
        directory, pattern = SUITES[name]
        command = [sys.executable, "-m", "unittest", "discover", "-s", directory, "-p", pattern, "-v"]
        started = time.monotonic()
        try:
            result = subprocess.run(command, cwd=ROOT, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=900)
            log, code = result.stdout, result.returncode
        except subprocess.TimeoutExpired as exc:
            log = exc.stdout or b""
            if isinstance(log, bytes):
                log = log.decode("utf-8", errors="replace")
            log += "\nHOST RUNNER TIMEOUT\n"
            code = 124
        log_path = output / (name + ".log")
        log_path.write_text(log, encoding="utf-8")
        count = re.search(r"^Ran (\d+) tests? in ([\d.]+)s$", log, re.MULTILINE)
        inventory = re.findall(r"^(test\S+) \(([^)]+)\).*? \.\.\. (ok|FAIL|ERROR|skipped[^\n]*)", log, re.MULTILINE)
        item = {"name": name, "command": command, "exit_code": code,
                "elapsed_seconds": round(time.monotonic() - started, 3),
                "tests_run": int(count[1]) if count else None,
                "log": log_path.name, "log_sha256": hashlib.sha256(log_path.read_bytes()).hexdigest(),
                "inventory": [{"test": qualified, "result": status} for _, qualified, status in inventory]}
        item["inventory_complete"] = item["tests_run"] == len(item["inventory"])
        item["skipped"] = sum(t["result"].startswith("skipped") for t in item["inventory"])
        item["passed"] = sum(t["result"] == "ok" for t in item["inventory"])
        receipt["suites"].append(item)
        (output / "results.json").write_text(json.dumps(receipt, indent=2) + "\n")
        print(f"{name}: exit={code}, tests={item['tests_run']}, elapsed={item['elapsed_seconds']}s; {log_path}", flush=True)
    after = fingerprints()
    (output / "source-after.json").write_text(json.dumps(after, indent=2) + "\n")
    receipt["source_unchanged"] = before == after
    receipt["tests_run"] = sum(s["tests_run"] or 0 for s in receipt["suites"])
    receipt["all_passed"] = before == after and all(
        s["exit_code"] == 0 and s["tests_run"] and s["inventory_complete"]
        and s["passed"] == s["tests_run"] for s in receipt["suites"])
    receipt["finished_utc"] = datetime.now(timezone.utc).isoformat()
    (output / "results.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print(f"Total={receipt['tests_run']}, all_passed={receipt['all_passed']}, source_unchanged={before == after}", flush=True)
    return 0 if receipt["all_passed"] else 1


if __name__ == "__main__":
    sys.exit(main())

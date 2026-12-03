#!/usr/bin/env python3
"""Prove new lifecycle regressions detect removed guards in temporary copies.

Production files stay untouched. Each mutation must fail its named test with
an expected behavioral assertion, not a compile/setup error.
"""
import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
SOURCE = Path("offline-core/src/com/xiaobai/core/CoreService.java")
MUTATIONS = [
    ("stale-connected", "core_stale_connected",
     "if (owner.destroyed || epoch != owner.connectionEpoch) return;\n            owner.reconnectAttempts = 0;",
     "if (owner.destroyed) return;\n            owner.reconnectAttempts = 0;",
     "old connected cannot revive readiness or reset retry budget"),
    ("stale-event", "core_stale_event",
     "owner.destroyed || epoch != owner.connectionEpoch || !owner.state.current(token)",
     "owner.destroyed || !owner.state.current(token)",
     "old events leave current output pending"),
    ("stale-loss", "core_stale_loss",
     "if (owner.destroyed || epoch != owner.connectionEpoch) return;\n            if (owner.audio == null",
     "if (owner.destroyed) return;\n            if (owner.audio == null",
     "queued old loss leaves current lifecycle intact"),
    ("retry-budget", "core_reconnect_backoff",
     "reconnectAttempts >= 5", "reconnectAttempts >= 6",
     "five-attempt budget exhausted"),
    ("retry-delay", "core_reconnect_backoff",
     "1000L << reconnectAttempts++", "500L << reconnectAttempts++",
     "retry respects full backoff delay"),
    ("retry-dedup", "core_reconnect_backoff",
     "destroyed || reconnectTask != null || reconnectAttempts >= 5",
     "destroyed || reconnectAttempts >= 5",
     "duplicate loss preserves retry task and budget"),
    ("retry-reset", "core_reconnect_success",
     "owner.reconnectAttempts = 0;", "/* mutation: retain exhausted retry budget */",
     "successful connection resets retry budget"),
    ("retry-destroy", "core_reconnect_destroy",
     "!owner.destroyed && epoch==owner.connectionEpoch && !owner.audioReady",
     "epoch==owner.connectionEpoch && !owner.audioReady",
     "destroy prevents delayed task and callback reconnection"),
    ("required-capabilities", "core_connected_capabilities",
     "(capabilities & LocalProtocol.CAP_PLAY) != 0 && (capabilities & LocalProtocol.CAP_SPEAK) != 0",
     "(capabilities & LocalProtocol.CAP_PLAY) != 0 || (capabilities & LocalProtocol.CAP_SPEAK) != 0",
     "partial audio capabilities keep service unready"),
]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=False)
    original = (ROOT / SOURCE).read_bytes()
    text = original.decode("utf-8")
    receipt = {"started_utc": datetime.now(timezone.utc).isoformat(),
               "source": str(SOURCE), "source_sha256": hashlib.sha256(original).hexdigest(),
               "python": sys.executable, "mutations": []}
    for name, case, old, new, reason in MUTATIONS:
        if text.count(old) != 1:
            raise RuntimeError(f"{name}: expected exactly one mutation site")
        mutated = text.replace(old, new)
        with tempfile.TemporaryDirectory(prefix="lifecycle-mutation-") as tmp:
            source = Path(tmp) / SOURCE
            source.parent.mkdir(parents=True)
            source.write_text(mutated, encoding="utf-8")
            env = os.environ.copy()
            env["XIAOBAI_LIFECYCLE_SOURCE_ROOT"] = tmp
            env["PYTHONPATH"] = str(ROOT / "tests")
            command = [sys.executable, "-m", "unittest", "-v",
                       "test_production_lifecycle.ProductionLifecycleTests.test_" + case]
            result = subprocess.run(command, cwd=ROOT, env=env, capture_output=True, text=True, timeout=90)
        log = result.stdout + result.stderr
        logfile = output / (name + ".log")
        logfile.write_text(log, encoding="utf-8")
        detected = (result.returncode == 1 and "FAIL: test_" + case in log
                    and "java.lang.AssertionError: " + reason in log
                    and "FAILED (failures=1)" in log and "ERROR:" not in log)
        receipt["mutations"].append({"name": name, "test": case, "command": command,
                                     "exit_code": result.returncode, "detected": detected,
                                     "expected_assertion": reason,
                                     "old": old, "new": new,
                                     "mutated_source_sha256": hashlib.sha256(mutated.encode()).hexdigest(),
                                     "log": logfile.name, "log_sha256": hashlib.sha256(logfile.read_bytes()).hexdigest()})
        (output / "results.json").write_text(json.dumps(receipt, indent=2) + "\n")
        print(f"{name}: detected={detected}; {logfile}", flush=True)
    receipt["source_unchanged"] = original == (ROOT / SOURCE).read_bytes()
    receipt["all_detected"] = receipt["source_unchanged"] and all(m["detected"] for m in receipt["mutations"])
    receipt["finished_utc"] = datetime.now(timezone.utc).isoformat()
    (output / "results.json").write_text(json.dumps(receipt, indent=2) + "\n")
    return 0 if receipt["all_detected"] else 1


if __name__ == "__main__":
    sys.exit(main())

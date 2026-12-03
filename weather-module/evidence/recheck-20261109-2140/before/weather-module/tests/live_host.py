#!/usr/bin/env python3
"""Explicit real HTTPS smoke test from this host, with exact command/output evidence."""
from pathlib import Path
import datetime
import json
import os
import subprocess
import tempfile
from test_weather_engine import compile_engine, JAR, ROOT


def main():
    with tempfile.TemporaryDirectory(prefix='weather-live-') as temp:
        folder = Path(temp)
        classes = folder / 'classes'
        classes.mkdir()
        compile_engine(classes)
        command = ['java', '-cp', str(classes) + os.pathsep + str(JAR), 'WeatherHarness', 'live', str(folder / 'cache')]
        result = subprocess.run(command, capture_output=True, text=True, timeout=75)
        evidence = dict(timestamp=datetime.datetime.now(datetime.timezone.utc).isoformat(),
                        scope='host JVM HTTPS / not robot networking', command=command,
                        returncode=result.returncode, stdout=result.stdout, stderr=result.stderr)
        destination = ROOT / 'weather-module/evidence/live-host.json'
        destination.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + '\n')
        print(json.dumps(evidence, ensure_ascii=False, indent=2))
        return result.returncode


if __name__ == '__main__':
    raise SystemExit(main())

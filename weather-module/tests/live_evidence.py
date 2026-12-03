#!/usr/bin/env python3
"""Run Java production weather HTTPS and preserve raw responses in a new directory.

Python only orchestrates compilation and evidence capture; weather logic and TLS
are WeatherEngine/WeatherHttp/WeatherTls/WeatherCache from the Android module.
"""
from pathlib import Path
import argparse
import datetime
import hashlib
import json
import os
import subprocess
from test_weather_engine import compile_engine, JAR, ROOT


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', type=Path, required=True, help='new evidence directory')
    args = parser.parse_args()
    output = args.output.absolute()
    output.mkdir(parents=True, exist_ok=False)
    classes = output / 'classes'
    classes.mkdir()
    sources = list((ROOT / 'weather-module/src').rglob('*.java'))
    sources += [ROOT / ('module-api/src/com/xiaobai/module/' + n + '.java')
                for n in ('WeatherContract', 'WeatherDates')]
    sources += [Path(__file__), Path(__file__).with_name('test_weather_engine.py'),
                Path(__file__).with_name('WeatherHarness.java'),
                Path(__file__).with_name('LiveEvidenceHarness.java'), JAR]
    hashes = {str(p.relative_to(ROOT)): hashlib.sha256(p.read_bytes()).hexdigest() for p in sources}
    receipt = {'began': datetime.datetime.now(datetime.timezone.utc).isoformat(),
               'scope': 'host JVM real HTTPS; not robot IPC, networking or audio',
               'input_sha256': hashes, 'returncode': 1, 'installed': False}
    try:
        compile_engine(classes)
        command = ['javac', '-encoding', 'UTF-8', '-cp', str(classes) + os.pathsep + str(JAR),
                   '-d', str(classes), str(Path(__file__).with_name('LiveEvidenceHarness.java'))]
        result = subprocess.run(command, capture_output=True, text=True, timeout=30)
        receipt['compile'] = dict(command=command, returncode=result.returncode,
                                  stdout=result.stdout, stderr=result.stderr)
        if result.returncode:
            raise RuntimeError('evidence harness compilation failed')
        command = ['java', '-cp', str(classes) + os.pathsep + str(JAR),
                   'LiveEvidenceHarness', str(output / 'live')]
        receipt['command'] = command
        result = subprocess.run(command, capture_output=True, text=True, timeout=120)
        receipt.update(returncode=result.returncode, stdout=result.stdout, stderr=result.stderr)
        receipt['inputs_unchanged'] = all(hashlib.sha256(p.read_bytes()).hexdigest() == hashes[str(p.relative_to(ROOT))]
                                         for p in sources)
        if not receipt['inputs_unchanged']:
            receipt['returncode'] = 1
    except (OSError, RuntimeError, AssertionError, subprocess.TimeoutExpired) as exc:
        receipt['error'] = str(exc)
    finally:
        receipt['ended'] = datetime.datetime.now(datetime.timezone.utc).isoformat()
        (output / 'run.json').write_text(json.dumps(receipt, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        print(json.dumps(receipt, ensure_ascii=False, indent=2))
    return receipt['returncode']


if __name__ == '__main__':
    raise SystemExit(main())

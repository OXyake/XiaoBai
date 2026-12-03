#!/usr/bin/env python3
"""Freeze the minimal reviewable host source package; no runtime assets."""
import difflib
import hashlib
import json
from pathlib import Path
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'releases/asr-timing-host-fix'
sys.path.insert(0, str(ROOT / 'tests'))
import test_production_lifecycle as lifecycle

files = set(lifecycle.PRODUCTION)
for folder in ['offline-core/src', 'module-api/src', 'module-api/android-src', 'module-api/aidl', 'tests/java']:
    files.update(str(p.relative_to(ROOT)) for p in (ROOT / folder).rglob('*') if p.is_file())
files.update([
    'offline-core/AndroidManifest.xml', 'offline-core/tests/test_android_contract.py',
    'offline-core/tests/WeatherIntegrationHarness.java',
    'module-api/tests/test_binder_boundary.py', 'module-api/tests/test_android_modules.py',
    'tests/test_asr_capture.py', 'tests/test_asr_timing.py', 'tests/test_production_lifecycle.py',
    'tests/test_player_lifecycle.py', 'tests/test_player_regressions.py',
    'weather-module/tests/lib/android-json-0.0.20131108.vaadin1.jar',
    'tools/verify_asr_timing.py', 'tools/replay_asr_timing_red.py', 'tools/package_asr_timing.py',
    'docs/asr-timing-host-fix.md', 'docs/asr-epoch-progress-review.md',
])
for folder in ['baseline', 'red-fixture', 'red-replayed']:
    files.update(str(p.relative_to(ROOT)) for p in (OUT / folder).rglob('*') if p.is_file())
files.update(str(p.relative_to(ROOT)) for p in (OUT/'verified-4').rglob('*')
             if p.is_file() and (p.suffix == '.log' or p.name == 'summary.json'))
patches = []
for old in sorted((OUT/'baseline').rglob('*')):
    if old.is_file():
        relative = str(old.relative_to(OUT/'baseline'))
        if (ROOT/relative).is_file():
            patches.extend(difflib.unified_diff(old.read_text().splitlines(True), (ROOT/relative).read_text().splitlines(True),
                                              fromfile='a/'+relative, tofile='b/'+relative))
(OUT/'changes.patch').write_text(''.join(patches))
files.add(str((OUT/'changes.patch').relative_to(ROOT)))
manifest = {p:hashlib.sha256((ROOT/p).read_bytes()).hexdigest() for p in sorted(files)}
assert all(manifest[p] == h for p,h in json.loads((OUT/'verified-4/summary.json').read_text())['source_sha256'].items())
(OUT/'manifest.json').write_text(json.dumps(manifest, indent=2)+'\n')
files.add(str((OUT/'manifest.json').relative_to(ROOT)))
with zipfile.ZipFile(OUT/'source.zip', 'w', zipfile.ZIP_DEFLATED) as z:
    for p in sorted(files):
        z.writestr(p,(ROOT/p).read_bytes())
print(json.dumps({'files':len(files), 'bytes':(OUT/'source.zip').stat().st_size,
                  'sha256':hashlib.sha256((OUT/'source.zip').read_bytes()).hexdigest()}))

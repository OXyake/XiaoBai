"""Create and test a daily-only patch, separate from ongoing hourly work."""
from pathlib import Path
import difflib
import hashlib
import json
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[3]
OUT = Path(__file__).resolve().parent
router = 'offline-core/src/com/xiaobai/core/LocalRouter.java'
test = 'offline-core/tests/test_weather_daily_expansion.py'
base = (OUT / 'before' / router).read_text()
current = (ROOT / router).read_text()
# Strip only hourly admission and normalization; retain common daily grammar/guards.
daily = re.sub(r'^    private static final String WEATHER_HOURS = .*\n', '', current, flags=re.M)
daily = daily.replace('"(?:" + WEATHER_HOURS + "|" + WEATHER_DAY', '"(?:" + WEATHER_DAY')
daily = daily.replace('        if (when.matches(WEATHER_HOURS)) when = "未来2小时";\n', '')
assert 'WEATHER_HOURS' not in daily
suite = (ROOT / 'offline-core/tests/test_weather_spoken_expansion.py').read_text()
begin = suite.index("for when in ('未来2小时'")
end = suite.index('NEGATIVE = [', begin)
suite = suite[:begin] + suite[end:]
suite = suite.replace('WeatherSpokenExpansionTests', 'WeatherDailyExpansionTests')
patch = ''.join(difflib.unified_diff(base.splitlines(True), daily.splitlines(True), fromfile='a/'+router, tofile='b/'+router))
patch += ''.join(difflib.unified_diff([], suite.splitlines(True), fromfile='/dev/null', tofile='b/'+test))
(OUT/'daily-only.patch').write_text(patch)
stage = OUT/'daily-only'
(stage/router).parent.mkdir(parents=True, exist_ok=True)
(stage/'offline-core/tests').mkdir(parents=True, exist_ok=True)
(stage/router).write_text(base)
(stage/'offline-core/src/com/xiaobai/core/Decision.java').write_bytes((ROOT/'offline-core/src/com/xiaobai/core/Decision.java').read_bytes())
applied = subprocess.run(['patch', '--batch', '-p1', '-i', str(OUT/'daily-only.patch')], cwd=stage, capture_output=True, text=True, timeout=15)
(OUT/'daily-patch-apply.log').write_text(applied.stdout+applied.stderr)
assert applied.returncode == 0, applied.stdout+applied.stderr
assert (stage/router).read_text() == daily
command=[sys.executable, '-m', 'unittest', 'discover', '-s', 'offline-core/tests', '-p', 'test_weather_daily_expansion.py', '-v']
result=subprocess.run(command, cwd=stage, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=120)
(OUT/'daily-only-regression.log').write_text(result.stdout)
count=re.search(r'Ran (\d+) tests', result.stdout)
receipt={'command':command,'cwd':str(stage),'exit_code':result.returncode,'tests_run':int(count[1]) if count else 0,
         'production_files':[router], 'test_files':[test], 'hourly_admission':False,
         'patch_sha256':hashlib.sha256((OUT/'daily-only.patch').read_bytes()).hexdigest()}
(OUT/'daily-only-result.json').write_text(json.dumps(receipt,indent=2)+'\n')
print(json.dumps(receipt,indent=2))
if result.returncode: print(result.stdout)
sys.exit(result.returncode)

#!/usr/bin/env python3
"""Read only allowlisted playback diagnostics; never start audio or read URLs/text."""
import argparse
import json
from pathlib import Path
import subprocess
import time

FIELDS = {'elapsed_ms', 'generation', 'state', 'position_ms', 'duration_ms',
          'playing', 'preparing', 'paused', 'has_player', 'muted', 'gain'}
BOOLS = {'playing', 'preparing', 'paused', 'has_player', 'muted'}
STATE = '/data/data/com.xiaobai.player/files/playback-state.json'
MARKER = '/data/data/com.xiaobai.player/files/acceptance-mute'


def read_sample(serial):
    # Fixed paths, no logcat/media.player dump (both may contain credential-bearing URLs).
    p = subprocess.run(['adb', '-s', serial, 'shell',
                        'test -e ' + MARKER + ' && cat ' + STATE],
                       capture_output=True, text=True, timeout=10)
    if p.returncode:
        raise RuntimeError('mute marker/state unavailable')
    value = json.loads(p.stdout)
    if set(value) != FIELDS:
        raise ValueError('unexpected diagnostic fields')
    for key, item in value.items():
        if key in BOOLS:
            if type(item) is not bool:
                raise ValueError('invalid diagnostic type')
        elif key == 'gain':
            if type(item) not in (int, float) or not 0 <= item <= 1:
                raise ValueError('invalid gain')
        elif type(item) is not int:
            raise ValueError('invalid diagnostic type')
    return value


def assess(samples, phase):
    unique = {s['elapsed_ms']: s for s in samples}
    ordered = sorted(unique.values(), key=lambda s: s['elapsed_ms'])
    if len(ordered) < 2:
        raise ValueError('need multiple fresh provider samples')
    first, last = ordered[0], ordered[-1]
    elapsed = last['elapsed_ms'] - first['elapsed_ms']
    delta = last['position_ms'] - first['position_ms']
    span = max(s['position_ms'] for s in ordered) - min(s['position_ms'] for s in ordered)
    checks = {
        'fresh_sampling': elapsed >= 1500,
        'same_generation': len({s['generation'] for s in ordered}) == 1,
        'digital_silence': all(s['gain'] == 0 for s in ordered),
    }
    if phase in ('playing', 'resumed'):
        checks.update(
            player_running=all(s['playing'] and s['has_player'] and not s['preparing'] and not s['paused'] for s in ordered),
            mute_latched=all(s['muted'] for s in ordered),
            progress_advances=delta >= max(1000, elapsed * .5),
            progress_monotonic=all(b['position_ms'] >= a['position_ms'] for a, b in zip(ordered, ordered[1:])),
        )
    elif phase == 'paused':
        checks.update(player_paused=all(s['state'] == 3 and s['paused'] and not s['playing'] and s['has_player'] for s in ordered),
                      progress_stationary=span <= 150, mute_latched=all(s['muted'] for s in ordered))
    else:
        target = 6 if phase == 'stopped' else 5
        checks.update(player_released=all(s['state'] == target and not s['has_player'] and not s['playing'] for s in ordered),
                      progress_stationary=span <= 150)
    return {'phase': phase, 'samples': len(samples), 'unique_samples': len(ordered),
            'generation': first['generation'], 'elapsed_ms': elapsed,
            'position_start_ms': first['position_ms'], 'position_end_ms': last['position_ms'],
            'position_delta_ms': delta, 'position_span_ms': span,
            'checks': checks, 'passed': all(checks.values())}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--serial', required=True)
    p.add_argument('--phase', choices=('playing', 'paused', 'resumed', 'stopped', 'completed'), required=True)
    p.add_argument('--seconds', type=float, default=6)
    p.add_argument('--interval', type=float, default=1)
    p.add_argument('--output', type=Path, required=True, help='new evidence directory for this phase')
    args = p.parse_args()
    if args.seconds < 2 or args.interval < .5 or args.seconds > 600:
        p.error('seconds must be 2..600; interval at least 0.5')
    args.output.mkdir(parents=True, exist_ok=False)
    samples = []
    end = time.monotonic() + args.seconds
    try:
        with (args.output / 'samples.jsonl').open('x') as out:
            while True:
                sample = read_sample(args.serial)
                sample['host_elapsed_ms'] = round(time.monotonic() * 1000)
                out.write(json.dumps(sample, sort_keys=True) + '\n')
                out.flush()
                samples.append(sample)
                if time.monotonic() >= end:
                    break
                time.sleep(args.interval)
        # Reload persisted evidence, so the report can be independently reproduced.
        samples = [json.loads(line) for line in (args.output / 'samples.jsonl').read_text().splitlines()]
        result = assess(samples, args.phase)
    except (ValueError, RuntimeError, OSError, subprocess.TimeoutExpired):
        result = {'phase': args.phase, 'passed': False, 'error': 'diagnostics_unavailable_or_invalid'}
    (args.output / 'summary.json').write_text(json.dumps(result, indent=2) + '\n')
    print(json.dumps(result, indent=2))
    return 0 if result['passed'] else 1


if __name__ == '__main__':
    raise SystemExit(main())

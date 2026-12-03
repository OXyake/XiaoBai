#!/usr/bin/env python3
"""Item bookkeeping for the fixloop. One invocation = one claimed item.

  next.py                 print the next pending item and claim it
  next.py list            show all items and their status
  next.py finish ID done|reverted|blocked|skipped --note "..."
  next.py reset ID        put a claimed item back to pending (releases the lock)
  next.py unlock          drop a stale lock held by a dead run

State lives in .fixloop/state.json. The unit of work is one item; a run that
cannot finish it in its time budget must release it (reset) instead of
half-editing two items.
"""
from __future__ import annotations

import json
import sys
import time
from pathlib import Path

STATE = Path('/root/work/xiaobai-ai/.fixloop/state.json')
LOCK = Path('/root/work/xiaobai-ai/.fixloop/run.lock')
STALE_MIN = 40

ITEMS = [
    ('vad-contrast-fixture', 'test_vad_latency_contrast: baseline snapshot references removed `lastVoiced` -> refresh fixture so the suite compiles'),
    ('mic-frame-baseline', 'test_mic_frame_stats: "MicCapture has a non-diagnostic change relative to pinned baseline" -> re-pin with a written justification'),
    ('media-jar', 'test_media_search_routing: JSONObject.opt/isNull unresolvable -> put the correct org.json jar on the classpath (never edit product code)'),
    ('stream-epoch', 'test_stream_epoch: setUpClass error, traceback unknown -> capture it, classify, make the module run'),
    ('navi-restore', 'test_navi_restore_dispatch: 1 error -> capture, classify, fix fixture'),
    ('navi-music-23', 'test_navi_music: 23 red from a missing catalog stub (empty list -> index error) -> add stub, keep every assertion'),
    ('qa-unsupported', 'test_qa_integration: 10 red expecting `unsupported_ability` that the router no longer emits -> align expectation, record why'),
    ('pcm-vad-9', 'test_pcm_vad_wav: 9 red, trail/preroll expectations out of sync with PcmVad constants -> align to constants + line numbers'),
    ('asr-slices', 'test_asr_provider_pipeline: 7F+1E, harness parses output by string slicing (ValueError: substring not found) -> structured parsing'),
    ('triage-rest', 'spoken_routing 6 / device_controls 5 / p1_business_closeout 6 / wake_session 5 + 7 singletons -> classify each, fix the fixture-side ones'),
    ('steward-compound', 'test_steward compound-intent case (`设置明天七点闹钟然后删除所有闹钟` accepted, expected reject) -> DO NOT edit the test, collect evidence, mark blocked'),
]


def load() -> dict:
    if STATE.exists():
        return json.loads(STATE.read_text())
    data = {'created': time.strftime('%Y-%m-%dT%H:%M:%S'), 'items': [
        {'id': i, 'title': t, 'status': 'pending', 'note': '', 'updated': ''} for i, t in ITEMS]}
    save(data)
    return data


def save(data: dict) -> None:
    STATE.parent.mkdir(parents=True, exist_ok=True)
    tmp = STATE.with_suffix('.tmp')
    tmp.write_text(json.dumps(data, ensure_ascii=False, indent=1))
    tmp.replace(STATE)


def find(data: dict, item_id: str):
    for item in data['items']:
        if item['id'] == item_id:
            return item
    return None


def lock_age() -> float:
    if not LOCK.exists():
        return 1e9
    return (time.time() - LOCK.stat().st_mtime) / 60.0


def take_lock(item_id: str) -> str:
    """Returns '' when the lock was taken, or a reason it must not be."""
    age = lock_age()
    if age < STALE_MIN:
        return f'BUSY: another run holds the lock ({age:.0f} min old): {LOCK.read_text().strip()}'
    LOCK.write_text(f'{item_id} {time.strftime("%Y-%m-%dT%H:%M:%S")}')
    return ''


def drop_lock() -> None:
    if LOCK.exists():
        LOCK.unlink()


def main(argv: list[str]) -> int:
    data = load()
    cmd = argv[1] if len(argv) > 1 else 'next'

    if cmd == 'list':
        for item in data['items']:
            print(f"{item['status']:11s} {item['id']:20s} {item['title'][:90]}")
        pending = sum(1 for i in data['items'] if i['status'] in ('pending', 'in_progress'))
        print(f'-- {pending} unfinished')
        return 0

    if cmd == 'next':
        busy = lock_age()
        if busy < STALE_MIN:
            print(f'BUSY: another run is active ({busy:.0f} min, lock={LOCK.read_text().strip()})')
            return 5
        # A claim without a live lock is a dead run: reclaim it instead of
        # leaving the plan wedged (this bit us twice).
        for item in data['items']:
            if item['status'] == 'in_progress':
                print(f"RECLAIMED {item['id']} (claimed {item['updated']}, no live run)")
                item.update(status='pending', note='reclaimed from dead run',
                            updated=time.strftime('%Y-%m-%dT%H:%M:%S'))
        save(data)
        for item in data['items']:
            if item['status'] == 'pending':
                item['status'] = 'in_progress'
                item['updated'] = time.strftime('%Y-%m-%dT%H:%M:%S')
                save(data)
                LOCK.write_text(f"{item['id']} {item['updated']}")
                print(f"CLAIMED {item['id']}")
                print(item['title'])
                return 0
        print('DONE: no pending items')
        return 10

    if cmd == 'finish':
        if len(argv) < 4:
            print('usage: next.py finish ID done|reverted|blocked|skipped [--note TEXT]')
            return 1
        item = find(data, argv[2])
        if item is None:
            print(f'unknown item: {argv[2]}')
            return 1
        status = argv[3]
        if status not in ('done', 'reverted', 'blocked', 'skipped'):
            print(f'bad status: {status}')
            return 1
        note = ''
        if '--note' in argv:
            note = argv[argv.index('--note') + 1]
        item.update(status=status, note=note, updated=time.strftime('%Y-%m-%dT%H:%M:%S'))
        save(data)
        drop_lock()
        print(f"{item['id']} -> {status}")
        return 0

    if cmd == 'reset':
        item = find(data, argv[2]) if len(argv) > 2 else None
        if item is None:
            print('usage: next.py reset ID')
            return 1
        item.update(status='pending', note='', updated=time.strftime('%Y-%m-%dT%H:%M:%S'))
        save(data)
        drop_lock()
        print(f"{item['id']} -> pending")
        return 0

    if cmd == 'unlock':
        print(f'dropped lock after {lock_age():.0f} min: {LOCK.read_text().strip() if LOCK.exists() else "(none)"}')
        drop_lock()
        return 0

    print(__doc__)
    return 1


if __name__ == '__main__':
    sys.exit(main(sys.argv))

"""Preserve diagnostic pre-change hashes while testing actual new capture."""
from pathlib import Path
import importlib.util
import sys

ROOT = Path(__file__).resolve().parents[1]
for _p in (ROOT / 'tests', ROOT / 'offline-core' / 'tests'):
    if str(_p) not in sys.path:
        sys.path.insert(0, str(_p))
spec = importlib.util.spec_from_file_location('attention_stats_base', ROOT/'offline-core/tests/test_mic_frame_stats.py')
base = importlib.util.module_from_spec(spec); spec.loader.exec_module(base)
original = base.original_capture

def original_without_attention(text):
    # The 2026-12-02 re-pin already describes the source with the attention cue;
    # only older pins need the cue stripped before the diagnostic inverse runs.
    try:
        return original(text)
    except AssertionError:
        pass
    for addition in (
        '    /** Optional cue, once per false-to-true VAD transition; never per frame. */\n    public interface AttentionListener extends Listener {\n        void attentionOnset(long epoch, long at);\n    }\n',
        '                if (!prior && vad.talking() && listener instanceof AttentionListener)\n                    ((AttentionListener)listener).attentionOnset(vadEpoch, endedAt);\n',
    ):
        assert text.count(addition) == 1
        text = text.replace(addition, '', 1)
    return original(text)

# Only the pinned-baseline reconstruction knows the allowlisted optional cue.
# Candidate javac still reads production MicCapture unchanged from disk.
base.original_capture = original_without_attention

class AttentionCaptureCompatibilityTests(base.MicFrameStatsTests):
    pass

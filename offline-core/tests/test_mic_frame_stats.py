"""Targeted host checks for MicFrameStats and unchanged MicCapture session traces.

Only three production Java sources are compiled against tiny Android doubles.
No APK build, device, ASR, networking, PCM files or broad test discovery.
"""
import hoststubs  # android doubles for the host javac harnesses
import hashlib
from pathlib import Path
import subprocess
import tempfile
import unittest

HERE = Path(__file__).resolve().parent
SOURCE = HERE.parent / "src/com/xiaobai/core"
# Re-pinned 2026-12-02. The 2026-11-10 pin predates the deployed wake/AEC/DOA
# work (AttentionListener/ChunkListener/FrameListener, marker-gated
# VOICE_COMMUNICATION + stereo capture, 6-frame duck streak, MIC_SOURCE/STEREO
# logs) and no longer describes any source that ships. The inverse below still
# removes only this file's MicFrameStats instrumentation; everything else is
# today's production source, so the trace/stat comparisons still test the
# diagnostic change itself.
BASELINE_SHA256 = "0f9031306587b196824514ea2a57b95a19becf7eb2811983ff85605faf202089"

# Exact inverse of this small instrumentation diff. Pin the result to the
# pre-change source so a policy edit never silently becomes its own baseline.
ADDITIONS = (
    """    private final MicFrameStats frameStats = new MicFrameStats(SystemClock.elapsedRealtime());

    private void logFrameStats(long now) {
        // Diagnostics never feed capture policy; a logging failure stays observational.
        try {
            String diagnostic = frameStats.poll(now);
            if (diagnostic != null) Log.i("XiaobaiCore", diagnostic);
        } catch (RuntimeException ignored) { }
    }
""",
    "                frameStats.read(frame, n);\n",
    "                    frameStats.epochDropped();\n",
    "                    logFrameStats(endedAt);\n",
    "                logFrameStats(endedAt);\n",
)
STUBS = {
    "android/media/AudioFormat.java": """package android.media;
public class AudioFormat { public static final int CHANNEL_IN_MONO=16, CHANNEL_IN_STEREO=12, ENCODING_PCM_16BIT=2; }
""",
    "android/media/MediaRecorder.java": """package android.media;
public class MediaRecorder { public static class AudioSource { public static final int MIC=1, VOICE_COMMUNICATION=6; } }
""",
    "android/os/SystemClock.java": """package android.os;
public class SystemClock {
 public static long now;
 public static long elapsedRealtime(){return now;}
 public static void sleep(long ms){now+=ms;com.xiaobai.core.MicCaptureStatsHarness.event("sleep:"+ms);}
}
""",
    "android/util/Log.java": """package android.util;
import java.util.*;
public class Log {
 public static final List<String> lines=new ArrayList<String>();
 public static final List<Long> times=new ArrayList<Long>();
 public static boolean throwOnWrite;
 public static int i(String tag,String message){
  if(!tag.equals("XiaobaiCore"))throw new AssertionError("tag");
  lines.add(message);times.add(android.os.SystemClock.now);
  if(throwOnWrite&&message.startsWith("MIC_DIAG "))throw new IllegalStateException("injected log failure");
  return 0;
 }
}
""",
    "android/media/AudioRecord.java": """package android.media;
import com.xiaobai.core.MicCaptureStatsHarness;
public class AudioRecord {
 public static final int STATE_INITIALIZED=1;
 public static int created,live;
 public static int getMinBufferSize(int rate,int channel,int encoding){
  if(rate!=16000||channel!=16||encoding!=2)throw new AssertionError("format");return 1024;
 }
 public AudioRecord(int source,int rate,int channel,int encoding,int size){
  if(source!=1||rate!=16000||channel!=16||encoding!=2||size!=8192)throw new AssertionError("recorder");
  created++;live++;MicCaptureStatsHarness.event("create");
 }
 public int getState(){return STATE_INITIALIZED;}
 public void startRecording(){MicCaptureStatsHarness.event("start");}
 public int read(short[] pcm,int offset,int count){return MicCaptureStatsHarness.read(pcm,offset,count);}
 public void stop(){MicCaptureStatsHarness.event("stop");}
 public void release(){live--;MicCaptureStatsHarness.event("release");}
}
""",
}


def original_capture(text):
    for addition in ADDITIONS:
        if text.count(addition) != 1:
            raise AssertionError("unexpected instrumentation diff: " + addition)
        text = text.replace(addition, "", 1)
    text = text.replace("vadEpoch = captureEpoch(); logFrameStats(endedAt); continue;",
                        "vadEpoch = captureEpoch(); continue;")
    text = text.replace("""                if (suppressed) {
                    speaking = false;
                    frameStats.suppressed();
                    duck(false, vadEpoch); vad.reset(); logFrameStats(endedAt); continue;
                }""", """                if (suppressed) {
                    speaking = false;
                    duck(false, vadEpoch); vad.reset(); continue;
                }""")
    # Keep the import now that MIC_SOURCE/STEREO logging uses Log too.
    if "Log." not in text:
        text = text.replace("import android.util.Log;\n", "", 1)
    if hashlib.sha256(text.encode()).hexdigest() != BASELINE_SHA256:
        raise AssertionError("MicCapture has a non-diagnostic change relative to pinned baseline")
    return text


class MicFrameStatsTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix="mic-frame-stats-")
        cls.addClassCleanup(cls.temp.cleanup)
        cls.work = Path(cls.temp.name)
        cls.hashes = {p: hashlib.sha256(p.read_bytes()).hexdigest() for p in SOURCE.glob("*.java")}
        stub_paths = []
        for name, body in STUBS.items():
            path = cls.work / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(body)
            stub_paths.append(str(path))
        baseline = cls.work / "baseline-src/com/xiaobai/core/MicCapture.java"
        baseline.parent.mkdir(parents=True)
        baseline.write_text(original_capture((SOURCE / "MicCapture.java").read_text()))
        for version, capture in (("baseline", baseline), ("candidate", SOURCE / "MicCapture.java")):
            dest = cls.work / version
            dest.mkdir()
            sources = [capture, SOURCE / "PcmVad.java", HERE / "MicCaptureStatsHarness.java"]
            if version == "candidate":
                sources += [SOURCE / "MicFrameStats.java", HERE / "MicFrameStatsHarness.java"]
            result = subprocess.run(["javac", '-sourcepath', hoststubs.SOURCEPATH, "-encoding", "UTF-8", "--release", "8",
                                     "-d", str(dest), *stub_paths, *map(str, sources)],
                                    capture_output=True, text=True, timeout=30)
            if result.returncode:
                raise AssertionError(result.stdout + result.stderr)

    @classmethod
    def tearDownClass(cls):
        for path, digest in cls.hashes.items():
            if hashlib.sha256(path.read_bytes()).hexdigest() != digest:
                raise AssertionError("source changed during targeted test: " + str(path))

    def run_java(self, version, harness, *args):
        result = subprocess.run(["java", "-cp", str(self.work / version), "com.xiaobai.core." + harness, *args],
                                capture_output=True, text=True, timeout=10)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        return result.stdout

    def test_numeric(self):
        self.assertIn("PASS numeric", self.run_java("candidate", "MicFrameStatsHarness", "numeric"))

    def test_sample_weighted_energy(self):
        self.assertIn("PASS weighted", self.run_java("candidate", "MicFrameStatsHarness", "weighted"))

    def test_signed_rails(self):
        self.assertIn("PASS rails", self.run_java("candidate", "MicFrameStatsHarness", "rails"))

    def test_counter_denominators(self):
        self.assertIn("PASS counters", self.run_java("candidate", "MicFrameStatsHarness", "counters"))

    def test_limiter_and_window_reset(self):
        self.assertIn("PASS limiter", self.run_java("candidate", "MicFrameStatsHarness", "limiter"))

    def test_bounded_primitive_only_state(self):
        self.assertIn("PASS bounded", self.run_java("candidate", "MicFrameStatsHarness", "bounded"))

    def check_trace(self, mode):
        baseline = self.run_java("baseline", "MicCaptureStatsHarness", mode, "baseline")
        candidate = self.run_java("candidate", "MicCaptureStatsHarness", mode, "candidate")
        self.assertEqual(candidate, baseline, "listener calls, PCM hash, timestamp or recorder lifecycle changed")

    def test_epoch_capture_trace_unchanged(self):
        self.check_trace("epoch")

    def test_legacy_capture_trace_unchanged(self):
        self.check_trace("legacy")

    def test_log_failure_does_not_change_capture(self):
        self.check_trace("throw-log")


if __name__ == "__main__":
    unittest.main(verbosity=2)

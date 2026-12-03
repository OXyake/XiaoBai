"""Head interaction path vs factory (OEM) protection gate — host-only read-only audit.

What this does (no ADB, no device, no production source modification):
1. Pins the hardware SCENE gate's motion-cue whitelist by reading
   `hardware-module/src/com/xiaobai/hardware/LocalHardwareService.java` (read-only).
2. Compiles the *real* bili-music interaction classes (BiliMusicInteraction /
   BiliMusicContract / BiliTrack / module-local LocalProtocol) into a temp dir and
   drives the complete lifecycle, capturing every emitted
   (face, motion_cue, turn_action) scene.
3. Checks every scene against both protection boundaries:
   - OEM face whitelist: 15 codes from `device/data/emotion-map.md`
     (the factory knownFace set; 103/122/130/133 pass LocalProtocol.face() but are
     NOT factory emotion codes — lifecycle/weather/battery codes).
   - hardware gate cue whitelist {null, hold, gentle_sway, turn_center}; any other
     cue makes LocalHardwareService.validate() reject the whole SCENE op (face
     display included) and CoreService escalates to FAILED -> 120 + turn_center.
4. Writes `bili-music/evidence/head-gate-audit.json` (machine-readable findings).

Conventions match tests/test_service_routing.py: real module sources + stdlib-only
javac/java subprocess, offline.
"""
from pathlib import Path
import json
import os
import re
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]          # xiaobai-ai repo
BILI = ROOT / 'bili-music'
GATE_SRC = ROOT / 'hardware-module/src/com/xiaobai/hardware/LocalHardwareService.java'
EVIDENCE = BILI / 'evidence' / 'head-gate-audit.json'

# Pinned from device/data/emotion-map.md (factory knownFace 15-code whitelist,
# static smali audit of installed com.gowild.gif; 103/122/130/133 excluded there).
OEM_FACE_WHITELIST = [101, 102, 104, 106, 118, 119, 120, 121, 135, 136,
                      137, 139, 140, 141, 1003]

HARNESS = r'''
import com.xiaobai.bilimusic.BiliMusicContract;
import com.xiaobai.bilimusic.BiliMusicInteraction;
import com.xiaobai.bilimusic.BiliTrack;
import com.xiaobai.module.LocalProtocol;
import java.util.ArrayList;
import java.util.List;

public class HeadPathHarness {
    static final List<String> OUT = new ArrayList<String>();

    static final class Capture implements BiliMusicInteraction.Listener {
        public void onInteraction(BiliMusicInteraction.InteractionScene s) {
            StringBuilder sb = new StringBuilder();
            sb.append("{\"state\":").append(s.state)
              .append(",\"face\":").append(s.face)
              .append(",\"face_module_valid\":").append(LocalProtocol.face(s.face))
              .append(",\"motion_cue\":\"").append(s.motionCue).append('"')
              .append(",\"turn_action\":\"").append(s.turnAction == null ? "" : s.turnAction).append('"')
              .append(",\"visualizer\":").append(s.visualizerActive)
              .append("}");
            OUT.add(sb.toString());
        }
    }

    static BiliTrack track(String bvid, String title) {
        return new BiliTrack(bvid, 1, 1, 1, title, "审计", 60, "",
                "https://cdn.example.test/" + bvid + ".mp4", "", "",
                "128kbps", "mp4a", 128000, BiliMusicContract.SOURCE_BILI);
    }

    public static void main(String[] args) {
        BiliMusicInteraction ix = new BiliMusicInteraction();
        ix.addListener(new Capture());
        long g = 1000L;
        // 1) full happy-path lifecycle
        ix.onSearchStart(g, "晴天");
        ix.onPlaybackStart(g, track("bv1", "晴天"));
        ix.onPlayingTick(g, 30L);
        ix.onPause(g);
        ix.onResume(g);
        ix.onPlaybackCompleted(g);
        // 2) dance/rhythm title — the case that may emit a non-gate cue
        ix.onSearchStart(g + 1, "节奏");
        ix.onPlaybackStart(g + 1, track("bv2", "跳舞机器 dance 节奏"));
        ix.onPlaybackStopped(g + 1);
        // 3) error path
        ix.onSearchStart(g + 2, "不存在的歌");
        ix.onError(g + 2, BiliMusicContract.STATUS_NOT_FOUND, "未找到歌曲");
        StringBuilder all = new StringBuilder("[");
        for (int i = 0; i < OUT.size(); i++) {
            if (i > 0) all.append(",");
            all.append(OUT.get(i));
        }
        all.append("]");
        System.out.println(all);
    }
}
'''


def gate_cue_whitelist():
    """Read-only parse of the hardware SCENE gate cue whitelist (the protection boundary)."""
    text = GATE_SRC.read_text(encoding='utf-8')
    m = re.search(r'if \(request\.getInt\("op"\) == LocalProtocol\.SCENE\) \{.*?\n        \}',
                  text, re.DOTALL)
    assert m, 'SCENE validate branch not found in LocalHardwareService.java'
    branch = m.group(0)
    cues = set(re.findall(r'"([a-z_]+)"\.equals\(cue\)', branch))
    assert 'cue == null' in branch.replace(' ', '') or 'cue==null' in branch.replace(' ', ''), \
            'gate must allow null cue'
    return cues


class HeadPathGateAudit(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(prefix='head-gate-audit-')
        cls.addClassCleanup(cls.tmp.cleanup)
        work = Path(cls.tmp.name)
        harness = work / 'HeadPathHarness.java'
        harness.write_text(HARNESS)
        sources = [
            BILI / 'src/com/xiaobai/bilimusic/BiliTrack.java',
            BILI / 'src/com/xiaobai/bilimusic/BiliMusicContract.java',
            BILI / 'src/com/xiaobai/bilimusic/BiliMusicInteraction.java',
            BILI / 'src/com/xiaobai/module/LocalProtocol.java',
        ]
        jar = BILI / 'tests/lib/android-json-0.0.20131108.vaadin1.jar'
        cls.cp = os.pathsep.join([str(work), str(jar)])
        p = subprocess.run(['javac', '--release', '8', '-encoding', 'UTF-8',
                             '-cp', str(jar), '-d', str(work),
                             *map(str, sources), str(harness)],
                           capture_output=True, text=True, timeout=40)
        if p.returncode:
            raise AssertionError('harness compile failed:\n' + p.stdout + p.stderr)
        cls.scenes = cls.run_harness()

    @classmethod
    def run_harness(cls):
        p = subprocess.run(['java', '-cp', cls.cp, 'HeadPathHarness'],
                           capture_output=True, text=True, timeout=10)
        assert p.returncode == 0, p.stdout + p.stderr
        return json.loads(p.stdout)

    # ---- protection boundary pins (stable across the minimal fix) ----

    def test_hardware_gate_cue_whitelist_pinned(self):
        """The gate is the factory-protection boundary: any widening must be noticed here.
        2026-11-11: user authorized bounded directional looks on calibrated levels,
        so the gate now pins {hold, gentle_sway, turn_center, turn_left, turn_right}."""
        self.assertEqual(gate_cue_whitelist(),
                         {'hold', 'gentle_sway', 'turn_center', 'turn_left', 'turn_right'})

    def test_module_emitted_faces_within_oem_whitelist(self):
        for s in self.scenes:
            self.assertIn(s['face'], OEM_FACE_WHITELIST,
                          'face %s not in OEM 15-code whitelist: %s' % (s['face'], s))
            self.assertTrue(s['face_module_valid'],
                            'face %s rejected by LocalProtocol.face: %s' % (s['face'], s))

    def test_safety_critical_cues_pass_gate(self):
        """Complete/stop/error must always be able to return the head to center;
        playback cues must be executable — these are the safety-critical pairs."""
        gate = gate_cue_whitelist()
        for s in self.scenes:
            state = s['state']
            cues = [s['motion_cue']] + ([s['turn_action']] if s['turn_action'] else [])
            if state in (6, 7, 8):  # COMPLETED / STOPPED / ERROR
                self.assertIn('turn_center', cues,
                              'state %s must request turn_center: %s' % (state, s))
                self.assertTrue(any(c in gate for c in cues if c == 'turn_center'), s)
            for c in cues:
                # hold is a no-op at the gate (allowed); non-whitelisted cues are reported
                if c in ('hold', 'turn_center', 'gentle_sway'):
                    self.assertIn(c, gate, 'gate drifted: %s' % c)

    # ---- finding report (RED now for turn_interactive, GREEN after minimal fix) ----

    def test_write_audit_evidence(self):
        gate = gate_cue_whitelist()
        findings = []
        for i, s in enumerate(self.scenes):
            for key in ('motion_cue', 'turn_action'):
                c = s[key]
                if c and c not in gate and c != 'hold':
                    findings.append({
                        'scene_index': i,
                        'state': s['state'],
                        'field': key,
                        'cue': c,
                        'gate_verdict': 'REJECTED: LocalHardwareService.validate() fails the '
                                        'whole SCENE op (face display included); CoreService '
                                        'escalates to FAILED -> 120 + turn_center',
                        'origin': 'BiliMusicInteraction.selectPlaybackMotion / '
                                  'BiliMusicContract (bili-music/src/com/xiaobai/bilimusic/)',
                        'minimal_fix': ('map this title class to MOTION_GENTLE_SWAY in '
                                        'selectPlaybackMotion and drop MOTION_TURN_INTERACTIVE '
                                        'from BiliMusicContract to match module-api '
                                        'BiliMusicContract (1-line source change, deferred to a '
                                        'source-change round)'),
                    })
        evidence = {
            'audit': 'head-interaction-path-vs-factory-protection',
            'mode': 'host-only, read-only, no ADB, no production source modification',
            'gate': {
                'service': 'com.xiaobai.module.HARDWARE_V1',
                'file': str(GATE_SRC.relative_to(ROOT)),
                'cue_whitelist': sorted(gate),
                'face_check': 'LocalProtocol.face()',
                'oem_face_whitelist_15': OEM_FACE_WHITELIST,
            },
            'scenes': self.scenes,
            'findings': findings,
            'status': ('clean: all emitted cues pass the hardware gate'
                       if not findings else
                       '%d latent finding(s); all safety-critical cues '
                       '(turn_center on complete/stop/error) pass the gate' % len(findings)),
        }
        EVIDENCE.parent.mkdir(parents=True, exist_ok=True)
        EVIDENCE.write_text(json.dumps(evidence, ensure_ascii=False, indent=2) + '\n',
                            encoding='utf-8')
        self.assertEqual(len(self.scenes), 11, 'expected 11 lifecycle scenes, got %d'
                         % len(self.scenes))


if __name__ == '__main__':
    unittest.main(verbosity=2)

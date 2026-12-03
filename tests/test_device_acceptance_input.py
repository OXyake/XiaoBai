"""Host-only execution of actual acceptance source, VAD and capture code."""
import os
from pathlib import Path
import struct
import subprocess
import tempfile
import unittest
from acceptance_host_fixtures import STUBS

ROOT = Path(__file__).resolve().parents[1]
SOURCE = Path(os.environ.get('XIAOBAI_ACCEPTANCE_SOURCE', ROOT / 'device/tests/src/com/xiaobai/core/DeviceAcceptance.java'))

def chunk(tag, body):
    return tag + struct.pack('<I', len(body)) + body + (b'\0' if len(body) % 2 else b'')

def riff(body):
    return b'RIFF' + struct.pack('<I', len(body) + 4) + b'WAVE' + body

def fmt(**kwargs):
    values = dict(codec=1, channels=1, rate=16000, byte_rate=32000, align=2, bits=16)
    values.update(kwargs)
    return struct.pack('<HHIIHH', *values.values())

PCM = struct.pack('<hhhh', 0, 32767, -32768, -1)
FMT = chunk(b'fmt ', fmt())
DATA = chunk(b'data', PCM)
WAV_CASES = {
    'valid': (riff(FMT + DATA), 4),
    'fmt18': (riff(chunk(b'fmt ', fmt()+b'\0\0') + DATA), 4),
    'odd_metadata': (riff(chunk(b'JUNK',b'abc') + FMT + DATA + chunk(b'LIST',b'z')), 4),
    'max_samples': (riff(FMT + chunk(b'data',bytes(96000*2))), 96000),
    'bad_riff': (b'RIFX' + riff(FMT+DATA)[4:], 'invalid'),
    'bad_wave': (riff(FMT+DATA)[:8] + b'XXXX' + riff(FMT+DATA)[12:], 'invalid'),
    'riff_size_short': (b'RIFF'+struct.pack('<I',4)+b'WAVE'+FMT+DATA, 'invalid'),
    'riff_size_large': (b'RIFF'+struct.pack('<I',0xffffffff)+b'WAVE'+FMT+DATA, 'invalid'),
    'missing_fmt': (riff(chunk(b'JUNK',bytes(16))+DATA), 'invalid'),
    'missing_data': (riff(FMT+chunk(b'JUNK',bytes(8))), 'invalid'),
    'data_first': (riff(DATA+FMT), 'invalid'),
    'duplicate_fmt': (riff(FMT+FMT+DATA), 'invalid'),
    'duplicate_data': (riff(FMT+DATA+DATA), 'invalid'),
    'empty_data': (riff(FMT+chunk(b'data',b'')), 'invalid'),
    'odd_data': (riff(FMT+chunk(b'data',b'123')), 'invalid'),
    'too_many_samples': (riff(FMT+chunk(b'data',bytes(96001*2))), 'invalid'),
    'too_large_file': (riff(FMT+chunk(b'data',bytes(256044))), 'invalid'),
    'truncated_data': (riff(FMT+b'data'+struct.pack('<I',200)+b'12'), 'invalid'),
    'unsigned_chunk': (riff(FMT+b'data'+struct.pack('<I',0xffffffff)+b'12'), 'invalid'),
    'missing_padding': (riff(FMT+DATA+b'JUNK'+struct.pack('<I',1)+b'x'), 'invalid'),
    'trailing_header': (riff(FMT+DATA+b'JUN'), 'invalid'),
    'trailing_bad_chunk': (riff(FMT+DATA+b'JUNK'+struct.pack('<I',5)), 'invalid'),
    'short_fmt': (riff(chunk(b'fmt ',b'12')+DATA+chunk(b'JUNK',bytes(20))), 'invalid'),
    'bad_extension': (riff(chunk(b'fmt ',fmt()+b'\1\0')+DATA), 'invalid'),
}
for key, value in [('codec',3),('channels',2),('rate',44100),('byte_rate',16000),('align',4),('bits',8)]:
    WAV_CASES[key] = (riff(chunk(b'fmt ',fmt(**{key:value}))+DATA), 'invalid')

CASES = (
    'arg-pcm','arg-command','arg-expect','arg-expect2','arg-weather_city','arg-listen','arg-wait_ms','arg-vad','arg-typed','arg-expect-no-input',
    'weather-absent','weather-existing','weather-types','weather-integer','weather-failure','weather-start-fail','weather-bind-false','weather-bind-throw',
    'weather-override-fail','weather-restore-fail','weather-restore-mismatch',
    'cleanup-stop','cleanup-listening','cleanup-mismatch','cleanup-observer','cleanup-unbind','cleanup-multiple',
    'main-error','disconnect','observe-error','bad-binder','ready-timeout',
    'file-success','file-vad','file-initial-enabled','file-invalid','file-missing','file-action-fail','file-segment-fail','file-blocked','file-enable-fail','file-drain-timeout','file-silent','file-split',
    'vad-success','vad-silent','vad-split','vad-status-fail',
)

class DeviceAcceptanceInputTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory(prefix='acceptance-input-host-')
        cls.addClassCleanup(cls.tmp.cleanup)
        cls.folder = Path(cls.tmp.name)
        sources = [SOURCE, ROOT/'offline-core/src/com/xiaobai/core/PcmVad.java', ROOT/'offline-core/src/com/xiaobai/core/MicCapture.java', ROOT/'tests/java/acceptance/AcceptanceInputHarness.java']
        sources.append(ROOT/'offline-core/src/com/xiaobai/core/MicFrameStats.java')
        for name, body in STUBS.items():
            p = cls.folder/name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(body)
            sources.append(p)
        p = subprocess.run(['javac','-encoding','UTF-8','-d',str(cls.folder),*map(str,sources)],capture_output=True,text=True,timeout=45)
        if p.returncode:
            raise AssertionError(p.stdout+p.stderr)
        speech = struct.pack('<'+'h'*8192,*[9000 if i%2 else -9000 for i in range(8192)])
        cls.speech = cls.folder/'speech.wav'
        cls.speech.write_bytes(riff(FMT+chunk(b'data',speech)))
        (cls.folder/'invalid.wav').write_bytes(WAV_CASES['channels'][0])
        (cls.folder/'silent.wav').write_bytes(riff(FMT+chunk(b'data',bytes(16384))))
        (cls.folder/'split.wav').write_bytes(riff(FMT+chunk(b'data',speech+bytes(36000)+speech)))

    def run_java(self, *args):
        p = subprocess.run(['java','-cp',str(self.folder),'com.xiaobai.core.AcceptanceInputHarness',*map(str,args)],capture_output=True,text=True,timeout=12)
        self.assertEqual(p.returncode,0,p.stdout+p.stderr)
        self.assertIn('PASS '+str(args[0]),p.stdout)

    def run_case(self, name):
        path = self.speech
        for fixture in ('invalid','silent','split'):
            if name == 'file-'+fixture:
                path = self.folder/(fixture+'.wav')
        self.run_java(name, path)

def add_case(name):
    def test(self): self.run_case(name)
    setattr(DeviceAcceptanceInputTests,'test_'+name.replace('-','_'),test)

for name in CASES: add_case(name)

def add_wav(name, body, expected):
    def test(self):
        path = self.folder/('wav-'+name+'.wav')
        path.write_bytes(body)
        self.run_java('wav',path,expected)
    setattr(DeviceAcceptanceInputTests,'test_wav_'+name,test)

for name, (body, expected) in WAV_CASES.items(): add_wav(name,body,expected)

if __name__ == '__main__': unittest.main(verbosity=2)

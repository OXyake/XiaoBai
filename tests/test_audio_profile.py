"""Host-only tests for numeric, verified audio profile; no ADB/real ALSA."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
CGI = ROOT / 'device/hardware/cgi-bin/audio_profile'

class AudioProfileRegression(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(dir=os.environ.get('TMPDIR', '/root/.hermes/cache/scratch'))
        self.addCleanup(self.tmp.cleanup)
        self.d = Path(self.tmp.name)
        self.mix = self.d / 'tinymix'
        self.mix.write_text('''#!/usr/bin/python3
import sys,os,json
p=os.environ['STATE'];s=json.load(open(p)) if os.path.exists(p) else {'0':0,'9':31,'7':7,'12':6,'1':6,'13':0,'19':0}
a=sys.argv[1:]
with open(os.environ['TRACE'],'a') as f:f.write(json.dumps(a)+'\\n')
if not a[0].isdigit() or os.environ.get('FAIL')=='1':sys.exit(1)
if len(a)==2:
 s[a[0]]=int(a[1])
 if a[0] in ['13','19']:s['0']=0;s['9']=31
 json.dump(s,open(p,'w'))
else:
 names={'0':'Master Playback Volume','9':'Lineout volume control','7':'MIC1 boost AMP gain control','12':'ADC input gain ctrl','1':'MIC1_G boost stage output mixer control','13':'Audio Spk Switch','19':'Audio speaker out'}
 v=s[a[0]]
 if os.environ.get('BAD')=='1':v='corrupt'
 elif a[0] in ['13','19']:v='On' if v==1 else 'Off'
 print(names[a[0]]+': '+str(v)+(' (range 0->63)' if a[0] not in ['13','19'] else ''))
''')
        self.mix.chmod(0o755)
        self.env = dict(os.environ, XB_BUSYBOX=shutil.which('busybox'), XB_TINYMIX=str(self.mix),
                        XB_MIXER_LOCK=str(self.d / 'lock'), STATE=str(self.d / 'state.json'), TRACE=str(self.d / 'trace'),
                        REMOTE_ADDR='127.0.0.1', REQUEST_METHOD='GET')

    def request(self, query, **env):
        self.assertTrue(CGI.is_file(), 'missing verified audio profile CGI')
        r = subprocess.run(['/bin/sh', str(CGI)], env=dict(self.env, QUERY_STRING=query, **env), capture_output=True, text=True, timeout=12)
        self.assertEqual(0, r.returncode, r.stderr)
        headers, body = r.stdout.replace('\r\n', '\n').split('\n\n', 1)
        return headers, json.loads(body)

    def test_profile_keeps_numeric_order_and_real_readback(self):
        for step in (3, 10, 15):
            headers, body = self.request('step=' + str(step))
            self.assertNotIn('Status:', headers)
            self.assertTrue(body['ok'])
            self.assertEqual(body['lineout'], step * 31 // 15)
            self.assertEqual(body['master'], step * 63 // 15)
            self.assertEqual(body['mic_boost'], 4)
            self.assertEqual(body['adc_gain'], 5)
            self.assertEqual(body['mic_mixer'], 5)
            state = json.loads((self.d / 'state.json').read_text())
            self.assertEqual(state['7'], 4)
            self.assertEqual(state['0'], step * 63 // 15)
        calls = [json.loads(s) for s in (self.d / 'trace').read_text().splitlines()]
        self.assertEqual(calls[:4], [['13','1'],['19','1'],['9','6'],['0','12']])
        self.assertTrue(all(c[0].isdigit() for c in calls))

    def test_unauthorized_and_bad_query_never_touch_hardware(self):
        for query in ('step=0', 'step=16', 'step=03', 'step=3;id', 'cmd=id', 'step=3&x=1', ''):
            h, b = self.request(query)
            self.assertIn('400', h)
            self.assertFalse(b['ok'])
        h, b = self.request('step=3', REMOTE_ADDR='192.168.124.3')
        self.assertIn('403', h)
        self.assertFalse((self.d / 'trace').exists())

    def test_error_or_bad_readback_never_confirms_success(self):
        for env in ({'FAIL':'1'}, {'BAD':'1'}):
            h, b = self.request('step=10', **env)
            self.assertIn('503', h)
            self.assertFalse(b['ok'])
            self.assertFalse((self.d / 'lock').exists())

if __name__ == '__main__': unittest.main(verbosity=2)

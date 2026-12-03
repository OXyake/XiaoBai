"""Host structural guard for the actual JNI boundary; no device/native execution."""
import pathlib
import unittest
ROOT = pathlib.Path(__file__).resolve().parents[1]

class LifecycleOrder(unittest.TestCase):
    def test_capture_retains_cae_until_process_exit(self):
        source = (ROOT/'src/com/xiaobai/probe/WakeMinimal.java').read_text()
        self.assertIn('if(caeReady && !args.mode.equals("capture"))', source,
                      'capture must not destroy CAE before decode or process exit')
        finish = source[source.index('} finally {', source.index('private void run')):source.index('private void captureAndDecode')]
        self.assertLess(finish.index('window.close();'), finish.index('prompt.close();'))
        self.assertLess(finish.index('prompt.close();'), finish.index('AlsaJni.pcm_close(h)'))
        decode = source[source.index('private void captureAndDecode'):source.index('public static void main')]
        self.assertLess(decode.index('run(args,'), decode.index('window.take()'))
        self.assertLess(decode.index('window.take()'), decode.index('decoder.decode(pcm,pcm.length)'))
        self.assertLess(decode.index('decoder.decode(pcm,pcm.length)'), decode.index('window.erase()'))
        self.assertLess(decode.index('Arrays.fill(pcm,(short)0)'), decode.index('decoder.close()'))
        self.assertNotIn('CAEDestroy', decode)
        self.assertIn('Runtime.getRuntime().halt(status)', source)

if __name__ == '__main__': unittest.main()

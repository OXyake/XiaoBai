from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]


class SerialMotorTests(unittest.TestCase):
    def test_host_harness(self):
        """Compile and run the host-only motor protocol/lifecycle harness."""
        with tempfile.TemporaryDirectory(prefix='serial-motor-test-') as directory:
            build = Path(directory)
            sources = [ROOT / 'hardware-module/src/com/xiaobai/hardware/SerialMotor.java',
                       ROOT / 'hardware-module/tests/SerialMotorTest.java']
            compiled = subprocess.run(['javac', '-d', str(build), *map(str, sources)],
                                      capture_output=True, text=True, timeout=30)
            self.assertEqual(compiled.returncode, 0, compiled.stdout + compiled.stderr)
            for case in ('frames',):
                result = subprocess.run(['java', '-cp', str(build), 'com.xiaobai.hardware.SerialMotorTest', case],
                                        capture_output=True, text=True, timeout=15)
                self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
                self.assertIn('PASS ' + case, result.stdout)


if __name__ == '__main__':
    unittest.main(verbosity=2)

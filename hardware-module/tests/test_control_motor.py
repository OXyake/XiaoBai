from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]


class ControlMotorTests(unittest.TestCase):
    def test_service_releases_motor_on_heartbeat_or_control_release(self):
        service = (ROOT / 'hardware-module/src/com/xiaobai/hardware/LocalHardwareService.java').read_text()
        self.assertIn('motor.endExclusive()', service)

    def test_transport_lifecycle(self):
        with tempfile.TemporaryDirectory(prefix='control-motor-') as directory:
            source = ROOT / 'hardware-module/src/com/xiaobai/hardware/SerialMotor.java'
            harness = ROOT / 'hardware-module/tests/ControlMotorTest.java'
            compile_result = subprocess.run(['javac', '-d', directory, str(source), str(harness)],
                                            capture_output=True, text=True, timeout=30)
            self.assertEqual(compile_result.returncode, 0, compile_result.stdout + compile_result.stderr)
            for case in ('cancel', 'replacement', 'explicit-center', 'exclusive'):
                with self.subTest(case=case):
                    result = subprocess.run(['java', '-cp', directory, 'com.xiaobai.hardware.ControlMotorTest', case],
                                            capture_output=True, text=True, timeout=12)
                    self.assertEqual(result.returncode, 0, result.stdout + result.stderr)


if __name__ == '__main__':
    unittest.main(verbosity=2)

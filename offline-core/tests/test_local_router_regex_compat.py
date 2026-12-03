"""Source guard for the API19 ICU static-initializer crash; host-only."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]


class LocalRouterRegexCompatibilityTests(unittest.TestCase):
    def test_api19_explicit_han_range(self):
        source = (ROOT / 'offline-core/src/com/xiaobai/core/LocalRouter.java').read_text()
        self.assertNotIn('IsHan', source, 'API19 ICU rejects this Unicode property alias')
        self.assertIn('[一-鿿]{2,20}', source)
        self.assertEqual(ord('一'), 0x4E00)
        self.assertEqual(ord('鿿'), 0x9FFF)


if __name__ == '__main__':
    unittest.main(verbosity=2)

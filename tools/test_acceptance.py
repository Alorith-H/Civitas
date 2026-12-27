"""Offline failure-path checks, run with python -B tools/test_acceptance.py."""
import contextlib
import io
from pathlib import Path
import sys
import tempfile
import time
import unittest
from unittest.mock import patch

import acceptance as suite


class AcceptanceTests(unittest.TestCase):
    def test_logic_failure(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            tests = root / 'negative'
            tests.mkdir()
            (tests / 'LogicCoreTests.java').write_text(
                'package com.civitas.ai.core; public class LogicCoreTests {'
                ' public static void main(String[] args) {assert false : "negative-control";}}',
                encoding='utf8')
            real = suite.logic
            with patch.object(suite, 'BUILD', root), patch.object(sys, 'argv', ['runner', '--case', 'logic']), \
                    patch.object(suite, 'logic', lambda f, d: real(f, d, tests)):
                self.assertEqual(1, suite.main())
            self.assertIn('negative-control', next(root.rglob('logic.log')).read_text(errors='replace'))

    def test_timeout(self):
        with tempfile.TemporaryDirectory() as tmp:
            def sleeper(folder, deadline, record):
                suite.run([sys.executable, '-c', 'import time;time.sleep(15)'], folder / 'log', deadline)
            start = time.monotonic()
            row = suite.execute(Path(tmp), 'sleep', {'timeout': 1}, sleeper)
            self.assertEqual('TIMEOUT', row['status'])
            self.assertLess(time.monotonic() - start, 10)

    def test_invalid_tag(self):
        with patch.object(sys, 'argv', ['runner', '--tag', 'unknown']), contextlib.redirect_stderr(io.StringIO()):
            with self.assertRaises(SystemExit) as exc:
                suite.main()
            self.assertEqual(2, exc.exception.code)


if __name__ == '__main__':
    unittest.main()

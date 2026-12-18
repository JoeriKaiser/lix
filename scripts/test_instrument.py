import subprocess
import unittest
from unittest.mock import patch

from scripts import instrument


OK = """INSTRUMENTATION_STATUS: class=com.lix.app.data.Test
INSTRUMENTATION_STATUS: test=isolated
INSTRUMENTATION_STATUS_CODE: 0
INSTRUMENTATION_RESULT: stream=
OK (1 test)
INSTRUMENTATION_CODE: -1
"""


class InstrumentTest(unittest.TestCase):
    def test_completed_run(self):
        self.assertTrue(instrument.summary(OK, 0)[0])
        self.assertFalse(instrument.summary(OK, 1)[0])

    def test_failure_even_with_success_exit(self):
        failed = OK.replace("CODE: 0", "stack=private data\nINSTRUMENTATION_STATUS_CODE: -2")
        valid, report = instrument.summary(failed, 0)
        self.assertFalse(valid)
        self.assertIn("Test.isolated", report)
        self.assertNotIn("private", report)

    def test_incomplete_or_crashed(self):
        for output in ["", "OK (0 tests)\nINSTRUMENTATION_CODE: -1", OK[:-5],
                       OK.replace("1 test", "2 tests"), "shortMsg=Process crashed.\n" + OK]:
            with self.subTest(output=output):
                self.assertFalse(instrument.summary(output, 0)[0])

    @patch("scripts.instrument.subprocess.run", side_effect=subprocess.TimeoutExpired("adb", 1))
    def test_timeout(self, _run):
        self.assertEqual(1, instrument.main())

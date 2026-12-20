import unittest

from scripts.check_integrity import parse_args, warnings


class IntegrityTests(unittest.TestCase):
    def test_review_categories(self):
        for path, old, new, reason in [
            ("src/test/A.kt", "@Test", "", "test"),
            ("src/test/A.kt", "assertTrue(a)", "", "assertion"),
            ("src/androidTest/A.kt", "@Test", "@Ignore\n@Test", "disabled test"),
            ("src/test/A.kt", "for (seed in 1..30)", "for (seed in 1..3)", "simulation"),
            ("app/lint.xml", "", '<issue severity="ignore" />', "lint relaxed"),
            ("app/build.gradle.kts", "", "warningsAsErrors = false", "lint relaxed"),
            ("app/A.kt", "", '@Suppress("unused")', "suppression"),
            (".github/workflows/ci.yml", "run: make check", "", "CI check"),
            ("src/test/resources/specs/x.json", '[{"win":true}]', '[{"win":false}]', "spec"),
        ]:
            with self.subTest(path=path, expected=reason):
                result = list(warnings({path: old}, {path: new}))
                self.assertEqual(1, len(result))
                self.assertTrue(result[0][2].startswith(reason))

    def test_move_reformat_and_add(self):
        old = {"src/test/A.kt": "@Test\nassertTrue(a)\nfor(seed in 1..30)"}
        new = {"src/test/B.kt": "    @Test\nassertTrue( a )\nassertTrue(b)\nfor(seed in 1..31)"}
        self.assertEqual([], list(warnings(old, new)))

    def test_parse_args_defaults_and_overrides(self):
        default_args = parse_args([])
        self.assertEqual("main", default_args.base)
        self.assertEqual("HEAD", default_args.head)

        base_only = parse_args(["origin/main"])
        self.assertEqual("origin/main", base_only.base)
        self.assertEqual("HEAD", base_only.head)

        explicit = parse_args(["HEAD", "abc123"])
        self.assertEqual("HEAD", explicit.base)
        self.assertEqual("abc123", explicit.head)

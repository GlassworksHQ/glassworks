#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""lib/locale_tables.py writes a table for each language, and nothing for a name that isn't one."""
import os
import pathlib
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "lib"))
import locale_tables  # noqa: E402


class LocaleTablesTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.dir = pathlib.Path(tmp.name) / "locale"
        self.dir.mkdir()
        (self.dir / "old.json").write_text("{}")

    def names(self):
        return sorted(p.name for p in self.dir.iterdir())

    def test_each_language_gets_its_table_and_an_old_one_goes(self):
        locale_tables.write(self.dir, ["he", "zh-Hans"], {"he": "{\"a\":\"שעה\"}\n", "zh-Hans": "{}\n"})
        self.assertEqual(["he.json", "zh-Hans.json"], self.names())
        self.assertEqual("{\"a\":\"שעה\"}\n".encode(), (self.dir / "he.json").read_bytes())

    def test_a_name_that_is_no_language_writes_nothing(self):
        for tag in ("../en", "en/../../x", "", "en.json", "e", "en-", "en\n"):
            with self.subTest(tag), self.assertRaises(ValueError):
                locale_tables.write(self.dir, ["en", tag], {"en": "{}", tag: "{}"})
        self.assertEqual(["old.json"], self.names())

    def test_tables_that_are_not_the_languages_write_nothing(self):
        for tables in ({"en": "{}"}, {"en": "{}", "de": "{}", "fr": "{}"}):
            with self.subTest(tables), self.assertRaises(ValueError):
                locale_tables.write(self.dir, ["en", "de"], tables)
        self.assertEqual(["old.json"], self.names())


if __name__ == "__main__":
    unittest.main()

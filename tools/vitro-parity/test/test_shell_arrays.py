"""The harness's shell scripts under `set -u` on macOS's bash 3.2: an array that may be empty is expanded guarded.

bash before 4.4 treats `"${a[@]}"` of an empty array as an unset variable, so `set -u` ends the script there (device.sh
with no --cases or --shard did, PR #799's review, finding 9). `${a[@]+"${a[@]}"}` expands to nothing instead. A newer
bash doesn't fail either way, so this reads the scripts rather than running them.

    python3 -m unittest tools/vitro-parity/test/test_shell_arrays.py
"""
import glob
import os
import re
import unittest

TOOL = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


class EmptyArraysAreExpandedGuarded(unittest.TestCase):
    def test_every_array_that_starts_empty(self):
        scripts = sorted(glob.glob(os.path.join(TOOL, "**", "*.sh"), recursive=True))
        scripts = [s for s in scripts if f"{os.sep}node_modules{os.sep}" not in s]
        self.assertIn(os.path.join(TOOL, "device.sh"), scripts)
        checked = 0
        for path in scripts:
            with open(path, encoding="utf-8") as f:
                text = f.read()
            if not re.search(r"(?m)^set -[a-z]*u", text):
                continue
            for name in re.findall(r"(?m)^\s*(\w+)=\(\)\s*$", text):
                checked += 1
                for m in re.finditer(rf'(\S?)"\$\{{{name}\[@\]\}}"', text):
                    line = text.count("\n", 0, m.start()) + 1
                    self.assertEqual(m.group(1), "+", f"{os.path.relpath(path, TOOL)}:{line}: \"${{{name}[@]}}\" "
                                     f"fails under set -u on bash 3.2 when it's empty; use ${{{name}[@]+\"${{{name}[@]}}\"}}")
        self.assertGreaterEqual(checked, 4)


if __name__ == "__main__":
    unittest.main()

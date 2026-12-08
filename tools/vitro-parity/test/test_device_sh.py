"""tools/vitro-parity/device.sh: Gradle lock/no-daemon wrappers and APK reuse flags.

    python3 -m unittest tools/vitro-parity/test/test_device_sh.py
"""
import os
import shutil
import stat
import subprocess
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
TOOL = os.path.dirname(HERE)
DEVICE_SH = os.path.join(TOOL, "device.sh")


def _write_exec(path, body):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(body)
    os.chmod(path, os.stat(path).st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)


@unittest.skipUnless(os.name == "posix" and shutil.which("bash"), "needs POSIX bash")
class DeviceShTest(unittest.TestCase):
    def _run_device_sh(self, args, extra_env=None):
        with tempfile.TemporaryDirectory() as tmp:
            repo = os.path.join(tmp, "repo")
            tools_dir = os.path.join(repo, "tools", "vitro-parity")
            bin_dir = os.path.join(tmp, "bin")
            log_path = os.path.join(tmp, "calls.log")
            os.makedirs(tools_dir, exist_ok=True)
            os.makedirs(bin_dir, exist_ok=True)

            shutil.copy2(DEVICE_SH, os.path.join(tools_dir, "device.sh"))

            # Fake adb: answers `shell getprop ro.product.cpu.abi`.
            _write_exec(
                os.path.join(bin_dir, "adb"),
                f'#!/usr/bin/env bash\necho "adb:$*" >> "{log_path}"\necho x86_64\n',
            )
            # Fake flock: logs the lock file and execs the wrapped command.
            _write_exec(
                os.path.join(bin_dir, "flock"),
                f'#!/usr/bin/env bash\necho "flock:$1:$2" >> "{log_path}"\nshift\nexec "$@"\n',
            )
            # Fake node: logs its arguments (device.mjs invocation).
            _write_exec(
                os.path.join(bin_dir, "node"),
                f'#!/usr/bin/env bash\necho "node:$*" >> "{log_path}"\n',
            )
            # Fake gradlew inside the temp repo.
            _write_exec(
                os.path.join(repo, "gradlew"),
                f'#!/usr/bin/env bash\necho "gradlew:$*" >> "{log_path}"\n',
            )

            env = os.environ.copy()
            env["PATH"] = f"{bin_dir}:{env.get('PATH', '')}"
            env["ADB"] = os.path.join(bin_dir, "adb")
            env["ANDROID_SERIAL"] = "emulator-5584"
            env.pop("GRADLE_LOCK", None)
            env.pop("GRADLE_NO_DAEMON", None)
            if extra_env:
                env.update(extra_env)

            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"), *args],
                cwd=repo,
                env=env,
                capture_output=True,
                text=True,
            )
            if os.path.exists(log_path):
                with open(log_path, encoding="utf-8") as f:
                    calls = f.read().splitlines()
            else:
                calls = []
            return proc, calls

    def test_defaults_run_gradlew_without_flock_or_no_daemon(self):
        proc, calls = self._run_device_sh(["--cases", "tile-light"])
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertFalse(any(c.startswith("flock:") for c in calls), calls)
        gradlew_calls = [c for c in calls if c.startswith("gradlew:")]
        self.assertEqual(len(gradlew_calls), 2, calls)
        self.assertIn("--max-workers=2", gradlew_calls[0])
        self.assertNotIn("--no-daemon", gradlew_calls[0])
        self.assertNotIn("--no-daemon", gradlew_calls[1])

    def test_gradle_lock_and_no_daemon_wrap_only_gradlew_not_device_mjs(self):
        proc, calls = self._run_device_sh(
            ["--cases", "tile-light"],
            extra_env={"GRADLE_LOCK": "/tmp/gw-heavy.lock", "GRADLE_NO_DAEMON": "1"},
        )
        self.assertEqual(proc.returncode, 0, proc.stderr)
        flock_calls = [c for c in calls if c.startswith("flock:")]
        self.assertEqual(len(flock_calls), 2, calls)
        for fc in flock_calls:
            self.assertTrue(fc.startswith("flock:/tmp/gw-heavy.lock:"), fc)
            self.assertTrue(fc.endswith("/gradlew"), fc)
        gradlew_calls = [c for c in calls if c.startswith("gradlew:")]
        self.assertEqual(len(gradlew_calls), 2, calls)
        for gc in gradlew_calls:
            self.assertIn("--max-workers=2", gc)
            self.assertIn("--no-daemon", gc)
        # node device.mjs ran outside flock.
        node_idx = next(i for i, c in enumerate(calls) if c.startswith("node:"))
        self.assertFalse(calls[node_idx - 1].startswith("flock:"), calls)

    def test_apk_and_no_install_skip_apk_build_and_forward_no_install(self):
        proc, calls = self._run_device_sh(
            ["--apk", "/tmp/prebuilt.apk", "--no-install", "--no-compare", "--cases", "tile-light"],
            extra_env={"GRADLE_LOCK": "/tmp/gw-heavy.lock", "GRADLE_NO_DAEMON": "1"},
        )
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertFalse(any(c.startswith("gradlew:") for c in calls), calls)
        self.assertFalse(any(c.startswith("flock:") for c in calls), calls)
        node_calls = [c for c in calls if c.startswith("node:")]
        self.assertEqual(len(node_calls), 1, calls)
        self.assertIn("--apk /tmp/prebuilt.apk", node_calls[0])
        self.assertIn("--no-install", node_calls[0])


if __name__ == "__main__":
    unittest.main()

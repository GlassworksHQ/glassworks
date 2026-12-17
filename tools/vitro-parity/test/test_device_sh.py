"""tools/vitro-parity/device.sh & device-status.sh: slot locking, deadlock-free ordering, timeouts, and status.

    python3 -m unittest tools/vitro-parity/test/test_device_sh.py
"""
import fcntl
import os
import shutil
import signal
import stat
import subprocess
import tempfile
import threading
import time
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
TOOL = os.path.dirname(HERE)
DEVICE_SH = os.path.join(TOOL, "device.sh")
STATUS_SH = os.path.join(TOOL, "device-status.sh")


def _write_exec(path, body):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(body)
    os.chmod(path, stat.S_IRWXU)


def _write_private(path, body):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(body)
    os.chmod(path, stat.S_IRUSR | stat.S_IWUSR)


def _is_locked(path):
    if not os.path.exists(path):
        return False
    fd = os.open(path, os.O_RDWR | os.O_CREAT, 0o600)
    try:
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            fcntl.flock(fd, fcntl.LOCK_UN)
            return False
        except BlockingIOError:
            return True
    finally:
        os.close(fd)


@unittest.skipUnless(os.name == "posix" and shutil.which("bash"), "needs POSIX bash")
class DeviceShTest(unittest.TestCase):
    def _setup_workspace(self, tmp, *, adb_body=None, node_body=None, gradlew_body=None, corpus_cases=None):
        repo = os.path.join(tmp, "repo")
        tools_dir = os.path.join(repo, "tools", "vitro-parity")
        bin_dir = os.path.join(tmp, "bin")
        lock_dir = os.path.join(tmp, "locks")
        log_path = os.path.join(tmp, "calls.log")
        os.makedirs(tools_dir, exist_ok=True)
        os.makedirs(bin_dir, exist_ok=True)
        os.makedirs(lock_dir, exist_ok=True)

        shutil.copy2(DEVICE_SH, os.path.join(tools_dir, "device.sh"))
        if os.path.exists(STATUS_SH):
            shutil.copy2(STATUS_SH, os.path.join(tools_dir, "device-status.sh"))

        corpus_dir = os.path.join(repo, "engines", "engine-vitro", "src", "test", "parity", "corpus")
        os.makedirs(corpus_dir, exist_ok=True)
        for cid in (corpus_cases or ["tile-light", "clock-weather-card", "clock-weather-card-strip"]):
            _write_private(os.path.join(corpus_dir, f"{cid}.json"), "{}\n")

        _write_exec(
            os.path.join(bin_dir, "adb"),
            adb_body or (
                f'#!/usr/bin/env bash\n'
                f'echo "adb:$*" >> "{log_path}"\n'
                f'case "$*" in\n'
                f'  "devices"*) printf "List of devices attached\\nemulator-5584\\tdevice\\nemulator-5586\\tdevice\\n" ;;\n'
                f'  *"get-state"*) echo device ;;\n'
                f'  *"getprop ro.product.cpu.abi"*) echo x86_64 ;;\n'
                f'  *"getprop sys.boot_completed"*) echo 1 ;;\n'
                f'esac\n'
            ),
        )
        # Keep real flock on PATH when testing real kernel locking, and log lock acquisitions via wrapper.
        real_flock = shutil.which("flock")
        self.assertIsNotNone(real_flock, "flock is required on Linux/WSL")
        _write_exec(
            os.path.join(bin_dir, "flock"),
            f'#!/usr/bin/env bash\n'
            f'if [ "${{1:-}}" != "-n" ] && [ "${{1:-}}" != "-w" ] && [ "${{1:-}}" != "-x" ] && ! [[ "${{1:-}}" =~ ^[0-9]+$ ]]; then\n'
            f'  echo "flock:$1:${{2:-}}" >> "{log_path}"\n'
            f'fi\n'
            f'exec "{real_flock}" "$@"\n',
        )
        _write_exec(
            os.path.join(bin_dir, "node"),
            node_body or (
                f'#!/usr/bin/env bash\n'
                f'echo "node:serial=${{ANDROID_SERIAL:-}}:$*" >> "{log_path}"\n'
                f'echo "device parity: fake draw done"\n'
            ),
        )
        _write_exec(
            os.path.join(repo, "gradlew"),
            gradlew_body or (
                f'#!/usr/bin/env bash\n'
                f'echo "gradlew:$*" >> "{log_path}"\n'
            ),
        )

        env = os.environ.copy()
        env["PATH"] = f"{bin_dir}:{env.get('PATH', '')}"
        env["ADB"] = os.path.join(bin_dir, "adb")
        env["ANDROID_SERIAL"] = "emulator-5584"
        env["ANDROID_ADB_SERVER_PORT"] = "5081"
        env["ADB_USB"] = "0"
        env["ADB_MDNS"] = "0"
        env["ADB_MDNS_AUTO_CONNECT"] = "0"
        env["DEVPARITY_LOCK_DIR"] = lock_dir
        env["DEVPARITY_WATCH_INTERVAL"] = "0.1"
        env["DEVPARITY_POLL_INTERVAL"] = "0.1"
        env["DEVPARITY_HEALTH_WAIT"] = "1"
        env["DEVPARITY_HEALTH_POLL"] = "0.1"
        for k in ("GRADLE_LOCK", "GRADLE_NO_DAEMON", "DEVPARITY_SLOTS", "DEVPARITY_LEGACY_LOCK",
                  "DEVPARITY_TIMEOUT_BASE", "DEVPARITY_TIMEOUT_PER_CASE", "DEVPARITY_TIMEOUT_MAX",
                  "DEVPARITY_IDLE_TIMEOUT", "DEVPARITY_HEALTH_TIMEOUT", "VITRO_DEVICE_ABI",
                  "DEVPARITY_STDOUT_QUEUE_BYTES", "DEVPARITY_WRITER_JOIN_TIMEOUT"):
            env.pop(k, None)
        return repo, tools_dir, lock_dir, log_path, env

    def _read_calls(self, log_path):
        if not os.path.exists(log_path):
            return []
        with open(log_path, encoding="utf-8") as f:
            return f.read().splitlines()

    def test_generated_helpers_are_user_only(self):
        with tempfile.TemporaryDirectory() as tmp:
            _, _, _, _, env = self._setup_workspace(tmp)
            mode = stat.S_IMODE(os.stat(env["ADB"]).st_mode)
            self.assertEqual(mode, 0o700, oct(mode))

    def test_defaults_run_gradlew_without_flock_or_no_daemon(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo, tools_dir, _, log_path, env = self._setup_workspace(tmp)
            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"), "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True,
            )
            calls = self._read_calls(log_path)
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertFalse(any(c.startswith("flock:") for c in calls), calls)
            gradlew_calls = [c for c in calls if c.startswith("gradlew:")]
            self.assertEqual(len(gradlew_calls), 2, calls)
            self.assertIn("--max-workers=2", gradlew_calls[0])
            self.assertNotIn("--no-daemon", gradlew_calls[0])
            self.assertNotIn("--no-daemon", gradlew_calls[1])

    def test_gradle_lock_and_no_daemon_wrap_only_gradlew_not_device_mjs(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo, tools_dir, _, log_path, env = self._setup_workspace(tmp)
            heavy_lock = os.path.join(tmp, "heavy.lock")
            env["GRADLE_LOCK"] = heavy_lock
            env["GRADLE_NO_DAEMON"] = "1"
            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"), "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True,
            )
            calls = self._read_calls(log_path)
            self.assertEqual(proc.returncode, 0, proc.stderr)
            flock_calls = [c for c in calls if c.startswith("flock:")]
            self.assertEqual(len(flock_calls), 2, calls)
            for fc in flock_calls:
                self.assertTrue(fc.startswith(f"flock:{heavy_lock}:"), fc)
                self.assertTrue(fc.endswith("/gradlew"), fc)
            gradlew_calls = [c for c in calls if c.startswith("gradlew:")]
            self.assertEqual(len(gradlew_calls), 2, calls)
            for gc in gradlew_calls:
                self.assertIn("--max-workers=2", gc)
                self.assertIn("--no-daemon", gc)
            node_idx = next(i for i, c in enumerate(calls) if c.startswith("node:"))
            self.assertFalse(calls[node_idx - 1].startswith("flock:"), calls)

    def test_apk_and_no_install_skip_apk_build_and_forward_no_install(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo, tools_dir, _, log_path, env = self._setup_workspace(tmp)
            heavy_lock = os.path.join(tmp, "heavy.lock")
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake-apk\n")
            env["GRADLE_LOCK"] = heavy_lock
            env["GRADLE_NO_DAEMON"] = "1"
            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-install", "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True,
            )
            calls = self._read_calls(log_path)
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertFalse(any(c.startswith("gradlew:") for c in calls), calls)
            self.assertFalse(any(c.startswith("flock:") for c in calls), calls)
            node_calls = [c for c in calls if c.startswith("node:")]
            self.assertEqual(len(node_calls), 1, calls)
            self.assertIn(f"--apk {prebuilt_apk}", node_calls[0])
            self.assertIn("--no-install", node_calls[0])

    def test_builds_apk_before_taking_slot_lock_and_releases_slot_before_compare(self):
        with tempfile.TemporaryDirectory() as tmp:
            lock_dir = os.path.join(tmp, "locks")
            log_path = os.path.join(tmp, "calls.log")
            heavy_lock = os.path.join(tmp, "heavy.lock")
            slot_a_lock = os.path.join(lock_dir, "gw-devparity-5584.lock")
            real_flock = shutil.which("flock")
            # gradlew checks whether the emulator slot lock is held while Gradle runs (must NOT be held!).
            gradlew_body = (
                f'#!/usr/bin/env bash\n'
                f'if [ -e "{slot_a_lock}" ] && ! "{real_flock}" -n "{slot_a_lock}" true 2>/dev/null; then\n'
                f'  echo "gradlew:SLOT_LOCK_HELD:$*" >> "{log_path}"\n'
                f'  exit 99\n'
                f'fi\n'
                f'echo "gradlew:slot_free:$*" >> "{log_path}"\n'
            )
            # node checks that heavy_lock is NOT held and slot_a_lock IS held while drawing!
            node_body = (
                f'#!/usr/bin/env bash\n'
                f'if [ -e "{heavy_lock}" ] && ! "{real_flock}" -n "{heavy_lock}" true 2>/dev/null; then\n'
                f'  echo "node:HEAVY_LOCK_HELD" >> "{log_path}"\n'
                f'  exit 98\n'
                f'fi\n'
                f'if "{real_flock}" -n "{slot_a_lock}" true 2>/dev/null; then\n'
                f'  echo "node:SLOT_LOCK_NOT_HELD" >> "{log_path}"\n'
                f'  exit 97\n'
                f'fi\n'
                f'echo "node:serial=${{ANDROID_SERIAL:-}}:slot_locked_heavy_free" >> "{log_path}"\n'
            )
            repo, tools_dir, _, _, env = self._setup_workspace(tmp, gradlew_body=gradlew_body, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            env["GRADLE_LOCK"] = heavy_lock
            env["GRADLE_NO_DAEMON"] = "1"
            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"), "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True,
            )
            calls = self._read_calls(log_path)
            self.assertEqual(proc.returncode, 0, f"stderr={proc.stderr}\ncalls={calls}")
            self.assertIn("node:serial=emulator-5584:slot_locked_heavy_free", calls)
            self.assertEqual(len([c for c in calls if c.startswith("gradlew:slot_free:")]), 2, calls)
            self.assertFalse(_is_locked(slot_a_lock), "slot lock must be released after exit")

    def test_picks_slot_b_when_slot_a_is_locked(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo, tools_dir, lock_dir, log_path, env = self._setup_workspace(tmp)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            slot_a = os.path.join(lock_dir, "gw-devparity-5584.lock")
            fd = os.open(slot_a, os.O_RDWR | os.O_CREAT, 0o600)
            try:
                fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                proc = subprocess.run(
                    ["bash", os.path.join(tools_dir, "device.sh"),
                     "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                    cwd=repo, env=env, capture_output=True, text=True,
                )
            finally:
                fcntl.flock(fd, fcntl.LOCK_UN)
                os.close(fd)

            calls = self._read_calls(log_path)
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertTrue(any("node:serial=emulator-5586:" in c for c in calls), calls)

    def test_picks_slot_b_when_legacy_lock_is_held(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo, tools_dir, lock_dir, log_path, env = self._setup_workspace(tmp)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            legacy_lock = os.path.join(lock_dir, "gw-devparity.lock")
            env["DEVPARITY_LEGACY_LOCK"] = legacy_lock
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            fd = os.open(legacy_lock, os.O_RDWR | os.O_CREAT, 0o600)
            try:
                fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                proc = subprocess.run(
                    ["bash", os.path.join(tools_dir, "device.sh"),
                     "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                    cwd=repo, env=env, capture_output=True, text=True,
                )
            finally:
                fcntl.flock(fd, fcntl.LOCK_UN)
                os.close(fd)

            calls = self._read_calls(log_path)
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertTrue(any("node:serial=emulator-5586:" in c for c in calls), calls)

    def test_serial_flag_overrides_slot_pool(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo, tools_dir, _, log_path, env = self._setup_workspace(tmp)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--serial", "emulator-5586", "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True,
            )
            calls = self._read_calls(log_path)
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertTrue(any("node:serial=emulator-5586:" in c for c in calls), calls)

    def test_skips_bad_slot_and_fails_clearly_when_all_slots_bad(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo, tools_dir, lock_dir, log_path, env = self._setup_workspace(tmp)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            _write_private(os.path.join(lock_dir, "gw-devparity-5584.bad"), "dead during test\n")
            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True,
            )
            calls = self._read_calls(log_path)
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertTrue(any("node:serial=emulator-5586:" in c for c in calls), calls)

            _write_private(os.path.join(lock_dir, "gw-devparity-5586.bad"), "also dead\n")
            proc2 = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True,
            )
            self.assertNotEqual(proc2.returncode, 0)
            self.assertIn("bad", proc2.stderr.lower())
            self.assertIn("reboot", proc2.stderr.lower())

    def test_total_timeout_marks_dead_emulator_slot_bad_and_releases_lock(self):
        with tempfile.TemporaryDirectory() as tmp:
            log_path = os.path.join(tmp, "calls.log")
            # Fake adb answers boot_completed=1 during slot acquisition, then fails health check after timeout.
            hc_flag = os.path.join(tmp, "timeout.started")
            node_body = f'#!/usr/bin/env bash\ntouch "{hc_flag}"\nwhile true; do echo "still working"; sleep 0.2; done\n'
            adb_body = (
                f'#!/usr/bin/env bash\n'
                f'echo "adb:$*" >> "{log_path}"\n'
                f'case "$*" in\n'
                f'  "devices"*) printf "List of devices attached\\nemulator-5584\\tdevice\\nemulator-5586\\tdevice\\n" ;;\n'
                f'  *"get-state"*) echo device ;;\n'
                f'  *"getprop sys.boot_completed"*) [ -f "{hc_flag}" ] && exit 1 || echo 1 ;;\n'
                f'  *"getprop ro.product.cpu.abi"*) echo x86_64 ;;\n'
                f'esac\n'
            )
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, adb_body=adb_body, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            env["DEVPARITY_TIMEOUT_BASE"] = "1"
            env["DEVPARITY_TIMEOUT_PER_CASE"] = "1"
            env["DEVPARITY_TIMEOUT_MAX"] = "2"
            env["DEVPARITY_IDLE_TIMEOUT"] = "30"
            env["DEVPARITY_HEALTH_TIMEOUT"] = "2"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True, timeout=15,
            )
            self.assertNotEqual(proc.returncode, 0)
            bad_file = os.path.join(lock_dir, "gw-devparity-5584.bad")
            self.assertTrue(os.path.exists(bad_file), f"expected bad marker; stderr={proc.stderr}")
            with open(bad_file, encoding="utf-8") as f:
                reason = f.read()
            self.assertIn("emulator-5584", reason)
            self.assertIn("reboot", proc.stderr.lower())
            self.assertFalse(_is_locked(os.path.join(lock_dir, "gw-devparity-5584.lock")))

    def test_no_progress_watchdog_kills_stalled_run_and_keeps_healthy_slot(self):
        with tempfile.TemporaryDirectory() as tmp:
            node_body = '#!/usr/bin/env bash\necho "starting"\nsleep 30\n'
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            env["DEVPARITY_TIMEOUT_BASE"] = "30"
            env["DEVPARITY_TIMEOUT_PER_CASE"] = "30"
            env["DEVPARITY_TIMEOUT_MAX"] = "60"
            env["DEVPARITY_IDLE_TIMEOUT"] = "1"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            t0 = time.monotonic()
            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True, timeout=15,
            )
            elapsed = time.monotonic() - t0
            self.assertNotEqual(proc.returncode, 0)
            self.assertLess(elapsed, 8.0, f"watchdog should kill stalled run quickly (took {elapsed:.1f}s)")
            self.assertIn("no progress", proc.stderr.lower())
            # Healthy emulator answers sys.boot_completed=1, so slot must NOT be marked bad.
            self.assertFalse(os.path.exists(os.path.join(lock_dir, "gw-devparity-5584.bad")))
            self.assertFalse(_is_locked(os.path.join(lock_dir, "gw-devparity-5584.lock")))

    def test_sigkill_releases_slot_lock_via_kernel_fd(self):
        with tempfile.TemporaryDirectory() as tmp:
            pid_file = os.path.join(tmp, "node.pid")
            node_body = f'#!/usr/bin/env bash\necho $$ > "{pid_file}"\nsleep 30\n'
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            slot_lock = os.path.join(lock_dir, "gw-devparity-5584.lock")
            proc = subprocess.Popen(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
                start_new_session=True,
            )
            node_pid = None
            try:
                deadline = time.monotonic() + 10
                while not (os.path.exists(pid_file) and os.path.getsize(pid_file) > 0) and time.monotonic() < deadline:
                    time.sleep(0.05)
                self.assertTrue(os.path.exists(pid_file), "fake node never started")
                with open(pid_file, encoding="utf-8") as f:
                    node_pid = int(f.read().strip())
                self.assertTrue(_is_locked(slot_lock), "slot lock should be held while drawing")
                os.kill(proc.pid, signal.SIGKILL)
                proc.wait(timeout=5)
                # Supervisor catches PR_SET_PDEATHSIG(SIGTERM), kills fake node, then exits releasing the slot lock.
                deadline = time.monotonic() + 5
                while time.monotonic() < deadline:
                    node_alive = True
                    try:
                        os.kill(node_pid, 0)
                    except ProcessLookupError:
                        node_alive = False
                    if not node_alive and not _is_locked(slot_lock):
                        break
                    time.sleep(0.05)
                self.assertFalse(_is_locked(slot_lock), "slot lock must be released after SIGKILL")
                with self.assertRaises(ProcessLookupError):
                    os.kill(node_pid, 0)
            finally:
                if node_pid is not None:
                    try:
                        os.killpg(node_pid, signal.SIGKILL)
                    except ProcessLookupError:
                        pass
                try:
                    os.killpg(proc.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
                proc.stdout.close()
                proc.stderr.close()

    def test_sigterm_device_sh_kills_device_mjs_and_releases_slot_lock(self):
        with tempfile.TemporaryDirectory() as tmp:
            pid_file = os.path.join(tmp, "node.pid")
            node_body = f'#!/usr/bin/env bash\necho $$ > "{pid_file}"\nsleep 30\n'
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            slot_lock = os.path.join(lock_dir, "gw-devparity-5584.lock")
            proc = subprocess.Popen(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
                start_new_session=True,
            )
            node_pid = None
            try:
                deadline = time.monotonic() + 10
                while not (os.path.exists(pid_file) and os.path.getsize(pid_file) > 0) and time.monotonic() < deadline:
                    time.sleep(0.05)
                self.assertTrue(os.path.exists(pid_file), "fake node never started")
                with open(pid_file, encoding="utf-8") as f:
                    node_pid = int(f.read().strip())
                self.assertTrue(_is_locked(slot_lock), "slot lock should be held while drawing")
                os.kill(proc.pid, signal.SIGTERM)
                proc.wait(timeout=5)
                deadline = time.monotonic() + 3
                while time.monotonic() < deadline:
                    try:
                        os.kill(node_pid, 0)
                    except ProcessLookupError:
                        break
                    time.sleep(0.05)
                with self.assertRaises(ProcessLookupError, msg="fake node must die when device.sh gets SIGTERM"):
                    os.kill(node_pid, 0)
                self.assertFalse(_is_locked(slot_lock), "slot lock must be released after SIGTERM")
            finally:
                if node_pid is not None:
                    try:
                        os.killpg(node_pid, signal.SIGKILL)
                    except ProcessLookupError:
                        pass
                try:
                    os.killpg(proc.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
                proc.stdout.close()
                proc.stderr.close()

    @unittest.skipUnless(os.path.isdir("/proc/self/fd"), "needs /proc/self/fd (Linux/WSL)")
    def test_health_check_adb_does_not_inherit_slot_lock_fds(self):
        with tempfile.TemporaryDirectory() as tmp:
            log_path = os.path.join(tmp, "calls.log")
            node_body = '#!/usr/bin/env bash\necho "starting"\nsleep 30\n'
            adb_body = (
                f'#!/usr/bin/env bash\n'
                f'if [ -e /proc/self/fd/8 ] || [ -e /proc/self/fd/9 ]; then\n'
                f'  echo "adb:LEAKED_LOCK_FD:$*" >> "{log_path}"\n'
                f'  exit 99\n'
                f'fi\n'
                f'echo "adb:clean_fds:$*" >> "{log_path}"\n'
                f'case "$*" in\n'
                f'  "devices"*) printf "List of devices attached\\nemulator-5584\\tdevice\\nemulator-5586\\tdevice\\n" ;;\n'
                f'  *"get-state"*) echo device ;;\n'
                f'  *) echo 1 ;;\n'
                f'esac\n'
            )
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, adb_body=adb_body, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            legacy_lock = os.path.join(lock_dir, "gw-devparity.lock")
            _write_private(legacy_lock, "")
            env["DEVPARITY_LEGACY_LOCK"] = legacy_lock
            env["DEVPARITY_TIMEOUT_BASE"] = "30"
            env["DEVPARITY_TIMEOUT_PER_CASE"] = "30"
            env["DEVPARITY_TIMEOUT_MAX"] = "60"
            env["DEVPARITY_IDLE_TIMEOUT"] = "1"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True, timeout=15,
            )
            calls = self._read_calls(log_path)
            self.assertNotEqual(proc.returncode, 0)
            self.assertFalse(any("LEAKED_LOCK_FD" in c for c in calls), calls)
            self.assertTrue(any("adb:clean_fds:" in c and "sys.boot_completed" in c for c in calls), calls)

    def test_serial_5586_does_not_wait_on_legacy_lock(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo, tools_dir, lock_dir, log_path, env = self._setup_workspace(tmp)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            legacy_lock = os.path.join(lock_dir, "gw-devparity.lock")
            env["DEVPARITY_LEGACY_LOCK"] = legacy_lock
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            fd = os.open(legacy_lock, os.O_RDWR | os.O_CREAT, 0o600)
            try:
                fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                proc = subprocess.run(
                    ["bash", os.path.join(tools_dir, "device.sh"),
                     "--serial", "emulator-5586", "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                    cwd=repo, env=env, capture_output=True, text=True, timeout=10,
                )
            finally:
                fcntl.flock(fd, fcntl.LOCK_UN)
                os.close(fd)

            calls = self._read_calls(log_path)
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertTrue(any("node:serial=emulator-5586:" in c for c in calls), calls)

    @unittest.skipUnless(os.path.isdir("/proc/self/fd"), "needs /proc/self/fd (Linux/WSL)")
    def test_waiter_rechecks_bad_marker_after_acquiring_lock(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo, tools_dir, lock_dir, log_path, env = self._setup_workspace(tmp)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            # Simulate the TOCTOU window deterministically: the slot A .bad file appears ONLY after `flock -n 8`
            # succeeds on gw-devparity-5584.lock (not before the outer healthy-slot scan).
            real_flock = shutil.which("flock")
            bin_dir = os.path.join(tmp, "bin")
            slot_a_lock = os.path.join(lock_dir, "gw-devparity-5584.lock")
            slot_a_bad = os.path.join(lock_dir, "gw-devparity-5584.bad")
            _write_exec(
                os.path.join(bin_dir, "flock"),
                f'#!/usr/bin/env bash\n'
                f'"{real_flock}" "$@"\n'
                f'rc=$?\n'
                f'if [ "$rc" = 0 ] && [ "${{1:-}}" = "-n" ] && [ "${{2:-}}" = "8" ]; then\n'
                f'  target=$(readlink -f /proc/self/fd/8 2>/dev/null || true)\n'
                f'  if [ "$target" = "{slot_a_lock}" ]; then\n'
                f'    printf "died right before release\\n" > "{slot_a_bad}"\n'
                f'    chmod 600 "{slot_a_bad}"\n'
                f'  fi\n'
                f'fi\n'
                f'exit "$rc"\n',
            )

            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True, timeout=10,
            )
            calls = self._read_calls(log_path)
            self.assertEqual(proc.returncode, 0, f"stdout={proc.stdout}\nstderr={proc.stderr}")
            self.assertTrue(any("node:serial=emulator-5586:" in c for c in calls), calls)
            self.assertFalse(any("node:serial=emulator-5584:" in c for c in calls), calls)

    def test_android_serial_only_takes_slot_lock_when_lockfile_exists_and_enforces_adb_safety(self):
        with tempfile.TemporaryDirectory() as tmp:
            real_flock = shutil.which("flock")
            log_path = os.path.join(tmp, "calls.log")
            lock_dir = os.path.join(tmp, "locks")
            slot_a = os.path.join(lock_dir, "gw-devparity-5584.lock")
            node_body = (
                f'#!/usr/bin/env bash\n'
                f'if "{real_flock}" -n "{slot_a}" true 2>/dev/null; then\n'
                f'  echo "node:UNLOCKED" >> "{log_path}"\n'
                f'  exit 97\n'
                f'fi\n'
                f'echo "node:LOCKED:serial=${{ANDROID_SERIAL:-}}" >> "{log_path}"\n'
            )
            repo, tools_dir, _, _, env = self._setup_workspace(tmp, node_body=node_body)
            _write_private(slot_a, "")
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            # With lock file present and safe adb env, ANDROID_SERIAL alone acquires the slot lock.
            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True,
            )
            calls = self._read_calls(log_path)
            self.assertEqual(proc.returncode, 0, f"stderr={proc.stderr}\ncalls={calls}")
            self.assertIn("node:LOCKED:serial=emulator-5584", calls)

            # Unsafe adb settings in slot mode must be refused.
            for bad_env in (
                {"ANDROID_ADB_SERVER_PORT": ""},
                {"ANDROID_ADB_SERVER_PORT": "5037"},
                {"ANDROID_ADB_SERVER_PORT": "5071"},
                {"ADB_USB": "1"},
                {"ADB_USB": ""},
            ):
                e = env.copy()
                for k, v in bad_env.items():
                    if v == "":
                        e.pop(k, None)
                    else:
                        e[k] = v
                p = subprocess.run(
                    ["bash", os.path.join(tools_dir, "device.sh"),
                     "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                    cwd=repo, env=e, capture_output=True, text=True,
                )
                self.assertEqual(p.returncode, 2, f"expected refusal for {bad_env}; stderr={p.stderr}")

    def test_timeout_cap_prints_shard_hint(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo, tools_dir, _, _, env = self._setup_workspace(tmp)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            env["DEVPARITY_TIMEOUT_BASE"] = "10"
            env["DEVPARITY_TIMEOUT_PER_CASE"] = "10"
            env["DEVPARITY_TIMEOUT_MAX"] = "25"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "*"],
                cwd=repo, env=env, capture_output=True, text=True,
            )
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertIn("--shard", proc.stderr)

    def test_unattached_slot_shows_down_in_status_and_is_skipped_by_device_sh(self):
        with tempfile.TemporaryDirectory() as tmp:
            log_path = os.path.join(tmp, "calls.log")
            # Only emulator-5586 is attached; emulator-5584 is DOWN!
            adb_body = (
                f'#!/usr/bin/env bash\n'
                f'echo "adb:$*" >> "{log_path}"\n'
                f'case "$*" in\n'
                f'  "devices"*) printf "List of devices attached\\nemulator-5586\\tdevice\\n" ;;\n'
                f'  *"get-state"*) echo device ;;\n'
                f'  *"getprop ro.product.cpu.abi"*) echo x86_64 ;;\n'
                f'  *"getprop sys.boot_completed"*) echo 1 ;;\n'
                f'esac\n'
            )
            repo, tools_dir, _, _, env = self._setup_workspace(tmp, adb_body=adb_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            st = subprocess.run(
                ["bash", os.path.join(tools_dir, "device-status.sh")],
                cwd=repo, env=env, capture_output=True, text=True,
            )
            self.assertEqual(st.returncode, 0, st.stderr)
            self.assertRegex(st.stdout, r"emulator-5584\s+DOWN")
            self.assertRegex(st.stdout, r"emulator-5586\s+FREE")

            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True,
            )
            calls = self._read_calls(log_path)
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertTrue(any("node:serial=emulator-5586:" in c for c in calls), calls)
            self.assertFalse(any("node:serial=emulator-5584:" in c for c in calls), calls)

    def test_empty_legacy_lock_env_disables_legacy_check_in_status(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            env["DEVPARITY_LEGACY_LOCK"] = ""
            default_legacy = os.path.join(lock_dir, "gw-devparity.lock")
            fd = os.open(default_legacy, os.O_RDWR | os.O_CREAT, 0o600)
            try:
                fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                st = subprocess.run(
                    ["bash", os.path.join(tools_dir, "device-status.sh")],
                    cwd=repo, env=env, capture_output=True, text=True,
                )
            finally:
                fcntl.flock(fd, fcntl.LOCK_UN)
                os.close(fd)
            self.assertEqual(st.returncode, 0, st.stderr)
            self.assertRegex(st.stdout, r"emulator-5584\s+FREE")

    def test_slot_mode_isolates_default_out_dir_per_slot_and_expands_cases_file_globs(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo, tools_dir, _, log_path, env = self._setup_workspace(
                tmp, corpus_cases=["tile-light", "clock-weather-card", "clock-weather-card-strip", "clock-weather-card-de"]
            )
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")
            cases_file = os.path.join(tmp, "cases.txt")
            _write_private(cases_file, "clock-weather-card*\n")

            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases-file", cases_file, "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True,
            )
            calls = self._read_calls(log_path)
            self.assertEqual(proc.returncode, 0, proc.stderr)
            # 3 clock-weather-card* matches + 1 tile-light = 4 cases total!
            self.assertIn("for 4 case(s)", proc.stdout)
            # Default --out in slot mode is scoped per slot to prevent concurrent runs overwriting manifests.
            node_call = next(c for c in calls if c.startswith("node:"))
            self.assertIn("vitro-parity-device-5584", node_call)

    def test_kill_group_kills_descendant_even_when_leader_exits_on_sigterm(self):
        with tempfile.TemporaryDirectory() as tmp:
            child_pid_file = os.path.join(tmp, "grandchild.pid")
            # Fake node spawns a descendant that ignores SIGTERM, while leader exits immediately on SIGTERM.
            node_body = (
                f'#!/usr/bin/env bash\n'
                f'(trap "" TERM; echo $BASHPID > "{child_pid_file}"; sleep 30) &\n'
                f'trap "exit 0" TERM\n'
                f'echo "started"\n'
                f'while true; do sleep 0.2; done\n'
            )
            repo, tools_dir, _, _, env = self._setup_workspace(tmp, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            env["DEVPARITY_IDLE_TIMEOUT"] = "1"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True, timeout=15,
            )
            self.assertNotEqual(proc.returncode, 0)
            self.assertTrue(os.path.exists(child_pid_file), "grandchild never started")
            with open(child_pid_file, encoding="utf-8") as f:
                gpid = int(f.read().strip())
            try:
                with self.assertRaises(ProcessLookupError, msg="grandchild ignoring SIGTERM must be SIGKILLed"):
                    os.kill(gpid, 0)
            finally:
                try:
                    os.kill(gpid, signal.SIGKILL)
                except ProcessLookupError:
                    pass

    def test_closed_stdout_pipe_does_not_abort_watchdog_cleanup(self):
        with tempfile.TemporaryDirectory() as tmp:
            node_body = '#!/usr/bin/env bash\nfor i in 1 2 3 4 5; do echo "line $i"; sleep 0.1; done\n'
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            proc = subprocess.Popen(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
            )
            # Close stdout reader immediately to trigger EPIPE in the supervisor!
            proc.stdout.close()
            _, err = proc.communicate(timeout=10)
            self.assertEqual(proc.returncode, 0, err.decode("utf-8", errors="replace"))
            self.assertFalse(_is_locked(os.path.join(lock_dir, "gw-devparity-5584.lock")))
            run_log = os.path.join(lock_dir, "gw-devparity-5584.log")
            with open(run_log, encoding="utf-8") as f:
                logged = f.read()
            for i in range(1, 6):
                self.assertIn(f"line {i}", logged)

    def test_slow_stdout_reader_preserves_blocking_mode_and_delivers_all_output(self):
        with tempfile.TemporaryDirectory() as tmp:
            node_body = '#!/usr/bin/env python3\nfor i in range(20000):\n    print(f"DRAW_LINE_{i}")\n'
            gradlew_body = '#!/usr/bin/env python3\nfor i in range(2000):\n    print(f"GRADLE_LINE_{i}")\n'
            repo, tools_dir, _, _, env = self._setup_workspace(tmp, node_body=node_body, gradlew_body=gradlew_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            r_fd, w_fd = os.pipe()
            try:
                self.assertTrue(os.get_blocking(w_fd))
                proc = subprocess.Popen(
                    ["bash", os.path.join(tools_dir, "device.sh"),
                     "--apk", prebuilt_apk, "--cases", "tile-light"],
                    cwd=repo, env=env, stdout=w_fd, stderr=subprocess.PIPE, text=True,
                )
                # Pause reading for 2 s to fill the kernel pipe buffer while device.sh runs.
                time.sleep(2.0)
                os.close(w_fd)
                w_fd = None
                chunks = []
                with os.fdopen(r_fd, "rb") as rf:
                    r_fd = None
                    while True:
                        b = rf.read(65536)
                        if not b:
                            break
                        chunks.append(b)
                _, err = proc.communicate(timeout=15)
                out = b"".join(chunks).decode("utf-8", errors="replace")
            finally:
                if w_fd is not None:
                    os.close(w_fd)
                if r_fd is not None:
                    os.close(r_fd)

            self.assertEqual(proc.returncode, 0, err)
            self.assertNotIn("Resource temporarily unavailable", err)
            draw_lines = [l for l in out.splitlines() if l.startswith("DRAW_LINE_")]
            gradle_lines = [l for l in out.splitlines() if l.startswith("GRADLE_LINE_")]
            self.assertEqual(len(draw_lines), 20000, f"got {len(draw_lines)} draw lines")
            self.assertEqual(len(gradle_lines), 2000, f"got {len(gradle_lines)} gradle lines")

            # Also explicitly verify fd 1's blocking flag on an inherited pipe is still True after exit.
            r2, w2 = os.pipe()
            try:
                proc2 = subprocess.Popen(
                    ["bash", os.path.join(tools_dir, "device.sh"),
                     "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                    cwd=repo, env=env, stdout=w2, stderr=subprocess.PIPE,
                )
                with os.fdopen(r2, "rb") as rf2:
                    r2 = None
                    drained = []
                    def _drain():
                        while True:
                            b = rf2.read(65536)
                            if not b:
                                break
                            drained.append(b)
                    t = threading.Thread(target=_drain, daemon=True)
                    t.start()
                    proc2.wait(timeout=10)
                    self.assertTrue(os.get_blocking(w2), "device.sh must not leave shared stdout pipe non-blocking")
                    os.close(w2)
                    w2 = None
                    t.join(timeout=5)
                proc2.stderr.close()
            finally:
                if w2 is not None:
                    os.close(w2)
                if r2 is not None:
                    os.close(r2)

    def test_abi_mismatch_skips_bad_abi_slot_and_exits_when_all_slots_mismatch(self):
        with tempfile.TemporaryDirectory() as tmp:
            log_path = os.path.join(tmp, "calls.log")
            # Slot 5584 reports arm64-v8a while Phase 1 builds x86_64 (via VITRO_DEVICE_ABI); slot 5586 reports x86_64.
            adb_body = (
                f'#!/usr/bin/env bash\n'
                f'echo "adb:$*" >> "{log_path}"\n'
                f'case "$*" in\n'
                f'  "devices"*) printf "List of devices attached\\nemulator-5584\\tdevice\\nemulator-5586\\tdevice\\n" ;;\n'
                f'  *"get-state"*) echo device ;;\n'
                f'  *"getprop sys.boot_completed"*) echo 1 ;;\n'
                f'  "-s emulator-5584 shell getprop ro.product.cpu.abi") echo arm64-v8a ;;\n'
                f'  "-s emulator-5586 shell getprop ro.product.cpu.abi") echo x86_64 ;;\n'
                f'esac\n'
            )
            repo, tools_dir, _, _, env = self._setup_workspace(tmp, adb_body=adb_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            env["VITRO_DEVICE_ABI"] = "x86_64"

            p1 = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"), "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True, timeout=10,
            )
            calls = self._read_calls(log_path)
            self.assertEqual(p1.returncode, 0, p1.stderr)
            self.assertTrue(any("node:serial=emulator-5586:" in c for c in calls), calls)
            self.assertFalse(any("node:serial=emulator-5584:" in c for c in calls), calls)

            # Now BOTH slots mismatch the built ABI (riscv64): must exit 2 immediately rather than looping forever!
            env2 = env.copy()
            env2["VITRO_DEVICE_ABI"] = "riscv64"
            p2 = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"), "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env2, capture_output=True, text=True, timeout=10,
            )
            self.assertEqual(p2.returncode, 2, p2.stderr)
            self.assertIn("ABI", p2.stderr)

    def test_health_check_waits_for_rebooting_emulator_before_marking_bad(self):
        with tempfile.TemporaryDirectory() as tmp:
            count_file = os.path.join(tmp, "hc.count")
            node_body = '#!/usr/bin/env bash\nexit 1\n'
            # First two post-draw boot_completed checks fail (simulating mid-reboot), 3rd returns 1!
            adb_body = (
                f'#!/usr/bin/env bash\n'
                f'case "$*" in\n'
                f'  "devices"*) printf "List of devices attached\\nemulator-5584\\tdevice\\n" ;;\n'
                f'  *"get-state"*) echo device ;;\n'
                f'  *"wait-for-device"*) exit 0 ;;\n'
                f'  *"getprop sys.boot_completed"*)\n'
                f'    n=$(cat "{count_file}" 2>/dev/null || echo 0)\n'
                f'    n=$((n + 1))\n'
                f'    echo "$n" > "{count_file}"\n'
                f'    # Call 1 is pre-draw acquisition; calls 2-3 fail mid-reboot; call 4 recovers.\n'
                f'    if [ "$n" -eq 1 ] || [ "$n" -ge 4 ]; then echo 1; else echo 0; fi ;;\n'
                f'  *"getprop ro.product.cpu.abi"*) echo x86_64 ;;\n'
                f'esac\n'
            )
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, adb_body=adb_body, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584"
            env["DEVPARITY_HEALTH_WAIT"] = "3"
            env["DEVPARITY_HEALTH_POLL"] = "0.1"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True, timeout=10,
            )
            self.assertEqual(proc.returncode, 1)
            self.assertFalse(
                os.path.exists(os.path.join(lock_dir, "gw-devparity-5584.bad")),
                f"rebooting emulator that recovers within DEVPARITY_HEALTH_WAIT must not be marked bad; stderr={proc.stderr}",
            )

    def test_post_flock_get_state_and_boot_check_skips_unbooted_slot(self):
        with tempfile.TemporaryDirectory() as tmp:
            log_path = os.path.join(tmp, "calls.log")
            # adb devices lists both, but 5584 fails get-state/boot_completed while 5586 is booted.
            adb_body = (
                f'#!/usr/bin/env bash\n'
                f'echo "adb:$*" >> "{log_path}"\n'
                f'case "$*" in\n'
                f'  "devices"*) printf "List of devices attached\\nemulator-5584\\tdevice\\nemulator-5586\\tdevice\\n" ;;\n'
                f'  "-s emulator-5584 get-state") echo offline ;;\n'
                f'  "-s emulator-5586 get-state") echo device ;;\n'
                f'  "-s emulator-5584 shell getprop sys.boot_completed") echo 0 ;;\n'
                f'  "-s emulator-5586 shell getprop sys.boot_completed") echo 1 ;;\n'
                f'  *"getprop ro.product.cpu.abi"*) echo x86_64 ;;\n'
                f'esac\n'
            )
            repo, tools_dir, _, _, env = self._setup_workspace(tmp, adb_body=adb_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True, timeout=10,
            )
            calls = self._read_calls(log_path)
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertTrue(any("node:serial=emulator-5586:" in c for c in calls), calls)
            self.assertFalse(any("node:serial=emulator-5584:" in c for c in calls), calls)

    def test_nonzero_draw_rc_runs_health_check_and_marks_dead_slot_bad(self):
        with tempfile.TemporaryDirectory() as tmp:
            log_path = os.path.join(tmp, "calls.log")
            died_flag = os.path.join(tmp, "emu.died")
            # Fake node fails immediately (exit 1, no timeout) simulating emulator disappearing mid-draw.
            node_body = f'#!/usr/bin/env bash\ntouch "{died_flag}"\necho "device not found" >&2\nexit 1\n'
            adb_body = (
                f'#!/usr/bin/env bash\n'
                f'echo "adb:$*" >> "{log_path}"\n'
                f'case "$*" in\n'
                f'  "devices"*) printf "List of devices attached\\nemulator-5584\\tdevice\\nemulator-5586\\tdevice\\n" ;;\n'
                f'  *"get-state"*) [ -f "{died_flag}" ] && exit 1 || echo device ;;\n'
                f'  *"getprop sys.boot_completed"*) [ -f "{died_flag}" ] && exit 1 || echo 1 ;;\n'
                f'  *"getprop ro.product.cpu.abi"*) echo x86_64 ;;\n'
                f'esac\n'
            )
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, adb_body=adb_body, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True, timeout=10,
            )
            self.assertNotEqual(proc.returncode, 0)
            bad_file = os.path.join(lock_dir, "gw-devparity-5584.bad")
            self.assertTrue(os.path.exists(bad_file), f"dead emulator on non-zero draw_rc must be marked bad; stderr={proc.stderr}")

            # When emulator IS healthy on a non-zero draw_rc, slot must NOT be marked bad.
            os.remove(bad_file)
            os.remove(died_flag)
            node_body_healthy = '#!/usr/bin/env bash\nexit 2\n'
            _write_exec(os.path.join(tmp, "bin", "node"), node_body_healthy)
            proc2 = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True, timeout=10,
            )
            self.assertEqual(proc2.returncode, 2)
            self.assertFalse(os.path.exists(bad_file), "healthy emulator must not be marked bad on non-zero draw_rc")

    def test_adb_server_socket_bypass_is_refused_unless_matching_port(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo, tools_dir, _, _, env = self._setup_workspace(tmp)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            for bad_sock in ("tcp:127.0.0.1:5037", "tcp:localhost:5071", "tcp:5099"):
                e = env.copy()
                e["ADB_SERVER_SOCKET"] = bad_sock
                p = subprocess.run(
                    ["bash", os.path.join(tools_dir, "device.sh"),
                     "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                    cwd=repo, env=e, capture_output=True, text=True,
                )
                self.assertEqual(p.returncode, 2, f"expected refusal for ADB_SERVER_SOCKET={bad_sock}")

            e_ok = env.copy()
            e_ok["ADB_SERVER_SOCKET"] = "tcp:127.0.0.1:5081"
            p_ok = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=e_ok, capture_output=True, text=True,
            )
            self.assertEqual(p_ok.returncode, 0, p_ok.stderr)

    def test_shard_scales_timeout_and_prints_more_shards_hint_when_capped(self):
        with tempfile.TemporaryDirectory() as tmp:
            cases = [f"c{i}" for i in range(12)]
            repo, tools_dir, _, _, env = self._setup_workspace(tmp, corpus_cases=cases)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            env["DEVPARITY_TIMEOUT_BASE"] = "10"
            env["DEVPARITY_TIMEOUT_PER_CASE"] = "10"
            env["DEVPARITY_TIMEOUT_MAX"] = "50"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            # 12 cases / 4 shards = 3 cases -> timeout = 10 + 30 = 40s (under 50s cap, no cap warning).
            p1 = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "*", "--shard", "0/4"],
                cwd=repo, env=env, capture_output=True, text=True,
            )
            self.assertEqual(p1.returncode, 0, p1.stderr)
            self.assertIn("timeout 40s", p1.stdout)
            self.assertNotIn("warning:", p1.stderr)

            # 12 cases / 2 shards = 6 cases -> raw 70s > 50s cap -> warns to use more shards!
            p2 = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "*", "--shard", "0/2"],
                cwd=repo, env=env, capture_output=True, text=True,
            )
            self.assertEqual(p2.returncode, 0, p2.stderr)
            self.assertIn("more shards", p2.stderr.lower())

    def _plan_node(self, screens, sleep_s):
        # device.mjs's first line names the screens this shard plans (#2945), then the draw takes [sleep_s].
        return (f'#!/usr/bin/env bash\n'
                f'echo "device parity: 1620x8100 CSS px at 1.5, 1 cases (0 not run on the device), {screens} screens, shard 0/1: {screens} screens, 1 cases"\n'
                f'sleep {sleep_s}\n'
                f'echo "device parity: fake draw done"\n')

    def test_the_draw_budget_grows_with_the_screens_the_plan_names(self):
        # One case drawn as 5 screens (a More Info case's dialog and viewports): the case formula's 2 s would cut it off
        # mid-draw; the plan's 5 screens give it 1 + 5 = 6 s (#2945).
        with tempfile.TemporaryDirectory() as tmp:
            repo, tools_dir, _, _, env = self._setup_workspace(tmp, node_body=self._plan_node(5, 3))
            env["DEVPARITY_TIMEOUT_BASE"] = "1"
            env["DEVPARITY_TIMEOUT_PER_CASE"] = "1"
            env["DEVPARITY_TIMEOUT_PER_SCREEN"] = "1"
            env["DEVPARITY_TIMEOUT_MAX"] = "60"
            env["DEVPARITY_IDLE_TIMEOUT"] = "30"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")
            p = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"), "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True, timeout=30,
            )
            self.assertEqual(p.returncode, 0, p.stdout + p.stderr)
            self.assertNotIn("total draw timeout", p.stdout + p.stderr)
            self.assertIn("5 screens planned: draw budget 6s", p.stdout + p.stderr)

    def test_a_plan_over_the_cap_still_stops_at_the_cap_and_says_to_shard(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo, tools_dir, _, _, env = self._setup_workspace(tmp, node_body=self._plan_node(100, 10))
            env["DEVPARITY_TIMEOUT_BASE"] = "1"
            env["DEVPARITY_TIMEOUT_PER_CASE"] = "1"
            env["DEVPARITY_TIMEOUT_PER_SCREEN"] = "1"
            env["DEVPARITY_TIMEOUT_MAX"] = "3"
            env["DEVPARITY_IDLE_TIMEOUT"] = "30"
            env["DEVPARITY_HEALTH_TIMEOUT"] = "2"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")
            p = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"), "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True, timeout=30,
            )
            out = p.stdout + p.stderr
            self.assertNotEqual(p.returncode, 0, out)
            self.assertIn("total draw timeout (3s exceeded)", out)
            self.assertIn("100 screens planned need 101s, over the 3s cap: split the run with --shard", out)

    def test_sigkill_supervisor_directly_kills_node_via_pdeathsig(self):
        with tempfile.TemporaryDirectory() as tmp:
            pid_file = os.path.join(tmp, "node.pid")
            ppid_file = os.path.join(tmp, "sup.pid")
            node_body = f'#!/usr/bin/env bash\necho $$ > "{pid_file}"\necho $PPID > "{ppid_file}"\nsleep 30\n'
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            proc = subprocess.Popen(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
                start_new_session=True,
            )
            node_pid = None
            try:
                deadline = time.monotonic() + 10
                while not (os.path.exists(ppid_file) and os.path.getsize(ppid_file) > 0) and time.monotonic() < deadline:
                    time.sleep(0.05)
                with open(pid_file, encoding="utf-8") as f:
                    node_pid = int(f.read().strip())
                with open(ppid_file, encoding="utf-8") as f:
                    sup_pid = int(f.read().strip())
                # Kill ONLY the Python supervisor with SIGKILL: node must die immediately via PR_SET_PDEATHSIG(SIGKILL)!
                os.kill(sup_pid, signal.SIGKILL)
                proc.wait(timeout=5)
                deadline = time.monotonic() + 3
                while time.monotonic() < deadline:
                    try:
                        os.kill(node_pid, 0)
                    except ProcessLookupError:
                        break
                    time.sleep(0.05)
                with self.assertRaises(ProcessLookupError, msg="node must die immediately via PR_SET_PDEATHSIG(SIGKILL)"):
                    os.kill(node_pid, 0)
                self.assertFalse(_is_locked(os.path.join(lock_dir, "gw-devparity-5584.lock")))
            finally:
                if node_pid is not None:
                    try:
                        os.killpg(node_pid, signal.SIGKILL)
                    except ProcessLookupError:
                        pass
                try:
                    os.killpg(proc.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
                proc.stdout.close()
                proc.stderr.close()

    def test_device_status_prints_slots_bad_markers_and_waiters(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            slot_a_lock = os.path.join(lock_dir, "gw-devparity-5584.lock")
            run_log = os.path.join(tmp, "run.log")
            _write_private(run_log, "some progress\n")
            now = int(time.time())
            _write_private(
                os.path.join(lock_dir, "gw-devparity-5584.meta"),
                f"pid={os.getpid()}\nserial=emulator-5584\nbranch=feat/bar-card\ncases=bar-card*\ncase_count=3\nstarted_at={now - 42}\nlog_file={run_log}\n",
            )
            _write_private(
                os.path.join(lock_dir, "gw-devparity-5586.bad"),
                "marked_at=2026-12-08T07:00:00Z\nserial=emulator-5586\nreason=health check failed after idle timeout\n",
            )
            _write_private(
                os.path.join(lock_dir, f"gw-devparity-wait.{os.getpid()}.meta"),
                f"pid={os.getpid()}\nbranch=feat/waiting-lane\ncase_count=7\nstarted_at={now - 15}\n",
            )

            fd = os.open(slot_a_lock, os.O_RDWR | os.O_CREAT, 0o600)
            try:
                fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                proc = subprocess.run(
                    ["bash", os.path.join(tools_dir, "device-status.sh")],
                    cwd=repo, env=env, capture_output=True, text=True,
                )
            finally:
                fcntl.flock(fd, fcntl.LOCK_UN)
                os.close(fd)

            self.assertEqual(proc.returncode, 0, proc.stderr)
            out = proc.stdout
            self.assertIn("emulator-5584", out)
            self.assertIn("BUSY", out)
            self.assertIn(str(os.getpid()), out)
            self.assertIn("feat/bar-card", out)
            self.assertIn("cases=3", out)
            self.assertIn("last_output=", out)
            self.assertIn("emulator-5586", out)
            self.assertIn("BAD", out)
            self.assertIn("health check failed after idle timeout", out)
            self.assertIn("feat/waiting-lane", out)

    def test_device_status_warns_on_long_heavy_lock_and_lists_orphan_fakeha(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp)
            heavy_lock = os.path.join(lock_dir, "gw-heavy.lock")
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            env["GRADLE_LOCK"] = heavy_lock
            env["DEVPARITY_HEAVY_WARN_SEC"] = "2700"
            env["DEVPARITY_ORPHAN_WARN_SEC"] = "3600"

            # Inject fake lslocks and ps in bin_dir so the test is 100% deterministic without real 60m processes.
            bin_dir = os.path.join(tmp, "bin")
            _write_exec(
                os.path.join(bin_dir, "lslocks"),
                f'#!/usr/bin/env bash\n'
                f'echo "424242 WRITE {heavy_lock}"\n'
                f'echo "424243 WRITE* {heavy_lock}"\n',
            )
            _write_exec(
                os.path.join(bin_dir, "ps"),
                '#!/usr/bin/env bash\n'
                'if [[ "$*" == *"-p 424242"* ]]; then\n'
                '  echo "424242 3100 bash /tmp/lane-spin.sh"\n'
                'else\n'
                '  echo "424242 100 3100 bash /tmp/lane-spin.sh"\n'
                '  echo "515151 1 4200 python3 tools/perf/fakeha.py --port 8123"\n'
                '  echo "525252 1 120 python3 tools/perf/fakeha.py --port 8124"\n'
                '  echo "535353 999 4200 python3 tools/perf/fakeha.py --port 8125"\n'
                'fi\n',
            )

            fd = os.open(heavy_lock, os.O_RDWR | os.O_CREAT, 0o600)
            try:
                fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                proc = subprocess.run(
                    ["bash", os.path.join(tools_dir, "device-status.sh")],
                    cwd=repo, env=env, capture_output=True, text=True,
                )
            finally:
                fcntl.flock(fd, fcntl.LOCK_UN)
                os.close(fd)

            self.assertEqual(proc.returncode, 0, proc.stderr)
            out = proc.stdout
            self.assertIn("WARNING", out)
            self.assertIn("424242", out)
            self.assertIn("Waiting on", out)
            self.assertIn("424243", out)
            self.assertIn("bash /tmp/lane-spin.sh", out)
            # Only PID 515151 has PPID=1 AND age > 3600s!
            self.assertIn("515151", out)
            self.assertIn("tools/perf/fakeha.py --port 8123", out)
            self.assertNotIn("525252", out)
            self.assertNotIn("535353", out)

    def _prefill_pipe(self):
        r_fd, w_fd = os.pipe()
        os.set_blocking(w_fd, False)
        try:
            while True:
                os.write(w_fd, b"X" * 4096)
        except BlockingIOError:
            pass
        os.set_blocking(w_fd, True)
        return r_fd, w_fd

    def _drain_fd(self, r_fd):
        chunks = []
        with os.fdopen(r_fd, "rb") as rf:
            while True:
                b = rf.read(65536)
                if not b:
                    break
                chunks.append(b)
        return b"".join(chunks)

    def _run_with_stdout_pipe(
        self, repo, tools_dir, prebuilt_apk, env, *, nonblocking=False, wait_for_log=None, drain=True, timeout=15
    ):
        r_fd, w_fd = os.pipe()
        proc = None
        try:
            if nonblocking:
                os.set_blocking(w_fd, False)
            proc = subprocess.Popen(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, stdout=w_fd, stderr=subprocess.PIPE,
            )
            os.close(w_fd)
            w_fd = None
            if wait_for_log is not None:
                log_file, min_bytes = wait_for_log
                deadline = time.monotonic() + 10.0
                ready = False
                while time.monotonic() < deadline:
                    if os.path.exists(log_file) and os.path.getsize(log_file) >= min_bytes:
                        ready = True
                        break
                    if proc.poll() is not None:
                        ready = os.path.exists(log_file) and os.path.getsize(log_file) >= min_bytes
                        break
                    time.sleep(0.02)
                if not ready:
                    size = os.path.getsize(log_file) if os.path.exists(log_file) else -1
                    if size < min_bytes:
                        self.fail(
                            f"timed out waiting for {log_file} to reach {min_bytes} bytes "
                            f"(size={size}, rc={proc.poll()})"
                        )
            if drain:
                out_bytes = self._drain_fd(r_fd)
                r_fd = None
                _, err_bytes = proc.communicate(timeout=timeout)
            else:
                out_bytes = b""
                _, err_bytes = proc.communicate(timeout=timeout)
            return proc.returncode, out_bytes.decode("utf-8", errors="replace"), err_bytes.decode("utf-8", errors="replace")
        finally:
            if proc is not None and proc.poll() is None:
                proc.kill()
                proc.wait(timeout=5)
            if w_fd is not None:
                os.close(w_fd)
            if r_fd is not None:
                os.close(r_fd)

    def test_failure_path_releases_slot_and_legacy_locks_before_printing_stderr(self):
        # #1672 items 1 & 4: if the caller's stderr pipe is full and unread when a draw fails, device.sh must write
        # .bad and release fds 8 and 9 BEFORE blocking on stderr writes.
        with tempfile.TemporaryDirectory() as tmp:
            died_flag = os.path.join(tmp, "emu.died")
            node_body = f'#!/usr/bin/env bash\ntouch "{died_flag}"\nexit 1\n'
            adb_body = (
                f'#!/usr/bin/env bash\n'
                f'case "$*" in\n'
                f'  "devices"*) printf "List of devices attached\\nemulator-5584\\tdevice\\n" ;;\n'
                f'  *"get-state"*) [ -f "{died_flag}" ] && exit 1 || echo device ;;\n'
                f'  *"getprop sys.boot_completed"*) [ -f "{died_flag}" ] && exit 1 || echo 1 ;;\n'
                f'  *"getprop ro.product.cpu.abi"*) echo x86_64 ;;\n'
                f'esac\n'
            )
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, adb_body=adb_body, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584"
            env["DEVPARITY_HEALTH_WAIT"] = "0"
            legacy_lock = os.path.join(lock_dir, "gw-devparity.lock")
            _write_private(legacy_lock, "")
            env["DEVPARITY_LEGACY_LOCK"] = legacy_lock
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            slot_lock = os.path.join(lock_dir, "gw-devparity-5584.lock")
            bad_file = os.path.join(lock_dir, "gw-devparity-5584.bad")
            err_r, err_w = self._prefill_pipe()
            proc = None
            try:
                proc = subprocess.Popen(
                    ["bash", os.path.join(tools_dir, "device.sh"),
                     "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                    cwd=repo, env=env, stdout=subprocess.DEVNULL, stderr=err_w,
                )
                os.close(err_w)
                err_w = None

                # Wait for .bad to be written AND both lock fds (8 and 9) to be released while stderr stays unread!
                deadline = time.monotonic() + 5.0
                while time.monotonic() < deadline:
                    if os.path.exists(bad_file) and not _is_locked(slot_lock) and not _is_locked(legacy_lock):
                        break
                    time.sleep(0.05)

                self.assertTrue(os.path.exists(bad_file), "expected .bad marker to be written")
                self.assertFalse(_is_locked(slot_lock), "slot lock (fd 8) remained held while blocked on unread stderr")
                self.assertFalse(_is_locked(legacy_lock), "legacy lock (fd 9) remained held while blocked on unread stderr")

                err_bytes = self._drain_fd(err_r)
                err_r = None
                proc.wait(timeout=5)
                err_text = err_bytes.decode("utf-8", errors="replace").lstrip("X")
                self.assertNotEqual(proc.returncode, 0)
                self.assertIn("marked slot emulator-5584 bad", err_text)
                self.assertIn("reboot", err_text.lower())
            finally:
                if proc is not None and proc.poll() is None:
                    proc.kill()
                    proc.wait(timeout=5)
                if err_w is not None:
                    os.close(err_w)
                if err_r is not None:
                    os.close(err_r)

    def test_nonblocking_stdout_eagain_retries_and_delivers_all_output(self):
        # #1672 item 2 / #1700 item 5: if fd 1 is already non-blocking and fills up (EAGAIN / BlockingIOError), the
        # writer thread must wait via select and retry instead of treating EAGAIN as a broken pipe. Wait on run_log
        # size (past kernel pipe capacity) before draining instead of a fixed sleep.
        with tempfile.TemporaryDirectory() as tmp:
            node_body = '#!/usr/bin/env python3\nfor i in range(6000):\n    print(f"NB_LINE_{i:05d}_" + "x" * 40)\n'
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            run_log = os.path.join(lock_dir, "gw-devparity-5584.log")
            rc, out, err = self._run_with_stdout_pipe(
                repo, tools_dir, prebuilt_apk, env, nonblocking=True, wait_for_log=(run_log, 150_000),
            )
            self.assertEqual(rc, 0, err)
            lines = [l for l in out.splitlines() if l.startswith("NB_LINE_")]
            self.assertEqual(len(lines), 6000, f"expected all 6000 lines across EAGAIN, got {len(lines)}")

    def test_writer_join_timeout_reports_undelivered_counts_and_run_log(self):
        # #1672 item 3: when the stdout reader stays stalled past writer_thread.join(), queued/dropped byte counts and
        # the run-log path must be reported rather than discarded silently.
        with tempfile.TemporaryDirectory() as tmp:
            node_body = '#!/usr/bin/env python3\nimport sys\nsys.stdout.buffer.write((b"Q" * 63 + b"\\n") * 4096)\nsys.stdout.buffer.flush()\n'
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584"
            env["DEVPARITY_STDOUT_QUEUE_BYTES"] = str(64 * 1024)
            env["DEVPARITY_WRITER_JOIN_TIMEOUT"] = "0.4"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            rc, _, err_text = self._run_with_stdout_pipe(repo, tools_dir, prebuilt_apk, env, drain=False, timeout=10)
            run_log = os.path.join(lock_dir, "gw-devparity-5584.log")
            self.assertEqual(rc, 0, err_text)
            self.assertRegex(err_text, r"stdout writer timed out; [1-9]\d* queued and [1-9]\d* dropped bytes undelivered;")
            self.assertIn(run_log, err_text)
            self.assertFalse(_is_locked(os.path.join(lock_dir, "gw-devparity-5584.lock")))

    def test_writer_join_timeout_preserves_dropped_count_of_undelivered_marker(self):
        # #1699 Codacy (PRRT_kwDOVnyXTs7BYArt) / #1700 item 8: when dropped bytes are converted into a drop marker that
        # stays queued until writer_thread.join() times out, the dropped count must still be reported accurately.
        # Synchronize each write against run_log size so each chunk is read separately even on a loaded runner.
        with tempfile.TemporaryDirectory() as tmp:
            run_log = os.path.join(tmp, "locks", "gw-devparity-5584.log")
            node_body = (
                '#!/usr/bin/env python3\n'
                'import os, sys, time\n'
                f'log = {run_log!r}\n'
                'def wait_log(n):\n'
                '    d = time.monotonic() + 5.0\n'
                '    while time.monotonic() < d:\n'
                '        if os.path.exists(log) and os.path.getsize(log) >= n:\n'
                '            return\n'
                '        time.sleep(0.01)\n'
                '    sz = os.path.getsize(log) if os.path.exists(log) else -1\n'
                '    if sz >= n:\n'
                '        return\n'
                '    sys.stderr.write(f"wait_log({n}) timed out (size={sz})\\n")\n'
                '    sys.exit(2)\n'
                'w = sys.stdout.buffer\n'
                # Fill kernel pipe buffer (already holds ~80B slot banner) with 64 KiB so writer blocks mid-chunk 1
                # while stdout_queue stays empty (stdout_queued_bytes == 0).
                'w.write(b"A" * 65536)\n'
                'w.flush()\n'
                'wait_log(65536)\n'
                'time.sleep(0.15)\n'
                # Queue 40 KiB, then drop 40 KiB (> 64 KiB cap), then send 1 KiB which converts dropped->queued marker!
                'w.write(b"B" * 40960)\n'
                'w.flush()\n'
                'wait_log(65536 + 40960)\n'
                'w.write(b"C" * 40960)\n'
                'w.flush()\n'
                'wait_log(65536 + 81920)\n'
                'w.write(b"D" * 1024)\n'
                'w.flush()\n'
            )
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584"
            env["DEVPARITY_STDOUT_QUEUE_BYTES"] = str(64 * 1024)
            env["DEVPARITY_WRITER_JOIN_TIMEOUT"] = "0.4"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            rc, _, err_text = self._run_with_stdout_pipe(repo, tools_dir, prebuilt_apk, env, drain=False, timeout=10)
            if rc != 0:
                log_tail = ""
                if os.path.exists(run_log):
                    with open(run_log, encoding="utf-8", errors="replace") as f:
                        log_tail = f.read()[-500:]
                self.assertEqual(rc, 0, f"{err_text}\nrun_log tail: {log_tail}")
            self.assertIn("40960 dropped bytes undelivered", err_text)
            self.assertFalse(_is_locked(os.path.join(lock_dir, "gw-devparity-5584.lock")))

    def test_writer_join_timeout_with_both_pipes_full_releases_locks_and_records_durably(self):
        # #1699 Codacy (PRRT_kwDOVnyXTs7BYAr4 & PRRT_kwDOVnyXTs7BYAr6): if BOTH stdout and stderr pipes are full at
        # writer join timeout, slot/legacy locks must still be released immediately without blocking on stderr, AND
        # the truncation warning must be durably recorded in run_log (not silently discarded) and printed once stderr drains.
        with tempfile.TemporaryDirectory() as tmp:
            node_body = '#!/usr/bin/env python3\nimport sys\nsys.stdout.buffer.write((b"Q" * 63 + b"\\n") * 4096)\nsys.stdout.buffer.flush()\n'
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584"
            env["DEVPARITY_STDOUT_QUEUE_BYTES"] = str(64 * 1024)
            env["DEVPARITY_WRITER_JOIN_TIMEOUT"] = "0.4"
            legacy_lock = os.path.join(lock_dir, "gw-devparity.lock")
            _write_private(legacy_lock, "")
            env["DEVPARITY_LEGACY_LOCK"] = legacy_lock
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            slot_lock = os.path.join(lock_dir, "gw-devparity-5584.lock")
            run_log = os.path.join(lock_dir, "gw-devparity-5584.log")
            out_r, out_w = os.pipe()
            err_r, err_w = self._prefill_pipe()
            proc = None
            try:
                proc = subprocess.Popen(
                    ["bash", os.path.join(tools_dir, "device.sh"),
                     "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                    cwd=repo, env=env, stdout=out_w, stderr=err_w,
                )
                os.close(out_w)
                out_w = None
                os.close(err_w)
                err_w = None

                # Neither stdout nor stderr is read; wait for run_log to record the warning and BOTH locks to release!
                deadline = time.monotonic() + 5.0
                logged = ""
                while time.monotonic() < deadline:
                    if os.path.exists(run_log):
                        with open(run_log, encoding="utf-8", errors="replace") as f:
                            logged = f.read()
                    if "stdout writer timed out" in logged and not _is_locked(slot_lock) and not _is_locked(legacy_lock):
                        break
                    time.sleep(0.05)

                self.assertIn("stdout writer timed out", logged, "truncation warning must be durably recorded in run_log")
                self.assertFalse(_is_locked(slot_lock), "slot lock (fd 8) must release while stderr is full")
                self.assertFalse(_is_locked(legacy_lock), "legacy lock (fd 9) must release while stderr is full")

                err_bytes = self._drain_fd(err_r)
                err_r = None
                proc.wait(timeout=5)
                err_text = err_bytes.decode("utf-8", errors="replace").lstrip("X")
                self.assertEqual(proc.returncode, 0, err_text)
                self.assertRegex(err_text, r"stdout writer timed out; [1-9]\d* queued and [1-9]\d* dropped bytes undelivered;")
                self.assertIn(run_log, err_text)
            finally:
                if proc is not None and proc.poll() is None:
                    proc.kill()
                    proc.wait(timeout=5)
                for fd in (out_w, out_r, err_w, err_r):
                    if fd is not None:
                        os.close(fd)

    def test_stdout_queue_floor_below_64kib_does_not_drop_reads(self):
        # #1672 item 4: DEVPARITY_STDOUT_QUEUE_BYTES below 64 KiB must clamp to at least the 64 KiB read chunk size so
        # a normal single read is never dropped when the queue is empty.
        with tempfile.TemporaryDirectory() as tmp:
            node_body = '#!/usr/bin/env python3\nimport sys\nsys.stdout.buffer.write(b"A" * 60000 + b"\\n")\nsys.stdout.buffer.flush()\n'
            repo, tools_dir, _, _, env = self._setup_workspace(tmp, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584"
            env["DEVPARITY_STDOUT_QUEUE_BYTES"] = "1024"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True, timeout=10,
            )
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertIn("A" * 60000, proc.stdout)
            self.assertNotIn("dropped", proc.stdout)

    def test_stdout_overflow_emits_drop_marker_and_preserves_full_run_log(self):
        # #1672 item 4: overflowing the bounded stdout queue emits a drop marker on stdout while preserving every byte
        # in the run log.
        with tempfile.TemporaryDirectory() as tmp:
            node_body = (
                '#!/usr/bin/env python3\n'
                'import sys, time\n'
                'for i in range(6000):\n'
                '    sys.stdout.write(f"OVF_{i:05d}_" + "z" * 52 + "\\n")\n'
                'sys.stdout.flush()\n'
                'time.sleep(0.8)\n'
                'sys.stdout.write("OVF_TAIL_SENTINEL\\n")\n'
                'sys.stdout.flush()\n'
            )
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584"
            env["DEVPARITY_STDOUT_QUEUE_BYTES"] = str(64 * 1024)
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            run_log = os.path.join(lock_dir, "gw-devparity-5584.log")
            rc, out, err = self._run_with_stdout_pipe(
                repo, tools_dir, prebuilt_apk, env, wait_for_log=(run_log, 200_000),
            )
            self.assertEqual(rc, 0, err)
            self.assertRegex(out, r"\[device parity: dropped \d+ bytes from stdout; full output in ")
            self.assertIn(run_log, out)
            self.assertIn("OVF_TAIL_SENTINEL", out)
            with open(run_log, encoding="utf-8") as f:
                logged = f.read()
            self.assertIn("OVF_00000_", logged)
            self.assertIn("OVF_05999_", logged)
            self.assertIn("OVF_TAIL_SENTINEL", logged)

    @unittest.skipUnless(os.path.isdir("/proc/self/fd"), "needs /proc/self/fd (Linux/WSL)")
    def test_health_check_wait_for_device_closes_lock_fds_and_respects_timeout(self):
        # #1672 item 4: wait-for-device inside the health-check poll loop must not inherit lock fds 8/9 and must be
        # bounded by step_t timeout when it hangs.
        with tempfile.TemporaryDirectory() as tmp:
            log_path = os.path.join(tmp, "calls.log")
            died_flag = os.path.join(tmp, "emu.died")
            node_body = f'#!/usr/bin/env bash\ntouch "{died_flag}"\nexit 1\n'
            adb_body = (
                f'#!/usr/bin/env bash\n'
                f'if [ -e /proc/self/fd/8 ] || [ -e /proc/self/fd/9 ]; then\n'
                f'  echo "adb:LEAKED_LOCK_FD:$*" >> "{log_path}"\n'
                f'  exit 99\n'
                f'fi\n'
                f'echo "adb:clean_fds:$*" >> "{log_path}"\n'
                f'case "$*" in\n'
                f'  "devices"*) printf "List of devices attached\\nemulator-5584\\tdevice\\n" ;;\n'
                f'  *"get-state"*) echo device ;;\n'
                f'  *"wait-for-device"*) sleep 30 ;;\n'
                f'  *"getprop sys.boot_completed"*) [ -f "{died_flag}" ] && echo 0 || echo 1 ;;\n'
                f'  *"getprop ro.product.cpu.abi"*) echo x86_64 ;;\n'
                f'esac\n'
            )
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, adb_body=adb_body, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584"
            legacy_lock = os.path.join(lock_dir, "gw-devparity.lock")
            _write_private(legacy_lock, "")
            env["DEVPARITY_LEGACY_LOCK"] = legacy_lock
            env["DEVPARITY_HEALTH_TIMEOUT"] = "1"
            env["DEVPARITY_HEALTH_WAIT"] = "2"
            env["DEVPARITY_HEALTH_POLL"] = "0.1"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            t0 = time.monotonic()
            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True, timeout=12,
            )
            elapsed = time.monotonic() - t0
            calls = self._read_calls(log_path)
            self.assertNotEqual(proc.returncode, 0)
            self.assertLess(elapsed, 8.0, f"hung wait-for-device should time out quickly (took {elapsed:.1f}s)")
            self.assertFalse(any("LEAKED_LOCK_FD" in c for c in calls), calls)
            self.assertTrue(any("adb:clean_fds:" in c and "wait-for-device" in c for c in calls), calls)
            self.assertTrue(os.path.exists(os.path.join(lock_dir, "gw-devparity-5584.bad")))
            self.assertFalse(_is_locked(os.path.join(lock_dir, "gw-devparity-5584.lock")))

    def test_one_slot_busy_and_other_abi_mismatched_waits_for_busy_slot(self):
        # #1672 item 4: when one healthy slot is busy (locked) and the other mismatches built_abi, device.sh must wait
        # for the busy slot to free up instead of exiting 2.
        with tempfile.TemporaryDirectory() as tmp:
            log_path = os.path.join(tmp, "calls.log")
            adb_body = (
                f'#!/usr/bin/env bash\n'
                f'echo "adb:$*" >> "{log_path}"\n'
                f'case "$*" in\n'
                f'  "devices"*) printf "List of devices attached\\nemulator-5584\\tdevice\\nemulator-5586\\tdevice\\n" ;;\n'
                f'  *"get-state"*) echo device ;;\n'
                f'  *"getprop sys.boot_completed"*) echo 1 ;;\n'
                f'  "-s emulator-5584 shell getprop ro.product.cpu.abi") echo x86_64 ;;\n'
                f'  "-s emulator-5586 shell getprop ro.product.cpu.abi") echo arm64-v8a ;;\n'
                f'esac\n'
            )
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, adb_body=adb_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584,emulator-5586"
            env["VITRO_DEVICE_ABI"] = "x86_64"

            slot_a = os.path.join(lock_dir, "gw-devparity-5584.lock")
            fd = os.open(slot_a, os.O_RDWR | os.O_CREAT, 0o600)
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            def _release_later():
                time.sleep(0.5)
                fcntl.flock(fd, fcntl.LOCK_UN)
                os.close(fd)
            t = threading.Thread(target=_release_later, daemon=True)
            t.start()
            try:
                proc = subprocess.run(
                    ["bash", os.path.join(tools_dir, "device.sh"),
                     "--no-compare", "--cases", "tile-light"],
                    cwd=repo, env=env, capture_output=True, text=True, timeout=10,
                )
            finally:
                t.join(timeout=5)
            calls = self._read_calls(log_path)
            self.assertEqual(proc.returncode, 0, f"should wait for busy x86_64 slot instead of exiting 2; stderr={proc.stderr}")
            self.assertTrue(any("node:serial=emulator-5584:" in c for c in calls), calls)
            self.assertFalse(any("node:serial=emulator-5586:" in c for c in calls), calls)

    def test_prefilled_stdout_pipe_does_not_block_acquired_banner_under_slot_lock(self):
        # #1700 item 10: a full unread stdout pipe must never block the "acquired slot" banner while slot/legacy locks
        # (fds 8/9) are held; device.sh must run device.mjs, release the locks, and exit promptly.
        with tempfile.TemporaryDirectory() as tmp:
            node_body = '#!/usr/bin/env bash\necho "draw finished"\n'
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584"
            env["DEVPARITY_WRITER_JOIN_TIMEOUT"] = "0.4"
            legacy_lock = os.path.join(lock_dir, "gw-devparity.lock")
            _write_private(legacy_lock, "")
            env["DEVPARITY_LEGACY_LOCK"] = legacy_lock
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            out_r, out_w = self._prefill_pipe()
            proc = None
            try:
                proc = subprocess.Popen(
                    ["bash", os.path.join(tools_dir, "device.sh"),
                     "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                    cwd=repo, env=env, stdout=out_w, stderr=subprocess.PIPE,
                )
                os.close(out_w)
                out_w = None
                _, err_bytes = proc.communicate(timeout=5)
            finally:
                if proc is not None and proc.poll() is None:
                    proc.kill()
                    proc.wait(timeout=5)
                for fd in (out_w, out_r):
                    if fd is not None:
                        os.close(fd)

            err_text = err_bytes.decode("utf-8", errors="replace")
            self.assertEqual(proc.returncode, 0, err_text)
            self.assertFalse(_is_locked(os.path.join(lock_dir, "gw-devparity-5584.lock")))
            self.assertFalse(_is_locked(legacy_lock))

    def test_note_and_reason_files_use_private_mode_and_unpredictable_dir(self):
        # #1700 item 9: note_file and reason_file must be created with mode 0600 (even under permissive umask 000)
        # inside a private 0700 mktemp dir using O_CREAT|O_EXCL|O_NOFOLLOW, never a predictable path directly in /tmp.
        with tempfile.TemporaryDirectory() as tmp:
            stat_log = os.path.join(tmp, "stat.log")
            real_cat = shutil.which("cat")
            node_body = '#!/usr/bin/env python3\nimport sys\nsys.stdout.buffer.write((b"Q" * 63 + b"\\n") * 4096)\nsys.stdout.buffer.flush()\n'
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584"
            env["DEVPARITY_STDOUT_QUEUE_BYTES"] = str(64 * 1024)
            env["DEVPARITY_WRITER_JOIN_TIMEOUT"] = "0.4"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            bin_dir = os.path.join(tmp, "bin")
            _write_exec(
                os.path.join(bin_dir, "cat"),
                '#!/usr/bin/env python3\n'
                'import os, stat, sys\n'
                'args = sys.argv[1:]\n'
                'if len(args) == 1 and os.path.isfile(args[0]):\n'
                '    p = args[0]\n'
                '    fm = stat.S_IMODE(os.stat(p).st_mode)\n'
                '    dm = stat.S_IMODE(os.stat(os.path.dirname(p) or ".").st_mode)\n'
                f'    with open({stat_log!r}, "a", encoding="utf-8") as f:\n'
                '        f.write(f"{fm:o} {dm:o} {p}\\n")\n'
                f'os.execv({real_cat!r}, [{real_cat!r}, *args])\n',
            )

            old_umask = os.umask(0)
            try:
                rc, _, err_text = self._run_with_stdout_pipe(repo, tools_dir, prebuilt_apk, env, drain=False, timeout=10)
            finally:
                os.umask(old_umask)

            self.assertEqual(rc, 0, err_text)
            with open(stat_log, encoding="utf-8") as f:
                entries = f.read().splitlines()
            self.assertTrue(entries, "expected cat to read stdout_note_file")
            fmode, dmode, fpath = entries[-1].split(" ", 2)
            self.assertEqual(fmode, "600", f"note_file mode should be 600 under umask 000, got {fmode} ({fpath})")
            self.assertEqual(dmode, "700", f"note_file parent dir should be private 700, got {dmode} ({fpath})")
            self.assertNotEqual(os.path.dirname(fpath), lock_dir, f"note_file should live in private mktemp subdir, not directly in {lock_dir}")

            # Also verify timeout_reason_file on an idle timeout under umask 000.
            _write_exec(os.path.join(bin_dir, "node"), "#!/usr/bin/env bash\nsleep 10\n")
            env["DEVPARITY_IDLE_TIMEOUT"] = "1"
            env["DEVPARITY_WATCH_INTERVAL"] = "0.1"
            old_umask = os.umask(0)
            try:
                proc = subprocess.run(
                    ["bash", os.path.join(tools_dir, "device.sh"),
                     "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                    cwd=repo, env=env, capture_output=True, text=True, timeout=10,
                )
            finally:
                os.umask(old_umask)
            self.assertEqual(proc.returncode, 124, proc.stderr)
            with open(stat_log, encoding="utf-8") as f:
                entries = f.read().splitlines()
            self.assertGreaterEqual(len(entries), 2, "expected cat to read timeout_reason_file")
            rmode, rdmode, rpath = entries[-1].split(" ", 2)
            self.assertEqual(rmode, "600", f"reason_file mode should be 600 under umask 000, got {rmode} ({rpath})")
            self.assertEqual(rdmode, "700", f"reason_file parent dir should be private 700, got {rdmode} ({rpath})")
            self.assertNotEqual(os.path.dirname(rpath), lock_dir, f"reason_file should live in private mktemp subdir, not directly in {lock_dir}")

    def test_failing_slot_reboot_hint_does_not_abort_under_set_e_or_drop_fail_notes(self):
        # #1700 item 6: slot_reboot_hint substitution must keep `|| true` so a failure under `set -e` never aborts
        # before releasing locks or drops the earlier fail_notes.
        with tempfile.TemporaryDirectory() as tmp:
            died_flag = os.path.join(tmp, "emu.died")
            real_cat = shutil.which("cat")
            node_body = f'#!/usr/bin/env bash\ntouch "{died_flag}"\nexit 7\n'
            adb_body = (
                f'#!/usr/bin/env bash\n'
                f'case "$*" in\n'
                f'  "devices"*) printf "List of devices attached\\nemulator-5584\\tdevice\\n" ;;\n'
                f'  *"get-state"*) [ -f "{died_flag}" ] && exit 1 || echo device ;;\n'
                f'  *"getprop sys.boot_completed"*) [ -f "{died_flag}" ] && exit 1 || echo 1 ;;\n'
                f'  *"getprop ro.product.cpu.abi"*) echo x86_64 ;;\n'
                f'esac\n'
            )
            repo, tools_dir, lock_dir, _, env = self._setup_workspace(tmp, adb_body=adb_body, node_body=node_body)
            env.pop("ANDROID_SERIAL", None)
            env["DEVPARITY_SLOTS"] = "emulator-5584"
            env["DEVPARITY_HEALTH_WAIT"] = "0"
            prebuilt_apk = os.path.join(tmp, "prebuilt.apk")
            _write_private(prebuilt_apk, "fake\n")

            # Make `cat` with 0 args (used by `slot_reboot_hint`'s heredoc) fail!
            bin_dir = os.path.join(tmp, "bin")
            _write_exec(
                os.path.join(bin_dir, "cat"),
                f'#!/usr/bin/env bash\n'
                f'if [ $# -eq 0 ]; then exit 42; fi\n'
                f'exec "{real_cat}" "$@"\n',
            )

            proc = subprocess.run(
                ["bash", os.path.join(tools_dir, "device.sh"),
                 "--apk", prebuilt_apk, "--no-compare", "--cases", "tile-light"],
                cwd=repo, env=env, capture_output=True, text=True, timeout=10,
            )
            self.assertEqual(proc.returncode, 7, f"expected original draw_rc=7, got {proc.returncode}; stderr={proc.stderr}")
            self.assertIn("marked slot emulator-5584 bad", proc.stderr)
            self.assertFalse(_is_locked(os.path.join(lock_dir, "gw-devparity-5584.lock")))


if __name__ == "__main__":
    unittest.main()

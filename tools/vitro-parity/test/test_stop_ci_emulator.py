"""Only the parity job's own AVD can be stopped. No Android SDK or running emulator needed."""
import asyncio
import os
from pathlib import Path
import sys
import unittest
from tempfile import TemporaryDirectory
from unittest.mock import Mock, call, patch

HERE = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HERE))
import stop_ci_emulator as stop  # noqa: E402


PORT = "5554"
CI = {"GITHUB_ACTIONS": "true", "EMULATOR_PORT": PORT, "ANDROID_SERIAL": f"emulator-{PORT}"}


class WorkflowTest(unittest.IsolatedAsyncioTestCase):
    def test_one_port_for_runner_recovery_and_shutdown(self):
        workflow = (HERE.parents[1] / ".github/workflows/pr.yml").read_text(encoding="utf8")
        job = workflow.split("  vitro-parity:\n", 1)[1].split("      - name: Compare", 1)[0]
        self.assertIn("timeout-minutes: 60", job)
        self.assertIn(f'EMULATOR_PORT: "{PORT}"', job)
        self.assertIn("emulator-port: ${{ env.EMULATOR_PORT }}", job)
        self.assertIn("ANDROID_SERIAL: emulator-${{ env.EMULATOR_PORT }}", job)
        self.assertIn("script: bash tools/vitro-parity/draw-ci.sh", job)

    @unittest.skipUnless(sys.platform == "linux", "the emulator job runs on Linux")
    async def test_recovery_and_cleanup_use_runners_port_and_keep_draw_status(self):
        with TemporaryDirectory() as tmp:
            directory = Path(tmp)
            (directory / "test.avd").mkdir()
            (directory / "test.avd/config.ini").write_text("vm.heapSize=576\n")
            # Fixed stand-ins log the actual arguments. Cleanup deliberately fails.
            node = directory / "node"
            node.write_text('#!/bin/sh\necho "$1 $EMULATOR_CMD"\nprintf "%s\\n" "$@"\nexit "$DRAW_STATUS"\n')
            cleanup = directory / "python3"
            cleanup.write_text('#!/bin/sh\necho "$1 $EMULATOR_PORT $ANDROID_SERIAL"\nexit 1\n')
            for stub in (node, cleanup):
                stub.chmod(0o700)
            for status in (0, 7):
                env = dict(CI, PATH=f"{tmp}:/usr/bin:/bin", ANDROID_AVD_HOME=tmp,
                           ANDROID_HOME=tmp, SHARDS="2", DRAW_STATUS=str(status))
                if status:
                    env["DEVICE_CASES_FILE"] = "selected cases.txt"
                proc = await asyncio.create_subprocess_exec(
                    "bash", "tools/vitro-parity/draw-ci.sh", "0", cwd=HERE.parents[1],
                    env=env, stdout=asyncio.subprocess.PIPE)
                stdout, _ = await asyncio.wait_for(proc.communicate(), timeout=10)
                draw, *args, stop_cmd, warning = stdout.decode().splitlines()
                self.assertEqual(args[args.index("--shard") + 1], "0/2")
                if status:
                    self.assertEqual(args[args.index("--cases-file") + 1], "selected cases.txt")
                else:
                    self.assertNotIn("--cases-file", args)
                self.assertIn("::warning::", warning)
                self.assertIn(f"device.mjs {tmp}/emulator/emulator -port {PORT} -avd test ", draw)
                self.assertEqual(stop_cmd, f"tools/vitro-parity/stop_ci_emulator.py {PORT} emulator-{PORT}")
                self.assertEqual(proc.returncode, status)


class ShutdownTest(unittest.TestCase):
    def test_rejects_invalid_ports_or_foreign_jobs_before_adb_or_signal(self):
        bad = [dict(CI, EMULATOR_PORT=p, ANDROID_SERIAL=f"emulator-{p}")
               for p in ("", "5552", "5553", "5555", "5684", "5554 ", "05554", "５５５４", "5554;false", "9" * 5000)]
        bad.extend([dict(CI, GITHUB_ACTIONS="false"), dict(CI, ANDROID_SERIAL="emulator-5556"), {}])
        for env in bad:
            with (patch.dict(os.environ, env, clear=True),
                  patch.object(asyncio, "create_subprocess_exec") as adb,
                  patch.object(stop, "exited") as exited):
                stop.main()
                stop.shutdown(env.get("EMULATOR_PORT", ""), 7)
                adb.assert_not_called()
                exited.assert_not_called()

    def test_port_must_still_belong_to_job_at_shutdown(self):
        with (patch.dict(os.environ, CI), patch.object(asyncio, "create_subprocess_exec") as adb,
              patch.object(stop, "exited") as exited):
            stop.shutdown("5556", 7)
            adb.assert_not_called()
            exited.assert_not_called()

    def test_matches_exact_avd_and_port_only(self):
        argv = ["qemu-system-x86_64", "-port", PORT, "-avd", "test"]
        self.assertTrue(stop.owned(argv, PORT))
        self.assertFalse(stop.owned(argv, "123"))
        self.assertFalse(stop.owned([*argv[:-1], "test-other"], PORT))
        self.assertFalse(stop.owned(["bash", *argv[1:]], PORT))

    def test_no_signals_or_adb_outside_the_ci_job(self):
        with patch.dict(os.environ, {}, clear=True), patch.object(stop, "shutdown") as shutdown:
            stop.main()
            shutdown.assert_not_called()

    def test_recovery_uses_the_same_port_scoped_stop_as_the_exit_trap(self):
        source = (HERE / "device.mjs").read_text(encoding="utf8")
        recovery = source.split("async function restartEmulator()", 1)[1].split("const child = spawn", 1)[0]
        self.assertNotIn("pkill", recovery)
        self.assertIn("tools/vitro-parity/stop_ci_emulator.py", recovery)

    @unittest.skipUnless(sys.platform == "linux", "the helper scans Linux procfs")
    def test_same_avd_on_another_port_and_foreign_executables_survive(self):
        with TemporaryDirectory() as tmp:
            home = Path(tmp)
            sdk = home / "emulator"
            sdk.mkdir()
            for pid, port, parent in [(1, "5556", sdk), (2, PORT, home), (3, PORT, sdk)]:
                proc = home / "proc" / str(pid)
                proc.mkdir(parents=True)
                exe = parent / "qemu-system-x86_64"
                exe.touch()
                (proc / "exe").symlink_to(exe)
                (proc / "cmdline").write_bytes(f"{exe}\0-avd\0test\0-port\0{port}\0".encode())
            with (patch.dict(os.environ, dict(CI, ANDROID_HOME=tmp)),
                  patch.object(Path, "iterdir", return_value=[home / "proc" / str(i) for i in range(1, 4)]),
                  patch.object(stop.os, "pidfd_open", side_effect=lambda pid: pid + 100, create=True),
                  patch.object(stop.os, "close") as close, patch.object(stop, "shutdown") as shutdown):
                stop.main()
                shutdown.assert_called_once_with(PORT, 103)
                self.assertEqual(close.call_args_list, [call(101), call(102), call(103)])

    def test_adb_unreapable_after_sigkill_still_checks_qemu(self):
        waits = []
        async def deadline(task, timeout):
            waits.append(timeout)
            return await task
        with (patch.dict(os.environ, CI), patch.object(asyncio, "create_subprocess_exec") as adb,
              patch.object(asyncio, "wait_for", deadline), patch.object(stop, "exited", return_value=True) as exited):
            adb.return_value.kill = Mock()
            adb.return_value.wait.side_effect = asyncio.TimeoutError
            stop.shutdown(PORT, 7)
            self.assertEqual(waits, [5, 5])
            adb.return_value.kill.assert_called_once_with()
            exited.assert_called_once_with(7, 20)

    def test_acknowledged_kill_that_never_exits_is_bounded(self):
        self.assert_bounded_shutdown(False)

    def test_adb_timeout_still_reaps_a_stuck_process(self):
        self.assert_bounded_shutdown(True)

    def assert_bounded_shutdown(self, timeout):
        with (
            patch.dict(os.environ, CI),
            patch.object(stop.signal, "SIGKILL", 9, create=True),
            patch.object(asyncio, "create_subprocess_exec") as adb,
            patch.object(stop, "exited", return_value=False) as exited,
            patch.object(stop.signal, "pidfd_send_signal", create=True) as send,
        ):
            adb.return_value.kill = Mock()
            if timeout:
                adb.return_value.wait.side_effect = [asyncio.TimeoutError, 0]
            self.assertEqual(stop.shutdown(PORT, 7), 1)  # Do not relaunch while the old QEMU remains.
            adb.assert_awaited_once_with("adb", "-s", f"emulator-{PORT}", "emu", "kill",
                                         stdin=asyncio.subprocess.DEVNULL, stdout=asyncio.subprocess.DEVNULL,
                                         stderr=asyncio.subprocess.DEVNULL)
            self.assertEqual(adb.return_value.kill.called, timeout)
            self.assertEqual(exited.call_args_list, [call(7, 20), call(7, 5)])
            send.assert_called_once_with(7, 9)

    def test_normal_shutdown_needs_no_signal(self):
        with (patch.dict(os.environ, dict(CI, EMULATOR_PORT="5682", ANDROID_SERIAL="emulator-5682")),
              patch.object(asyncio, "create_subprocess_exec") as adb,
              patch.object(stop, "exited", return_value=True),
              patch.object(stop.signal, "pidfd_send_signal", create=True) as send):
            stop.shutdown("5682", 7)
            self.assertEqual(adb.await_args.args, ("adb", "-s", "emulator-5682", "emu", "kill"))
            send.assert_not_called()

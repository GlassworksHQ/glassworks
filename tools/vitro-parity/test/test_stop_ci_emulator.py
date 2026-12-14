"""Only the parity job's own AVD can be stopped. No Android SDK or running emulator needed."""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import unittest
from unittest.mock import call, patch

HERE = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HERE))
import stop_ci_emulator as stop  # noqa: E402


class ShutdownTest(unittest.TestCase):
    def test_draw_exit_status_survives_cleanup_and_the_job_budget_stays_put(self):
        workflow = (HERE.parents[1] / ".github/workflows/pr.yml").read_text(encoding="utf8")
        job = workflow.split("  vitro-parity:\n", 1)[1].split("      - name: Compare", 1)[0]
        self.assertIn("timeout-minutes: 60", job)
        script = job.split("          script: >-\n", 1)[1]
        self.assertIn("stop_ci_emulator.py", script)
        if shutil.which("sh"):
            command = " ".join(script.splitlines()).replace("${{ matrix.shard }}", "0")
            for status in (0, 7):
                # Run the action's folded command with stand-ins, including a cleanup failure.
                stubs = f"grep() {{ return 0; }}; node() {{ return {status}; }}; python3() {{ echo cleanup; return 1; }}; "
                run = subprocess.run(["sh", "-c", stubs + command], capture_output=True, text=True, check=False)
                self.assertEqual(run.stdout.strip(), "cleanup")
                self.assertEqual(run.returncode, status)

    def test_matches_exact_avd_and_port_only(self):
        argv = ["qemu-system-x86_64", "-port", "1234", "-avd", "test"]
        self.assertTrue(stop.owned(argv, "1234"))
        self.assertFalse(stop.owned(argv, "123"))
        self.assertFalse(stop.owned([*argv[:-1], "test-other"], "1234"))
        self.assertFalse(stop.owned(["bash", *argv[1:]], "1234"))

    def test_no_signals_or_adb_outside_the_ci_job(self):
        with patch.dict(os.environ, {}, clear=True), patch.object(stop, "shutdown") as shutdown:
            stop.main()
            shutdown.assert_not_called()

    def test_acknowledged_kill_that_never_exits_is_bounded(self):
        self.assert_bounded_shutdown(None)

    def test_adb_timeout_still_reaps_a_stuck_process(self):
        self.assert_bounded_shutdown(subprocess.TimeoutExpired("adb", 5))

    def assert_bounded_shutdown(self, failure):
        with (
            patch.object(stop.signal, "SIGKILL", 9, create=True),
            patch.object(stop.subprocess, "run", side_effect=failure) as adb,
            patch.object(stop, "exited", return_value=False) as exited,
            patch.object(stop.signal, "pidfd_send_signal", create=True) as send,
        ):
            stop.shutdown("1234", 7)
            self.assertEqual(adb.call_args.args[0][-2:], ["emu", "kill"])
            self.assertLessEqual(adb.call_args.kwargs["timeout"], 5)
            self.assertEqual(exited.call_args_list, [call(7, 20), call(7, 5)])
            send.assert_called_once_with(7, 9)

    def test_normal_shutdown_needs_no_signal(self):
        with patch.object(stop.subprocess, "run"), patch.object(stop, "exited", return_value=True), \
                patch.object(stop.signal, "pidfd_send_signal", create=True) as send:
            stop.shutdown("1234", 7)
            send.assert_not_called()

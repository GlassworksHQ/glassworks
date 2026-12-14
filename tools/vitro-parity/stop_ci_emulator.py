"""Stop the Linux parity job's test AVD before android-emulator-runner waits on its output pipes.

An OK from "emu kill" can precede a stuck QEMU process (#2219). Hold a pidfd across the
grace period so a recycled PID can never redirect the signal. No local device.sh usage.
"""
import os
from pathlib import Path
import select
import signal
import subprocess


def owned(argv, port):
    """Match the exact launch arguments of the runner and of device.mjs's recovery command."""
    return (bool(argv) and Path(argv[0]).name.startswith("qemu-system-")
            and ("-avd", "test") in zip(argv, argv[1:])
            and ("-port", port) in zip(argv, argv[1:]))


def exited(fd, seconds):
    poll = select.poll()
    poll.register(fd, select.POLLIN)
    return bool(poll.poll(seconds * 1000))


def shutdown(port, fd):
    try:
        subprocess.run(["adb", "-s", f"emulator-{port}", "emu", "kill"], timeout=5, check=False)
    except (OSError, subprocess.TimeoutExpired):
        print("Emulator shutdown request failed. Checking whether QEMU exited.")
    if not exited(fd, 20):
        print("::warning::The parity emulator did not exit after 20 seconds. Stopping its QEMU process.")
        try:
            signal.pidfd_send_signal(fd, signal.SIGKILL)
        except ProcessLookupError:
            return  # Exited between the poll and the signal.
        if not exited(fd, 5):
            print("::warning::The parity emulator still has not exited.")


def main():
    port = os.environ.get("EMULATOR_PORT", "")
    if (os.environ.get("GITHUB_ACTIONS") != "true" or not port.isdecimal()
            or os.environ.get("ANDROID_SERIAL") != f"emulator-{port}"):
        return
    sdk = (Path(os.environ["ANDROID_HOME"]) / "emulator").resolve()
    for proc in Path("/proc").iterdir():
        if not proc.name.isdecimal():
            continue
        try:
            fd = os.pidfd_open(int(proc.name))
        except (ProcessLookupError, PermissionError):
            continue
        try:
            if not (proc / "exe").resolve(strict=True).is_relative_to(sdk):
                continue
            argv = os.fsdecode((proc / "cmdline").read_bytes()).split("\0")
            if owned(argv, port):
                shutdown(port, fd)
                return
        except (FileNotFoundError, ProcessLookupError, PermissionError):
            continue
        finally:
            os.close(fd)
    print("No matching test AVD process. Leaving cleanup to the emulator runner.")


if __name__ == "__main__":
    main()

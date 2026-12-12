"""Local integration test. Uses real image files, a disposable copy and simulated ADB and USB."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
ap = argparse.ArgumentParser(description=__doc__)
ap.add_argument("base", type=Path, help="expanded Glass Panes system image")
ap.add_argument("stock", type=Path, help="stock raw system image or extracted firmware directory")
args = ap.parse_args()
with tempfile.TemporaryDirectory(prefix="venus-test-") as tmp:
    root = Path(tmp)
    image = root / "system.raw"
    shutil.copyfile(args.base, image)
    with image.open("ab") as f:
        assert f.tell() in (1_288_413_184, 0x4cccd000)
        f.write(b"X" * (0x4cccd000 - f.tell()))
    out = root / "build"
    fake = root / "adb"
    fake.write_text('''#!/usr/bin/env python3
import sys, shutil
from pathlib import Path
root = Path(__file__).parent
args = sys.argv[1:]
if args == ["devices"]:
    print("List of devices attached\\nsimulation\\tdevice")
    sys.exit()
assert args[:2] == ["-s", "simulation"]
if args[2] == "shell":
    print({"getprop ro.build.fingerprint": "Android/msm8916_64/msm8916_64:6.0.1/test",
           "cat /proc/cmdline": "androidboot.serialno=simulation",
           "cat /proc/mounts": "/dev/block/mmcblk0p22 /system ext4 ro,relatime 0 0",
           "dmesg": ""}[args[3]])
elif args[2] == "exec-out":
    assert args[3] == "dd if=/dev/block/mmcblk0p22 bs=1048576 2>/dev/null"
    with (root / "system.raw").open("rb") as f:
        shutil.copyfileobj(f, sys.stdout.buffer, 1048576)
elif args[2] == "pull":
    import subprocess
    subprocess.run([sys.argv[0] + "-debugfs", "-R", "dump " + args[3][7:] + " " + args[4],
                    str(root / "system.raw")], check=True)
else:
    raise AssertionError("unexpected ADB command")
''')
    fake.chmod(0o700)
    import runpy
    builder = runpy.run_path(str(HERE / "make-patch.py"))
    (root / "adb-debugfs").symlink_to(builder["find_tool"]("debugfs"))
    env = {**os.environ, "PATH": tmp + os.pathsep + os.environ["PATH"]}
    cmd = [sys.executable, str(HERE / "make-patch.py"), "--out", str(out)]
    source = "--stock-dir" if args.stock.is_dir() else "--stock-image"
    subprocess.run(cmd + ["--from-device", source, str(args.stock)], check=True, env=env)
    (out / "simulation.raw").symlink_to(image)
    for action, flag in (("patch", "--verify"), ("restore", "--verify-restore")):
        subprocess.run(["node", str(HERE / "test-flash.mjs"), str(out), action], check=True)
        subprocess.run(cmd + [flag], check=True, env=env)
    print("Patch and restore both verified against full simulated partition reads.")

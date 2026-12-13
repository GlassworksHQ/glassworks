#!/usr/bin/env python3
"""
Mirror 1.1 (mirror_v1_1, NXP i.MX8M Mini, Mirror OS 5.1.0) U-Boot `booti` control test.

What this touches:
- U-Boot / firmware partitions: RAM ONLY (read-only on eMMC). NEVER runs `saveenv`,
  `mmc write`, `write`, or `fastboot flash`. `boot0`, `boot1`, `boot_a`, `boot_b`,
  `dtbo_a`, `vbmeta_a`, and `super` are never written.
- Android runtime: once Linux boots, stock Android mounts `/metadata` (mmcblk2p6) and
  `/data` (mmcblk2p9) read-write, just like a normal power-on. Keep verified backups of
  the eMMC user area, `boot0`, and `boot1` before running.

Requirements:
- Python 3.8+
- pyserial (`pip install pyserial`)
- 1.8 V USB-to-TTL adapter on A53_UART (115200 8N1, flow control off). NEVER use 3.3 V or 5 V.
- Local `vbmeta_a.img` (used only to compute `sha256(vbmeta_a.img[:3456])` locally).

Example (Windows):
  python uart-booti-test.py --port COM3 --vbmeta vbmeta_a.img --wait-uboot

Example (dry run, no serial port needed):
  python uart-booti-test.py --dry-run --vbmeta vbmeta_a.img
"""

from __future__ import annotations

import argparse
import datetime
import hashlib
import re
import struct
import sys
import time
from pathlib import Path

# Verified Mirror OS 5.1.0 slot-A layout (512-byte sectors)
KERNEL_ADDR = 0x40480000
KERNEL_LBA = 0x8004
KERNEL_SECTORS = 0xF299  # 62,105 sectors (31,797,760 bytes)

DTBO_LOAD_ADDR = 0x43000000
FDT_ADDR = 0x43000040
DTBO_LBA = 0x4000
DTBO_SECTORS = 0x5E  # 94 sectors (47,935 bytes)
FDT_TOTALSIZE = 0xBAFF  # 47,871 bytes
FDT_RESIZE_PAD = 0x4000  # 16 KiB headroom (fdt_high=0xffffffffffffffff disables relocation)

RAMDISK_ADDR = 0x44680000
RAMDISK_LBA = 0x172A0
RAMDISK_SECTORS = 0x366E  # 13,934 sectors (7,134,106 bytes)
RAMDISK_SIZE = 0x6CDB9A  # 7,134,106 bytes

PROMPT = "u-boot=>"


def compute_vbmeta_digest(path: Path) -> tuple[int, str]:
    data = path.read_bytes()
    if len(data) < 256 or data[:4] != b"AVB0":
        raise SystemExit(f"ERROR: {path} does not start with AVB0 magic")
    auth_size, aux_size = struct.unpack_from(">QQ", data, 12)
    total = 256 + auth_size + aux_size
    if total > len(data):
        raise SystemExit(f"ERROR: {path} AVB0 total size {total} exceeds file size {len(data)}")
    digest = hashlib.sha256(data[:total]).hexdigest()
    return total, digest


def parse_vbmeta_partuuid(mmc_part_out: str) -> str:
    # Matches U-Boot `mmc part` block for "vbmeta_a" and extracts its partition GUID
    m = re.search(
        r'"vbmeta_a".*?guid:\s*([0-9a-fA-F-]+)',
        mmc_part_out,
        re.DOTALL,
    )
    if not m:
        raise RuntimeError("Could not find vbmeta_a partition GUID in `mmc part` output")
    return f"PARTUUID={m.group(1)}"


def parse_serial(printenv_serial_out: str) -> str:
    m = re.search(r"serial#=([^\r\n]+)", printenv_serial_out)
    if not m:
        raise RuntimeError("Could not parse serial# from `printenv serial#`")
    return m.group(1).strip()


def sanitize_log(text: str, secrets: list[str]) -> str:
    out = text
    for s in secrets:
        if s and len(s) >= 6:
            out = out.replace(s, "[redacted]")
            out = out.replace(s.lower(), "[redacted]")
            out = out.replace(s.upper(), "[redacted]")
    # Belt-and-suspenders regex redaction
    out = re.sub(r"(androidboot\.serialno=)[^\s]+", r"\1[redacted]", out)
    out = re.sub(r"(androidboot\.btmacaddr=)[^\s]+", r"\1[redacted]", out)
    out = re.sub(r"(androidboot\.vbmeta\.device=)[^\s]+", r"\1[redacted]", out)
    out = re.sub(r"(androidboot\.vbmeta\.digest=)[^\s]+", r"\1[redacted]", out)
    out = re.sub(r"(serial#=)[^\r\n]+", r"\1[redacted]", out)
    out = re.sub(
        r"\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b",
        "[GUID-redacted]",
        out,
    )
    return out


def build_bootargs_chunks(
    *,
    serialno: str,
    btmac: str | None,
    vbmeta_device: str,
    vbmeta_size: int,
    vbmeta_digest: str,
    mode: str,
    keystore: str,
) -> tuple[list[tuple[str, str]], str]:
    if mode == "orange":
        vstate, locked, dev_state = "orange", "0", "unlocked"
    elif mode == "green":
        vstate, locked, dev_state = "green", "1", "locked"
    else:
        raise ValueError(f"Unsupported mode: {mode}")

    a1 = (
        "console=ttymxc1,115200 earlycon=ec_imx6q,0x30890000,115200 "
        "init=/init androidboot.console=ttymxc1 androidboot.hardware=freescale "
        "firmware_class.path=/vendor/firmware loop.max_part=7 transparent_hugepage=never"
    )
    a2 = (
        "androidboot.lcd_density=240 androidboot.primary_display=imx-drm "
        "androidboot.wificountrycode=US cma=800M@0x400M-0xb80M buildvariant=user "
        "androidboot.soc_type=imx8mm androidboot.boot_device_root=mmcblk2 "
        "androidboot.bootreason=cold,powerkey"
    )
    a3_parts = [f"androidboot.serialno={serialno}"]
    if btmac:
        a3_parts.append(f"androidboot.btmacaddr={btmac}")
    a3_parts.extend(
        [
            f"androidboot.verifiedbootstate={vstate}",
            f"androidboot.flash.locked={locked}",
            "androidboot.slot_suffix=_a",
            "androidboot.force_normal_boot=1",
            f"androidboot.keystore={keystore}",
        ]
    )
    a3 = " ".join(a3_parts)
    a4 = (
        f"androidboot.vbmeta.device={vbmeta_device} "
        "androidboot.vbmeta.avb_version=1.1 "
        f"androidboot.vbmeta.device_state={dev_state} "
        "androidboot.vbmeta.hash_alg=sha256 "
        f"androidboot.vbmeta.size={vbmeta_size} "
        f"androidboot.vbmeta.digest={vbmeta_digest}"
    )
    chunks = [("a1", a1), ("a2", a2), ("a3", a3), ("a4", a4)]
    full = f"{a1} {a2} {a3} {a4}"
    return chunks, full


class UBootSession:
    def __init__(self, ser, char_delay: float = 0.004) -> None:
        self.ser = ser
        self.char_delay = char_delay
        self.transcript: list[str] = []

    def _read_available(self) -> str:
        n = self.ser.in_waiting
        data = self.ser.read(n or 1)
        if not data:
            return ""
        text = data.decode("utf-8", errors="replace")
        self.transcript.append(text)
        return text

    def wait_for_prompt(self, timeout: float = 15.0, interrupt_autoboot: bool = False) -> str:
        buf = ""
        deadline = time.monotonic() + timeout
        last_poke = 0.0
        while time.monotonic() < deadline:
            if interrupt_autoboot and (time.monotonic() - last_poke) >= 0.15:
                self.ser.write(b"\r")
                self.ser.flush()
                last_poke = time.monotonic()
            chunk = self._read_available()
            if chunk:
                buf += chunk
                if PROMPT in buf:
                    return buf
        raise TimeoutError(f"Timed out waiting for `{PROMPT}`. Last output:\n{buf[-400:]}")

    def send_cmd(self, cmd: str, timeout: float = 20.0) -> str:
        # Safety guardrail: refuse any persistent write command unconditionally
        stripped = cmd.strip().lower()
        for forbidden in ("saveenv", "mmc write", "fastboot", "ext4write", "gzwrite", "fuse prog"):
            if stripped.startswith(forbidden) or f"; {forbidden}" in stripped:
                raise RuntimeError(f"Refusing forbidden persistent command: {cmd}")

        # Drain any stale input
        while self.ser.in_waiting:
            self._read_available()

        # Pace bytes slowly so 115200 UART never drops characters
        for ch in cmd.encode("ascii"):
            self.ser.write(bytes([ch]))
            self.ser.flush()
            time.sleep(self.char_delay)
        self.ser.write(b"\r")
        self.ser.flush()
        return self.wait_for_prompt(timeout=timeout, interrupt_autoboot=False)

    def stream_boot(self, boot_cmd: str, duration: float, echo_live: bool = True) -> str:
        while self.ser.in_waiting:
            self._read_available()
        for ch in boot_cmd.encode("ascii"):
            self.ser.write(bytes([ch]))
            self.ser.flush()
            time.sleep(self.char_delay)
        self.ser.write(b"\r")
        self.ser.flush()

        buf = ""
        deadline = time.monotonic() + duration
        print(f"\n--- Streaming UART boot log for {int(duration)}s (Ctrl+C to stop early) ---\n")
        try:
            while time.monotonic() < deadline:
                chunk = self._read_available()
                if chunk:
                    buf += chunk
                    if echo_live:
                        sys.stdout.write(chunk)
                        sys.stdout.flush()
        except KeyboardInterrupt:
            print("\n--- Stopped streaming early (Ctrl+C) ---")
        return buf


def main() -> int:
    ap = argparse.ArgumentParser(
        description="RAM-only U-Boot `booti` control test for Mirror 1.1 (zero U-Boot/firmware writes)"
    )
    ap.add_argument("--port", help="Serial port (e.g. COM3, /dev/cu.usbserial-XXXX, /dev/ttyUSB0)")
    ap.add_argument("--baud", type=int, default=115200, help="Baud rate (default: 115200)")
    ap.add_argument("--vbmeta", type=Path, required=True, help="Path to local stock vbmeta_a.img")
    ap.add_argument("--serialno", help="Override androidboot.serialno (default: read from `printenv serial#`)")
    ap.add_argument("--btmac", help="Optional androidboot.btmacaddr (from Dec 8 log)")
    ap.add_argument(
        "--vbmeta-device",
        help="Override androidboot.vbmeta.device (default: auto-read PARTUUID from `mmc part`)",
    )
    ap.add_argument(
        "--mode",
        choices=("orange", "green"),
        default="orange",
        help="Verified boot cmdline mode (default: orange = honest unlocked alternate boot)",
    )
    ap.add_argument(
        "--keystore",
        choices=("trusty", "software"),
        default="trusty",
        help="androidboot.keystore value (default: trusty; use software for keymaster@3.0-imx fallback)",
    )
    ap.add_argument(
        "--wait-uboot",
        action="store_true",
        help="Continuously send Enter to catch the 2-second U-Boot autoboot prompt while powering on",
    )
    ap.add_argument(
        "--char-delay-ms",
        type=float,
        default=4.0,
        help="Delay per transmitted character in ms to prevent UART drops (default: 4.0)",
    )
    ap.add_argument(
        "--capture-seconds",
        type=float,
        default=90.0,
        help="How long to capture UART log after `booti` (default: 90s)",
    )
    ap.add_argument("--log-dir", type=Path, default=Path("."), help="Directory for raw + sanitized logs")
    ap.add_argument("--dry-run", action="store_true", help="Print commands without opening serial port")
    args = ap.parse_args()

    vbmeta_size, vbmeta_digest = compute_vbmeta_digest(args.vbmeta)
    print(f"[ok] Verified {args.vbmeta.name}: AVB0 size={vbmeta_size} bytes (SHA-256 computed locally)")

    if args.dry_run:
        chunks, full = build_bootargs_chunks(
            serialno=args.serialno or "<AUTO_FROM_PRINTENV>",
            btmac=args.btmac,
            vbmeta_device=args.vbmeta_device or "<AUTO_PARTUUID_FROM_MMC_PART>",
            vbmeta_size=vbmeta_size,
            vbmeta_digest="<LOCAL_SHA256_OF_VBMETA>",
            mode=args.mode,
            keystore=args.keystore,
        )
        print("\n=== DRY RUN (no serial port opened) ===")
        for line in [
            "mmc dev 2",
            f"mmc read 0x{KERNEL_ADDR:x} 0x{KERNEL_LBA:x} 0x{KERNEL_SECTORS:x}",
            f"mmc read 0x{DTBO_LOAD_ADDR:x} 0x{DTBO_LBA:x} 0x{DTBO_SECTORS:x}",
            f"mmc read 0x{RAMDISK_ADDR:x} 0x{RAMDISK_LBA:x} 0x{RAMDISK_SECTORS:x}",
            f"fdt addr 0x{FDT_ADDR:x}",
            "fdt header",
            f"fdt resize 0x{FDT_RESIZE_PAD:x}",
            *[f"setenv {k} '{v}'" for k, v in chunks],
            'setenv bootargs "${a1} ${a2} ${a3} ${a4}"',
            "printenv bootargs",
            f"booti 0x{KERNEL_ADDR:x} 0x{RAMDISK_ADDR:x}:0x{RAMDISK_SIZE:x} 0x{FDT_ADDR:x}",
        ]:
            print(" ", line)
        print(f"\nTotal bootargs length: {len(full)} bytes (mode={args.mode}, keystore={args.keystore})")
        return 0

    if not args.port:
        raise SystemExit("ERROR: --port is required unless --dry-run is set")

    try:
        import serial  # type: ignore
    except ImportError:
        raise SystemExit("ERROR: pyserial is required. Install with: pip install pyserial")

    print(f"[info] Opening {args.port} @ {args.baud} 8N1 (no flow control)...")
    ser = serial.Serial(
        port=args.port,
        baudrate=args.baud,
        bytesize=serial.EIGHTBITS,
        parity=serial.PARITY_NONE,
        stopbits=serial.STOPBITS_ONE,
        timeout=0.1,
        xonxoff=False,
        rtscts=False,
        dsrdtr=False,
    )

    session = UBootSession(ser, char_delay=args.char_delay_ms / 1000.0)
    secrets: list[str] = [vbmeta_digest]
    if args.btmac:
        secrets.append(args.btmac)

    try:
        if args.wait_uboot:
            print("[info] Waiting for U-Boot prompt (power on the Mirror now)...")
            session.wait_for_prompt(timeout=60.0, interrupt_autoboot=True)
        else:
            print("[info] Checking for active `u-boot=>` prompt...")
            ser.write(b"\r")
            ser.flush()
            session.wait_for_prompt(timeout=10.0, interrupt_autoboot=False)
        print("[ok] Reached `u-boot=>`")

        out = session.send_cmd("mmc dev 2")
        if "mmc2(part 0)" not in out:
            raise RuntimeError(f"Expected mmc2(part 0), got:\n{out}")
        print("[ok] Selected mmc2(part 0)")

        serialno = args.serialno or parse_serial(session.send_cmd("printenv serial#"))
        secrets.append(serialno)
        vbmeta_device = args.vbmeta_device or parse_vbmeta_partuuid(session.send_cmd("mmc part"))
        secrets.append(vbmeta_device.replace("PARTUUID=", ""))
        print("[ok] Collected local serial# and vbmeta_a PARTUUID (redacted from sanitized log)")

        for label, addr, lba, count in [
            ("kernel (boot_a)", KERNEL_ADDR, KERNEL_LBA, KERNEL_SECTORS),
            ("dtbo_a", DTBO_LOAD_ADDR, DTBO_LBA, DTBO_SECTORS),
            ("ramdisk (boot_a)", RAMDISK_ADDR, RAMDISK_LBA, RAMDISK_SECTORS),
        ]:
            print(f"[info] Loading {label} into RAM @ 0x{addr:x} ({count} sectors)...")
            res = session.send_cmd(f"mmc read 0x{addr:x} 0x{lba:x} 0x{count:x}", timeout=30.0)
            if f"{count} blocks read: OK" not in res:
                raise RuntimeError(f"MMC read failed for {label}:\n{res}")
            print(f"[ok] {label} loaded")

        session.send_cmd(f"fdt addr 0x{FDT_ADDR:x}")
        hdr = session.send_cmd("fdt header")
        if "0xd00dfeed" not in hdr.lower() or f"0x{FDT_TOTALSIZE:x}" not in hdr.lower():
            raise RuntimeError(f"Unexpected FDT header at 0x{FDT_ADDR:x}:\n{hdr}")
        resize_out = session.send_cmd(f"fdt resize 0x{FDT_RESIZE_PAD:x}")
        if "error" in resize_out.lower() or "fdt_err" in resize_out.lower():
            raise RuntimeError(f"fdt resize failed:\n{resize_out}")
        print(f"[ok] Verified FDT header (0xd00dfeed, 0x{FDT_TOTALSIZE:x}) and resized +0x{FDT_RESIZE_PAD:x}")

        chunks, expected_bootargs = build_bootargs_chunks(
            serialno=serialno,
            btmac=args.btmac,
            vbmeta_device=vbmeta_device,
            vbmeta_size=vbmeta_size,
            vbmeta_digest=vbmeta_digest,
            mode=args.mode,
            keystore=args.keystore,
        )
        for name, val in chunks:
            session.send_cmd(f"setenv {name} '{val}'")
        session.send_cmd('setenv bootargs "${a1} ${a2} ${a3} ${a4}"')

        verify_out = session.send_cmd("printenv bootargs")
        m = re.search(r"bootargs=([^\r\n]+)", verify_out)
        if not m or m.group(1).strip() != expected_bootargs:
            raise RuntimeError(
                "bootargs verification mismatch (UART dropped/corrupted chars) — aborting before booti!\n"
                f"Expected length: {len(expected_bootargs)}\n"
                f"Got length:      {len(m.group(1).strip()) if m else 0}"
            )
        print(f"[ok] Verified bootargs byte-for-byte ({len(expected_bootargs)} bytes; mode={args.mode}, keystore={args.keystore})")

        boot_cmd = f"booti 0x{KERNEL_ADDR:x} 0x{RAMDISK_ADDR:x}:0x{RAMDISK_SIZE:x} 0x{FDT_ADDR:x}"
        print(f"[info] Launching RAM-only boot: {boot_cmd}")
        session.stream_boot(boot_cmd, duration=args.capture_seconds, echo_live=True)
    finally:
        ser.close()
        stamp = datetime.datetime.now().strftime("%Y%m%d-%H%M%S")
        args.log_dir.mkdir(parents=True, exist_ok=True)
        raw_text = "".join(session.transcript)
        raw_path = args.log_dir / f"booti-raw-{stamp}.log"
        san_path = args.log_dir / f"booti-sanitized-{stamp}.log"
        raw_path.write_text(raw_text, encoding="utf-8")
        san_path.write_text(sanitize_log(raw_text, secrets), encoding="utf-8")
        print(f"\n[ok] Saved raw log (KEEP PRIVATE): {raw_path}")
        print(f"[ok] Saved sanitized log (safe to share): {san_path}")

    return 0


if __name__ == "__main__":
    raise SystemExit(main())

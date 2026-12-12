#!/usr/bin/env python3
"""Build and verify a Mirror Venus transplant. Only a live, read-only backup can authorize
the browser flasher. --no-adb builds a rehearsal for an image file. See README.md.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

# --- what we transplant -----------------------------------------------------

FIRMWARE_DIR = "/etc/firmware"
# Order matters only for the report: venus.mdt is the ELF header the PIL reads first.
VENUS_FILES = ["venus.mdt", "venus.b00", "venus.b01", "venus.b02", "venus.b03", "venus.b04", "venus.mbn"]

# SHA-256 of the stock 1.24.0 files these hashes come from (mirror-surgical-adb-2026-11-25T01-30-41).
STOCK_SHA256 = {
    "venus.mdt": "ce94545d0a7a34786e0a9ea6f36ccff69face33344f47ce8edeae76b2c418512",
    "venus.b00": "b4f728fd853fe4d31a73f02ae6399072de12885cc5a251dbbc37b5ff18669752",
    "venus.b01": "81d5576c5738f1b649217b2d4128aba34b76f8d78e8a6ce41b02805332245bc1",
    "venus.b02": "35c22fbe6c7098d4b547e39a22c2d774ab88e0d23bda54fa92de73c5bb2cf6b8",
    "venus.b03": "9f6a84730d5b55b5d29b551a0694a894b4aa4a9c7e5cdb5f3f6b76f8ec3df53d",
    "venus.b04": "43b09596e1496809aaa964b34c146580f0566c86bc9d7218a1288fd15fb93424",
    "venus.mbn": "e4e578b45fa19cbac5fd908909ca8ef4675e28b9fdf2007b585744b7b090c5d2",
}
# SHA-256 of what Lemon Glass Panes carries (frames/lululemon-mirror/research/option-c-vendor-files.tsv).
# If the base image does not match these, it is not the image these blocks were computed against.
BASE_SHA256 = {
    "venus.mdt": "36f5cf9770bdefb7b93a0ae80eb78329c8733512db3da90e39d6cb35b81f2d22",
    "venus.b00": "3fc987dc5eebc72b78baea5c7041e73a69b83515083a9a21e324a5b5303bea97",
    "venus.b01": "79683f6b2689e2c67f1d08eba047c6c254e0fed36d2ae9ae178b24f57f9f9095",
    "venus.b02": "3561cebc7708d8778d55abfd6b60ddfeab2816727c6b6f964e748662e393b953",
    "venus.b03": "6278515e5a7d29865d077d29166f93c74cfafd3b1cc1bb4e6ff37e0a11fe2bf8",
    "venus.b04": "43b09596e1496809aaa964b34c146580f0566c86bc9d7218a1288fd15fb93424",
    "venus.mbn": "1bc52bcbfef07ab9f75257293cf1ece7c74b68e7dd4d67187d6ddfb12857e39f",
}

# Mirror / LK facts (frames/lululemon-mirror/installer/src/flash.ts).
MIRROR_SYSTEM_BYTES = 1_288_491_008

SPARSE_MAGIC = 0xED26FF3A
CHUNK_RAW, CHUNK_FILL, CHUNK_DONT_CARE = 0xCAC1, 0xCAC2, 0xCAC3

DEFAULT_BASE = "~/mirror-flash/images/system.img"
DEFAULT_STOCK_ZIP = "~/Downloads/mirror-surgical-adb-2026-11-25T01-30-41.zip"
SYSTEM_STOCK_MEMBER = "backup/system-stock.raw.img"


# --- small helpers ----------------------------------------------------------

def say(msg: str = "") -> None:
    print(msg, flush=True)


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def sha256_file(path: Path, chunk: int = 1 << 20) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while True:
            b = f.read(chunk)
            if not b:
                break
            h.update(b)
    return h.hexdigest()


def expand(p: str | os.PathLike) -> Path:
    return Path(os.path.expanduser(str(p))).resolve()


def find_tool(name: str) -> str:
    found = shutil.which(name)
    if found:
        return found
    for p in ("/opt/homebrew/opt/e2fsprogs/sbin", "/usr/local/opt/e2fsprogs/sbin", "/sbin", "/usr/sbin"):
        cand = Path(p) / name
        if cand.exists():
            return str(cand)
    raise SystemExit(f"{name} not found. Install e2fsprogs (macOS: brew install e2fsprogs).")


def run(cmd: list[str], **kw) -> subprocess.CompletedProcess:
    r = subprocess.run(cmd, capture_output=True, text=True, **kw)
    if r.returncode != 0:
        raise SystemExit(f"command failed ({r.returncode}): {' '.join(cmd)}\n{r.stdout}{r.stderr}")
    return r


# --- Android sparse images --------------------------------------------------

def is_sparse_header(head: bytes) -> bool:
    return len(head) >= 4 and struct.unpack("<I", head[:4])[0] == SPARSE_MAGIC


def unsparse(src: Path, dst: Path) -> int:
    with src.open("rb") as f, dst.open("wb") as out:
        magic, major, minor, fhdr, chdr, blk, blocks, chunks, _ = struct.unpack("<IHHHHIIII", f.read(28))
        if (magic, major, minor, fhdr, chdr, blk) != (SPARSE_MAGIC, 1, 0, 28, 12, 4096) or blocks * blk > MIRROR_SYSTEM_BYTES:
            raise SystemExit("Unsupported sparse header")
        for i in range(chunks):
            typ, _, count, total = struct.unpack("<HHII", f.read(12))
            n = count * blk
            if out.tell() + n > blocks * blk:
                raise SystemExit("Sparse chunk exceeds image")
            if typ == CHUNK_RAW and total == 12 + n:
                while n:
                    data = f.read(min(n, 1 << 20))
                    if not data:
                        raise SystemExit("Truncated RAW chunk")
                    out.write(data)
                    n -= len(data)
            elif typ == CHUNK_FILL and total == 16:
                word = f.read(4)
                if len(word) != 4:
                    raise SystemExit("Truncated FILL chunk")
                while n:
                    size = min(n, 1 << 20)
                    out.write(word * (size // 4))
                    n -= size
            elif typ == CHUNK_DONT_CARE and total == 12:
                out.seek(n, os.SEEK_CUR)
            elif typ == 0xCAC4 and count == 0 and total == 16 and len(f.read(4)) == 4:
                continue
            else:
                raise SystemExit(f"Invalid sparse chunk {i}")
        if out.tell() != blocks * blk or f.read(1):
            raise SystemExit("Incorrect sparse length")
        out.truncate()
    return blocks * blk


def write_sparse_header(out, block_size: int, blocks: int, chunks: int) -> None:
    out.write(struct.pack("<IHHHHIIII", SPARSE_MAGIC, 1, 0, 28, 12, block_size, blocks, chunks, 0))


def build_sparse_from_runs(runs: list[tuple[int, int]], total_blocks: int, block_size: int, src: Path, dst: Path) -> int:
    """Streams RAW runs from `src` into a sparse image. Returns bytes written."""
    pos = 0
    chunks: list[tuple[int, int]] = []
    for start, count in runs:
        if start > pos:
            chunks.append((CHUNK_DONT_CARE, start - pos))
        chunks.append((CHUNK_RAW, count))
        pos = start + count
    if pos < total_blocks:
        chunks.append((CHUNK_DONT_CARE, total_blocks - pos))

    with open(src, "rb") as f, open(dst, "wb") as out:
        write_sparse_header(out, block_size, total_blocks, len(chunks))
        pos = 0
        for typ, count in chunks:
            if typ == CHUNK_DONT_CARE:
                out.write(struct.pack("<HHII", typ, 0, count, 12))
                pos += count
                continue
            # Each run's payload comes from its own offset: the file position must jump, not run on.
            f.seek(pos * block_size)
            payload_len = count * block_size
            out.write(struct.pack("<HHII", CHUNK_RAW, 0, count, 12 + payload_len))
            left = payload_len
            while left:
                b = f.read(min(1 << 20, left))
                if not b:
                    raise SystemExit(f"{src}: short read building {dst.name}")
                out.write(b)
                left -= len(b)
            pos += count
    return dst.stat().st_size


def check_sparse(path: Path, expected: Path, runs: list[tuple[int, int]]) -> None:
    """The diff lists ALL differing blocks. Verify each payload against its target at that offset."""
    with path.open("rb") as f, expected.open("rb") as target:
        magic, major, minor, fh, ch, blk, blocks, chunks, crc = struct.unpack("<IHHHHIIII", f.read(28))
        if (magic, major, minor, fh, ch, blk, crc) != (SPARSE_MAGIC, 1, 0, 28, 12, 4096, 0) or blocks * blk != expected.stat().st_size:
            raise SystemExit(f"Invalid header in {path.name}")
        pos = 0
        found = []
        for _ in range(chunks):
            typ, _, count, total = struct.unpack("<HHII", f.read(12))
            if typ == CHUNK_RAW and total == 12 + count * blk:
                target.seek(pos * blk)
                if f.read(count * blk) != target.read(count * blk):
                    raise SystemExit(f"Wrong payload in {path.name} at block {pos}")
                found.append((pos, count))
            elif typ != CHUNK_DONT_CARE or total != 12:
                raise SystemExit(f"Invalid chunk in {path.name}")
            pos += count
        if found != runs or pos != blocks or f.read(1):
            raise SystemExit(f"Wrong ranges in {path.name}")


# --- ext4 through debugfs ---------------------------------------------------

class Image:
    def __init__(self, path: Path, debugfs: str):
        self.path = path
        self.debugfs = debugfs

    def _r(self, cmd: str) -> str:
        r = run([self.debugfs, "-R", cmd, str(self.path)])
        return r.stdout + r.stderr

    def stat(self, fs_path: str) -> str:
        return self._r(f"stat {fs_path}")

    def size_and_extents(self, fs_path: str) -> tuple[int, list[tuple[int, int]]]:
        text = self.stat(fs_path)
        m = re.search(r"^Inode:\s*(\d+)", text, re.M)
        if not m:
            raise SystemExit(f"{self.path.name}: no {fs_path}")
        sm = re.search(r"Size:\s*(\d+)", text)
        size = int(sm.group(1)) if sm else 0
        ex = []
        logical = 0
        for a, b, c, d in re.findall(r"\((\d+)(?:-(\d+))?\):(\d+)(?:-(\d+))?", text.partition("EXTENTS:")[2]):
            length = int(b or a) - int(a) + 1
            if int(a) != logical or int(d or c) - int(c) + 1 != length:
                raise SystemExit(f"Unexpected extent layout for {fs_path}")
            logical += length
            ex.append((int(c), length))
        if not size or logical != (size + 4095) // 4096:
            raise SystemExit(f"Missing or incomplete extents for {fs_path}")
        return size, ex

    def inode(self, fs_path: str) -> int:
        m = re.search(r"^Inode:\s*(\d+)", self.stat(fs_path), re.M)
        if not m:
            raise SystemExit(f"{self.path.name}: no {fs_path}")
        return int(m.group(1))

    def selinux(self, fs_path: str) -> str | None:
        out = self._r(f"ea_list {fs_path}")
        m = re.search(r'security\.selinux \(\d+\) = "([^"]*)"', out)
        return m.group(1).rstrip("\x00").replace("\\000", "").strip() if m else None

    def dump(self, fs_path: str, dst: Path) -> None:
        run([self.debugfs, "-R", f'dump {fs_path} "{dst}"', str(self.path)])
        if not dst.exists():
            raise SystemExit(f"{self.path.name}: could not dump {fs_path}")


class Superblock:
    def __init__(self, path: Path):
        with open(path, "rb") as f:
            f.seek(1024)
            sb = f.read(1024)
        if sb[56:58] != b"\x53\xef" or struct.unpack("<I", sb[24:28])[0] != 2:
            raise SystemExit("Expected a Mirror ext4 filesystem with 4096-byte blocks")
        self.block_size = 4096
        self.first_data_block = struct.unpack("<I", sb[20:24])[0]
        self.blocks = struct.unpack("<I", sb[4:8])[0]
        self.inodes_count = struct.unpack("<I", sb[0:4])[0]
        self.blocks_per_group = struct.unpack("<I", sb[32:36])[0]
        self.inodes_per_group = struct.unpack("<I", sb[40:44])[0]
        rev = struct.unpack("<I", sb[76:80])[0]
        self.inode_size = struct.unpack("<H", sb[88:90])[0] if rev >= 1 else 128
        incompat = struct.unpack("<I", sb[96:100])[0]
        self.desc_size = struct.unpack("<H", sb[254:256])[0] if incompat & 0x80 else 32
        if self.inode_size == 0:
            self.inode_size = 128
        self.inodes_per_block = self.block_size // self.inode_size
        self.groups = (self.blocks + self.blocks_per_group - 1) // self.blocks_per_group
        self.gdt_block = self.first_data_block + 1

    def group_metadata(self, path: Path, group: int) -> tuple[int, int, int]:
        gdt_off = self.gdt_block * self.block_size + group * self.desc_size
        with open(path, "rb") as f:
            f.seek(gdt_off)
            desc = f.read(self.desc_size)
        if self.desc_size != 32:
            raise SystemExit("Unexpected Mirror ext4 descriptor size")
        return struct.unpack("<III", desc[:12])

    def metadata(self, path: Path, inodes: set[int]) -> tuple[set[int], set[int]]:
        allocator = {0, self.gdt_block}
        tables = set()
        for group in range(self.groups):
            bitmap, inode_bitmap, table = self.group_metadata(path, group)
            allocator.update((bitmap, inode_bitmap))
            for inode in inodes:
                g, index = divmod(inode - 1, self.inodes_per_group)
                if g == group:
                    tables.add(table + index // self.inodes_per_block)
        return allocator, tables


# --- device (adb) -----------------------------------------------------------

def adb(args: list[str], serial: str | None, check: bool = True) -> str:
    cmd = ["adb"] + (["-s", serial] if serial else []) + args
    try:
        r = subprocess.run(cmd, capture_output=True, text=True, errors="replace", timeout=30)
    except subprocess.TimeoutExpired:
        raise SystemExit("ADB timed out") from None
    if check and r.returncode != 0:
        raise SystemExit("ADB read failed. Check the USB connection and authorization.")
    return r.stdout if not r.returncode else ""


def select_mirror(requested: str | None) -> str:
    devices = [line.split()[0] for line in adb(["devices"], None).splitlines()[1:]
               if line.strip().endswith("device")]
    if requested is None and len(devices) != 1:
        raise SystemExit("Connect one authorized Mirror over USB or select it with --serial.")
    serial = requested or devices[0]
    if serial not in devices:
        raise SystemExit("Selected device is unavailable.")
    fp = adb(["shell", "getprop ro.build.fingerprint"], serial).strip()
    if not fp.startswith("Android/msm8916_64/msm8916_64:6.0.1/"):
        raise SystemExit("Expected a Glass Panes Mirror. No device changes made.")
    return serial


def device_tag(serial: str, salt: str) -> str:
    cmdline = adb(["shell", "cat /proc/cmdline"], serial)
    match = re.search(r"(?:^|\s)androidboot\.serialno=(\S+)", cmdline)
    if not match:
        raise SystemExit("Cannot bind this backup to the fastboot device.")
    return sha256_bytes((salt + match[1].lower()).encode())


SYSTEM_NODE = "/dev/block/mmcblk0p22"


def read_system(serial: str, dst: Path) -> str:
    mounts = adb(["shell", "cat /proc/mounts"], serial).splitlines()
    system = [line.split() for line in mounts if len(line.split()) >= 4 and line.split()[1] == "/system"]
    if len(system) != 1 or system[0][2] != "ext4" or "ro" not in system[0][3].split(","):
        raise SystemExit("Expected /system mounted read-only as ext4.")
    source = system[0][0]
    if source != SYSTEM_NODE:
        if not re.fullmatch(r"/dev/block/[\w./-]+/by-name/system|/dev/block/by-name/system", source) or \
                adb(["shell", "readlink -f " + source], serial).strip() != SYSTEM_NODE:
            raise SystemExit("Unexpected /system partition. Stopping.")
    say("Reading the full system partition over ADB (1.2 GiB).")
    with dst.open("xb") as f:
        r = subprocess.run(["adb", "-s", serial, "exec-out", f"dd if={SYSTEM_NODE} bs=1048576 2>/dev/null"],
                           stdout=f, stderr=subprocess.PIPE)
    if r.returncode or dst.stat().st_size != MIRROR_SYSTEM_BYTES:
        raise SystemExit("Incomplete system read. ADB needs read access to the full partition. Do not flash.")
    return sha256_file(dst)


def device_pull_hash(serial: str | None, name: str, tmp: Path) -> str | None:
    dst = tmp / f"device-{name}"
    if dst.exists():
        dst.unlink()
    r = subprocess.run(["adb"] + (["-s", serial] if serial else []) + ["pull", f"/system/etc/firmware/{name}", str(dst)],
                       capture_output=True, text=True)
    if r.returncode != 0 or not dst.exists():
        return None
    return sha256_file(dst)


# --- steps ------------------------------------------------------------------

def resolve_base(arg: str, out: Path) -> Path:
    src = expand(arg)
    if not src.exists():
        raise SystemExit(f"base image not found: {src}\n  pass --base <path to the Glass Panes system.img>")
    raw = out / "base.raw"
    with open(src, "rb") as f:
        head = f.read(32)
    if is_sparse_header(head):
        say(f"base: unsparsing {src.name} ({src.stat().st_size:,} B sparse)")
        size = unsparse(src, raw)
    else:
        say(f"base: copying raw {src.name}")
        shutil.copyfile(src, raw)
        size = raw.stat().st_size
    say(f"base: raw {size:,} B")
    return raw


def resolve_stock(args, out: Path, debugfs: str) -> None:
    """Stage only the seven named blobs and verify all sources against the same pins."""
    stock_dir = out / "stock"
    stock_dir.mkdir()
    if args.stock_dir:
        source = expand(args.stock_dir)
        for name in VENUS_FILES:
            if not (source / name).is_file():
                raise SystemExit(f"Missing stock firmware file: {name}")
            shutil.copyfile(source / name, stock_dir / name)
    else:
        raw = out / "stock-system.raw"
        if args.stock_image:
            src = expand(args.stock_image)
            if not src.is_file():
                raise SystemExit(f"Stock image not found: {src}")
            with src.open("rb") as f:
                sparse = is_sparse_header(f.read(4))
            if sparse:
                unsparse(src, raw)
            else:
                raw = src
        else:
            zpath = expand(args.stock_zip or DEFAULT_STOCK_ZIP)
            if not args.stock_zip and not zpath.exists():
                candidates = list((Path.home() / "Downloads").glob("mirror-surgical-adb-*.zip"))
                if len(candidates) == 1:
                    zpath = candidates[0]
            if not zpath.is_file():
                raise SystemExit("Specify --stock-zip, --stock-image or --stock-dir for the stock 1.24.0 firmware.")
            with zipfile.ZipFile(zpath) as archive:
                members = [m for m in archive.infolist() if m.filename.endswith(SYSTEM_STOCK_MEMBER)]
                if len(members) != 1 or members[0].file_size != MIRROR_SYSTEM_BYTES:
                    raise SystemExit("Expected one complete stock system partition in the archive.")
                with archive.open(members[0]) as f, raw.open("xb") as dst:
                    shutil.copyfileobj(f, dst, 1 << 22)
        img = Image(raw, debugfs)
        for name in VENUS_FILES:
            img.dump(f"{FIRMWARE_DIR}/{name}", stock_dir / name)

    bad = [n for n in VENUS_FILES if sha256_file(stock_dir / n) != STOCK_SHA256[n]]
    if bad:
        raise SystemExit(
            "stock files do not match the pinned stock 1.24.0 hashes: " + ", ".join(bad) +
            "\n  a different stock build means different bytes; check the image before transplanting.")
    say(f"stock: {len(VENUS_FILES)} venus files, {sum((stock_dir / n).stat().st_size for n in VENUS_FILES):,} B, all hashes match")


def patch_image(base: Path, work: Path, stock_dir: Path, debugfs: str, block_size: int = 4096) -> dict:
    patched = work / "patched.raw"
    say(f"patch: copying base to {patched.name} (1.3 GiB, a few seconds)")
    shutil.copyfile(base, patched)
    img = Image(patched, debugfs)

    report = {"files": [], "rewritten": [], "overwritten": []}
    for name in VENUS_FILES:
        fs_path = f"{FIRMWARE_DIR}/{name}"
        new = stock_dir / name
        new_bytes = new.read_bytes()
        old_size, extents = img.size_and_extents(fs_path)
        label = img.selinux(fs_path)
        inode = img.inode(fs_path)
        if label != "u:object_r:system_file:s0":
            raise SystemExit(f"{name}: unexpected SELinux label")
        entry = {
            "name": name, "inode": inode, "old_bytes": old_size, "new_bytes": len(new_bytes),
            "sha256": STOCK_SHA256[name], "selinux": label, "extents": extents,
        }
        if sha256_file(new) == BASE_SHA256[name]:
            say(f"  {name:<10} identical to the base image, nothing to write")
            entry["mode"] = "unchanged"
            report["files"].append(entry)
            continue

        if len(new_bytes) == old_size:
            # Same length: write the bytes straight into the file's own blocks. No inode, bitmap
            # or directory block changes at all -- the part of the patch with no ext4 risk.
            with open(patched, "r+b") as f:
                off = 0
                for start, count in extents:
                    take = min(count * block_size, len(new_bytes) - off)
                    f.seek(start * block_size)
                    f.write(new_bytes[off:off + take])
                    if take < count * block_size:
                        # Zero what is left in the file's last block, at an absolute offset:
                        # a relative seek here would run into the next file's blocks.
                        f.seek(start * block_size + take)
                        f.write(b"\x00" * (count * block_size - take))
                    off += take
                if off != len(new_bytes):
                    raise SystemExit(f"{name}: extents hold {off} B, new file is {len(new_bytes)} B")
            entry["mode"] = "in-place"
            report["overwritten"].append(name)
            say(f"  {name:<10} same size, written into its {sum(c for _, c in extents)} block(s)")
        else:
            # Different length: let debugfs remove and re-create it, which keeps the allocator,
            # the bitmaps and the directory entry consistent, then put the SELinux label back
            # (debugfs does not carry it over, and an unlabelled firmware file is denied to init).
            lab = work / f"label-{name}.bin"
            run([debugfs, "-R", f'ea_get -f "{lab}" {fs_path} security.selinux', str(patched)])
            if lab.read_bytes() not in (label.encode(), label.encode() + b"\0"):
                raise SystemExit(f"{name}: could not read original SELinux label")
            for cmd in (f"rm {fs_path}", f'write "{new}" {fs_path}',
                        f"sif {fs_path} mode 0100644", f"sif {fs_path} uid 0", f"sif {fs_path} gid 0",
                        f'ea_set -f "{lab}" {fs_path} security.selinux'):
                run([debugfs, "-w", "-R", cmd, str(patched)])
            check = work / f"check-{name}.bin"
            run([debugfs, "-R", f'ea_get -f "{check}" {fs_path} security.selinux', str(patched)])
            stat = img.stat(fs_path)
            if check.read_bytes() != lab.read_bytes() or not re.search(r"Type: regular\s+Mode:\s+0644", stat) or \
                    not re.search(r"User:\s+0\s+Group:\s+0\s+", stat):
                raise SystemExit(f"{name}: wrong permissions or SELinux label")
            got_size, got_extents = img.size_and_extents(fs_path)
            if got_size != len(new_bytes):
                raise SystemExit(f"{name}: wrong size")
            entry["mode"] = "rewritten"
            entry["new_inode"] = Image(patched, debugfs).inode(fs_path)
            entry["new_extents"] = got_extents
            report["rewritten"].append(name)
            say(f"  {name:<10} grew to {len(new_bytes):,} B, re-created inode {entry['new_inode']} with label {label}")
        report["files"].append(entry)

    # Round-trip: every file must now hash to the stock value, dumped fresh from the patched image.
    verify = work / "verify"
    verify.mkdir(exist_ok=True)
    for name in VENUS_FILES:
        dst = verify / name
        if dst.exists():
            dst.unlink()
        img.dump(f"{FIRMWARE_DIR}/{name}", dst)
        if sha256_file(dst) != STOCK_SHA256[name]:
            raise SystemExit(f"{name}: the patched image does not return the stock bytes")
    say("patch: every venus file reads back as the stock bytes")
    return report


def diff_runs(a: Path, b: Path, block_size: int) -> tuple[list[tuple[int, int]], int]:
    runs: list[tuple[int, int]] = []
    run_start = None
    run_len = 0
    total = 0
    with open(a, "rb") as fa, open(b, "rb") as fb:
        block = 0
        while True:
            ba = fa.read(block_size)
            bb = fb.read(block_size)
            if not ba and not bb:
                break
            if len(ba) != len(bb):
                raise SystemExit("images differ in length")
            if ba != bb:
                if run_start is None:
                    run_start, run_len = block, 0
                run_len += 1
                total += 1
            elif run_start is not None:
                runs.append((run_start, run_len))
                run_start = None
            block += 1
    if run_start is not None:
        runs.append((run_start, run_len))
    return runs, total


def check_scope(runs: list[tuple[int, int]], sb: Superblock, img: Image, report: dict) -> dict[str, int]:
    """Refuse any diff outside the Venus files, their directory and known ext4 metadata."""
    rewritten = [entry for entry in report["files"] if entry["mode"] == "rewritten"]
    inodes = {entry[key] for entry in rewritten for key in ("inode", "new_inode")}
    allocator, tables = sb.metadata(img.path, inodes)

    def blocks(path: str) -> set[int]:
        _, extents = img.size_and_extents(path)
        return {b for start, count in extents for b in range(start, start + count)}

    data = set()
    for name in VENUS_FILES:
        if BASE_SHA256[name] != STOCK_SHA256[name]:
            data.update(blocks(f"{FIRMWARE_DIR}/{name}"))
    changed = {b for start, count in runs for b in range(start, start + count)}
    directory = blocks(FIRMWARE_DIR)
    unexpected = changed - data - allocator - tables - directory
    if unexpected or not changed:
        raise SystemExit(f"Unexpected patch scope. Unaccounted blocks: {sorted(unexpected)[:5]}")
    return {"venus data": len(changed & data), "inode table": len(changed & tables),
            "allocator": len(changed & allocator), "directory": len(changed & directory)}


def check_filesystem(path: Path) -> None:
    run([find_tool("e2fsck"), "-fn", str(path)])
    say("Patched filesystem passed e2fsck -fn.")


def check_files(serial: str, expected: dict[str, str], tmp: Path) -> None:
    for name, digest in expected.items():
        if device_pull_hash(serial, name, tmp) != digest:
            raise SystemExit(f"Cannot verify {name} on the Mirror.")
    say("All seven on-device Venus files match.")


def verify(serial: str, out: Path, restore: bool) -> int:
    manifest = json.loads((out / "venus-manifest.json").read_text())
    if not manifest.get("deviceTag") or device_tag(serial, manifest["salt"]) != manifest["deviceTag"]:
        raise SystemExit("The manifest does not belong to this Mirror.")
    with tempfile.TemporaryDirectory(prefix="venus-readback-") as tmp:
        expected = manifest["baseSha256" if restore else "patchedSha256"]
        if read_system(serial, Path(tmp) / "readback.raw") != expected:
            raise SystemExit("System read-back differs from the expected image. Keep the backup and investigate.")
        say("Full system read-back matches.")
        check_files(serial, BASE_SHA256 if restore else STOCK_SHA256, Path(tmp))
    if restore:
        return 0
    dmesg = adb(["shell", "dmesg"], serial, check=False)
    if re.search(r"(?:venus|msm_vidc).*?(?:invalid firmware metadata|failed to (?:download|load).*firmware|firmware loading failed)", dmesg, re.I):
        say("The kernel reported a video firmware failure.")
        return 1
    say("The write is verified. Hardware decoding still needs an H.264 playback test.")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    mode = ap.add_mutually_exclusive_group()
    mode.add_argument("--from-device", action="store_true", help="build from a read-only ADB backup")
    mode.add_argument("--no-adb", action="store_true", help="offline rehearsal only")
    mode.add_argument("--verify", action="store_true", help="read back the patched partition over ADB")
    mode.add_argument("--verify-restore", action="store_true", help="read back the restored partition over ADB")
    ap.add_argument("--base", help="Glass Panes system.img for offline rehearsal only")
    stock = ap.add_mutually_exclusive_group()
    stock.add_argument("--stock-dir", help="directory with the seven stock 1.24.0 Venus files")
    stock.add_argument("--stock-zip", help="private stock 1.24.0 backup archive")
    stock.add_argument("--stock-image", help="stock 1.24.0 system.img (raw or sparse)")
    ap.add_argument("--out", help="new or empty build directory, or existing build to verify")
    ap.add_argument("--serial", help="select one authorized ADB device")
    args = ap.parse_args()
    if args.base and (args.from_device or args.verify or args.verify_restore):
        ap.error("--base is only for offline rehearsal")
    offline = args.no_adb or bool(args.base)
    if offline and args.serial:
        ap.error("--serial is only for device operations")
    out = expand(args.out) if args.out else Path(__file__).resolve().parent / "out"
    serial = None if offline else select_mirror(args.serial)
    if args.verify or args.verify_restore:
        return verify(serial, out, args.verify_restore)

    debugfs = find_tool("debugfs")
    find_tool("e2fsck")
    if out.exists() and any(out.iterdir()):
        raise SystemExit("Keep the existing backup. Use --out with a new, empty directory.")
    out.mkdir(mode=0o700, parents=True, exist_ok=True)
    resolve_stock(args, out, debugfs)
    binding = {}
    if serial:
        base = out / "device-system.raw"
        salt = os.urandom(16).hex()
        binding = {"salt": salt, "deviceTag": device_tag(serial, salt)}
        base_hash = read_system(serial, base)
        (out / "backup.sha256").write_text(f"{base_hash}  {base.name}\n")
    else:
        base = resolve_base(args.base or DEFAULT_BASE, out)
        base_hash = sha256_file(base)
    if base.stat().st_size not in (1_288_413_184, MIRROR_SYSTEM_BYTES):
        raise SystemExit("Unexpected Mirror system image size.")
    sb = Superblock(base)
    img = Image(base, debugfs)
    tmp = out / "verify"
    tmp.mkdir()
    hashes = {}
    for name in VENUS_FILES:
        dst = tmp / f"base-{name}"
        img.dump(f"{FIRMWARE_DIR}/{name}", dst)
        hashes[name] = sha256_file(dst)
    if hashes == STOCK_SHA256:
        say("Stock Venus firmware is already installed. No patch generated.")
        return 0
    if hashes != BASE_SHA256:
        raise SystemExit("Unknown or mixed Venus firmware. No patch generated.")
    if serial:
        check_files(serial, BASE_SHA256, tmp)

    report = patch_image(base, out, out / "stock", debugfs)
    patched = out / "patched.raw"
    check_filesystem(patched)
    runs, changed = diff_runs(base, patched, sb.block_size)
    total = base.stat().st_size // sb.block_size
    counts = check_scope(runs, sb, Image(patched, debugfs), report)
    manifest = {
        "partition": "system", "systemBytes": MIRROR_SYSTEM_BYTES, "blockSize": sb.block_size,
        "totalBlocks": total, "changedBlocks": changed, "classes": counts,
        "ranges": [{"block": start, "blocks": count} for start, count in runs],
        "baseSha256": base_hash, "patchedSha256": sha256_file(patched),
        "files": report["files"], **binding,
    }
    for action, image in (("patch", patched), ("restore", base)):
        path = out / f"venus-{action}.sparse"
        size = build_sparse_from_runs(runs, total, sb.block_size, image, path)
        check_sparse(path, image, runs)
        manifest[action] = {"file": path.name, "bytes": size, "sha256": sha256_file(path)}
    if serial:
        with tempfile.TemporaryDirectory(dir=out) as t:
            if read_system(serial, Path(t) / "repeat.raw") != base_hash or device_tag(serial, salt) != binding["deviceTag"]:
                raise SystemExit("The device or system partition changed during backup. Do not flash.")
    (out / "venus-manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    say(f"Checked both payloads against all {changed} changed blocks in {len(runs)} ranges.")
    say(f"Output: {out}")
    if serial:
        say("Keep the backup. Use the manifest and both sparse files together in flash.html.")
    else:
        say("Offline rehearsal only. The flasher requires a new --from-device build.")
    return 0


if __name__ == "__main__":
    sys.exit(main())

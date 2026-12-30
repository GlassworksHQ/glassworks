"""Writes a file only its owner can read, in one step (MIT). Used by ha_snapshot.py and panel_manage.py."""
import os
import shutil
import sys
import tempfile

WINDOWS = os.name == "nt"
# Windows has no 0600 (os.fchmod is new there in Python 3.13 and only sets read-only). A folder from mkdtemp is private
# since Python 3.12.4, a file made in it takes over its access list, and keeps it when it moves.
PRIVATE_FOLDERS = sys.version_info >= (3, 12, 4)


def write_file(dest, data, mode=0o600):
    """Replace `dest` with the bytes `data`. Returns who can read it, for a message: `` (mode 0600)`` or nothing."""
    parent = os.path.dirname(os.path.abspath(dest))
    os.makedirs(parent, exist_ok=True)
    private = mode == 0o600
    folder = tempfile.mkdtemp(dir=parent, prefix=".tmp-") if WINDOWS and private and PRIVATE_FOLDERS else None
    try:
        fd, tmp = tempfile.mkstemp(dir=folder or parent, prefix=".tmp-", suffix=".part")
        try:
            with os.fdopen(fd, "wb") as f:
                if not WINDOWS:
                    os.fchmod(f.fileno(), mode)
                f.write(data)
            os.replace(tmp, dest)
        except BaseException:
            if os.path.exists(tmp):
                os.unlink(tmp)
            raise
    finally:
        if folder:
            shutil.rmtree(folder, ignore_errors=True)
    if not private:
        return ""
    if not WINDOWS:
        return " (mode 0600)"
    if folder:
        return " (only you, administrators and the system can open it)"
    print(f"Warning: {dest} has its folder's permissions. Python 3.12.4 or later can make it private on Windows.", file=sys.stderr)
    return ""

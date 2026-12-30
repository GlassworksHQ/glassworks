"""Writes a file only its owner can read, in one step (MIT). Used by ha_snapshot.py and panel_manage.py."""
import os
import shutil
import tempfile


def write_file(dest, data, mode=0o600):
    """Replace `dest` with the bytes `data`. On Windows, 0600 becomes an access list for the user, admins and the system."""
    parent = os.path.dirname(os.path.abspath(dest))
    os.makedirs(parent, exist_ok=True)
    # Windows has no 0600 (os.fchmod is new there in Python 3.13 and only sets read-only). A folder from mkdtemp is private
    # since Python 3.12.4, a file made in it takes over its access list, and keeps it when it moves. On an older Python
    # the file gets the access list of the folder it's saved in.
    folder = tempfile.mkdtemp(dir=parent, prefix=".tmp-") if os.name == "nt" and mode == 0o600 else None
    try:
        fd, tmp = tempfile.mkstemp(dir=folder or parent, prefix=".tmp-", suffix=".part")
        try:
            with os.fdopen(fd, "wb") as f:
                if os.name != "nt":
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

#!/usr/bin/env python3
"""Whether the installed Glassworks was signed with an APK's key. Kiln's sameSigner (kiln/packages/app-adb), for install.sh.

    adb shell dumpsys package sh.edm.s1kiosk | signing-key.py <package> <apk>      # prints: same | other | unknown

Android checks the version before the key, so a refused older APK says nothing about the key. `dumpsys package` prints the
hash of the installed app's certificate (Java's Arrays.hashCode of its bytes), and the APK names its own in its signature
block (scheme v2 or v3). `unknown`: either doesn't say, or names several. Reads only; verifies nothing, Android does that.
"""
import re
import struct
import sys

SIGNER_BLOCKS = (0x7109871A, 0xF05368C0)
MAGIC = b"APK Sig Block 42"


def parts(data, count=None):
    """The length-prefixed parts of [data], or the first [count]."""
    out, at = [], 0
    while at < len(data) and (count is None or len(out) < count):
        (n,) = struct.unpack_from("<I", data, at)
        if at + 4 + n > len(data):
            raise ValueError("a part runs past its block")
        out.append(data[at + 4:at + 4 + n])
        at += 4 + n
    return out


def certificates(apk):
    """Each signer's own certificate (DER). Empty without a signature block that reads."""
    end = apk.rfind(b"PK\x05\x06")
    if end < 0:
        return []
    (directory,) = struct.unpack_from("<I", apk, end + 16)
    if directory < 32 or apk[directory - 16:directory] != MAGIC:
        return []
    (size,) = struct.unpack_from("<Q", apk, directory - 24)
    at, stop, found = directory - size, directory - 24, []
    while at < stop:
        (length,) = struct.unpack_from("<Q", apk, at)
        after = at + 8 + length
        if after <= at + 8 or after > stop:
            return []
        if struct.unpack_from("<I", apk, at + 8)[0] in SIGNER_BLOCKS:
            for signers in parts(apk[at + 12:after]):
                for signer in parts(signers):
                    signed = parts(signer, 1)[0]
                    found.append(parts(parts(signed, 2)[1], 1)[0])
        at = after
    return found


def java_hash(data):
    h = 1
    for b in data:
        h = (31 * h + (b - 256 if b > 127 else b)) & 0xFFFFFFFF
    return format(h, "x")


def main():
    if len(sys.argv) != 3:
        print("usage: signing-key.py <package> <apk>  (dumpsys package on stdin)", file=sys.stderr)
        return 2
    own = sys.stdin.read().split(f"Package [{sys.argv[1]}]", 2)
    line = re.search(r"^\s*signatures=PackageSignatures\{[^\[\n]*\[([0-9a-f]+)\]", own[1], re.M) if len(own) > 1 else None
    try:
        with open(sys.argv[2], "rb") as f:
            certs = certificates(f.read())
    except (OSError, ValueError, IndexError, struct.error):
        certs = []
    # v2 and v3 name the same one twice
    keys = {java_hash(c) for c in certs}
    if not line or len(keys) != 1:
        print("unknown")
    else:
        print("same" if line[1] in keys else "other")
    return 0


if __name__ == "__main__":
    sys.exit(main())

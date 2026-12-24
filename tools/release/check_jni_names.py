"""Check that R8 kept every Java name native code reaches by name, in the built app (#2483).

The Google Play build is shrunk and obfuscated by R8 and carries the Intercom shard compiled in. Intercom's native
bridge (shards/intercom/native/jni) reaches its Kotlin side only by name: the JNI functions `Java_<class>_<method>`
bind to native methods by their class's and their own names, and `GetMethodID`, `GetFieldID`, their static forms,
`FindClass` and `RegisterNatives` look classes and members up by name at run time. A name R8 renamed or removed breaks
only when that path runs, often only during a call. This reads every such name from the C sources and checks that the
class and member are in the app's dex under that very name.

A member looked up on an object's class (`GetMethodID(env, cls, "onEvent", ...)`) has to be on one of the classes the
sources name: a `Java_...` function's or a `FindClass` one's.

  python3 tools/release/check_jni_names.py <aab or apk> --native-dir shards/intercom/native/jni
"""

import argparse
import re
import struct
import zipfile
from pathlib import Path

JAVA_FN = re.compile(r"\bJava_([A-Za-z0-9_]+)\s*\(")
LOOKUP = re.compile(r"\b(GetMethodID|GetStaticMethodID|GetFieldID|GetStaticFieldID)\s*\(\s*[^,]+,\s*[^,]+,\s*\"([^\"]+)\"")
FIND_CLASS = re.compile(r"\bFindClass\s*\(\s*[^,]+,\s*\"([^\"]+)\"")
NATIVE_METHOD = re.compile(r"\{\s*\"([A-Za-z_$][A-Za-z0-9_$]*)\"\s*,\s*\"\(")


def demangle(mangled):
    """A JNI function's name after `Java_` to (class as a/b/C, method): `_1` is `_`, `_2` `;`, `_3` `[`, `_0xxxx` a char."""
    mangled = mangled.split("__", 1)[0]  # an overload's argument signature, which names no class or method
    out, i = [], 0
    while i < len(mangled):
        c = mangled[i]
        if c != "_":
            out.append(c)
            i += 1
            continue
        nxt = mangled[i + 1] if i + 1 < len(mangled) else ""
        if nxt == "1":
            out.append("_"); i += 2
        elif nxt == "2":
            out.append(";"); i += 2
        elif nxt == "3":
            out.append("["); i += 2
        elif nxt == "0":
            out.append(chr(int(mangled[i + 2:i + 6], 16))); i += 6
        else:
            out.append("/"); i += 1
    path = "".join(out)
    cls, _, method = path.rpartition("/")
    return cls, method


def wanted(native_dir):
    """What the C sources under [native_dir] reach by name: (classes, {class: methods}, members on some JNI class)."""
    classes, methods, members = set(), {}, set()
    sources = sorted(p for p in Path(native_dir).rglob("*") if p.suffix in (".c", ".h", ".cc", ".cpp"))
    for p in sources:
        text = p.read_text(encoding="utf-8", errors="replace")
        for m in JAVA_FN.finditer(text):
            cls, method = demangle(m.group(1))
            classes.add(cls)
            methods.setdefault(cls, set()).add(method)
        found = set(FIND_CLASS.findall(text))
        classes |= found
        for m in LOOKUP.finditer(text):
            members.add(m.group(2))
        if "RegisterNatives" in text:
            members |= set(NATIVE_METHOD.findall(text))
    if not sources:
        raise ValueError(f"no C sources in {native_dir}")
    return classes, methods, members


def uleb128(b, off):
    result = shift = 0
    while True:
        byte = b[off]
        off += 1
        result |= (byte & 0x7F) << shift
        if not byte & 0x80:
            return result, off
        shift += 7


def dex_names(dex):
    """A dex file's classes (a/b/C) and, by class, the names of its methods and fields, as its id tables list them."""
    if dex[:4] != b"dex\n":
        raise ValueError("not a dex file")

    def table(size_at):
        return struct.unpack_from("<II", dex, size_at)

    n_str, off_str = table(0x38)
    n_type, off_type = table(0x40)
    n_field, off_field = table(0x50)
    n_method, off_method = table(0x58)
    n_class, off_class = table(0x60)

    def string(i):
        data, = struct.unpack_from("<I", dex, off_str + 4 * i)
        length, start = uleb128(dex, data)
        return dex[start:dex.index(b"\0", start)].decode("utf-8", errors="replace")

    def type_name(i):
        descriptor, = struct.unpack_from("<I", dex, off_type + 4 * i)
        d = string(descriptor)
        return d[1:-1] if d.startswith("L") and d.endswith(";") else d

    defined = set()
    for i in range(n_class):
        cls_idx, = struct.unpack_from("<I", dex, off_class + 32 * i)
        defined.add(type_name(cls_idx))
    names = {}
    for off, n in ((off_method, n_method), (off_field, n_field)):
        for i in range(n):
            cls_idx, _, name_idx = struct.unpack_from("<HHI", dex, off + 8 * i)
            names.setdefault(type_name(cls_idx), set()).add(string(name_idx))
    return defined, names


def check(archive, native_dir):
    """Checks [archive]'s dex against [native_dir]'s names. Raises ValueError naming each that's missing."""
    classes, methods, members = wanted(native_dir)
    defined, names = set(), {}
    with zipfile.ZipFile(archive) as z:
        dexes = [n for n in z.namelist() if n.endswith(".dex")]
        if not dexes:
            raise ValueError("no DEX files in the package")
        for n in dexes:
            d, ns = dex_names(z.read(n))
            defined |= d
            for c, s in ns.items():
                names.setdefault(c, set()).update(s)
    missing = [f"class {c}" for c in sorted(classes) if c not in defined]
    for cls, ms in sorted(methods.items()):
        missing += [f"{cls}.{m}" for m in sorted(ms) if m not in names.get(cls, set())]
    for m in sorted(members):
        if not any(m in names.get(c, set()) for c in classes):
            missing.append(f"{m} on {' or '.join(sorted(classes))}")
    if missing:
        raise ValueError("native code reaches these by name, and the dex lacks them (renamed or removed by R8?): "
                         + "; ".join(missing))
    return classes, methods, members


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("archive")
    parser.add_argument("--native-dir", required=True)
    args = parser.parse_args()
    try:
        classes, methods, members = check(args.archive, args.native_dir)
        print(f"ok: {len(classes)} classes, {sum(len(m) for m in methods.values())} native methods and "
              f"{len(members)} looked-up members kept by name")
    except (OSError, ValueError, zipfile.BadZipFile, struct.error) as error:
        raise SystemExit(f"::error::{args.archive}: {error}") from error

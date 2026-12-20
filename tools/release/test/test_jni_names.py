"""R8 must keep every Java name the Intercom shard's native code reaches by name (#2483)."""

import io
from pathlib import Path
import struct
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_jni_names as c

C_SOURCE = r'''
JNIEXPORT jint JNICALL
Java_dev_glassworks_shard_intercom_NativeBaresip_nativeStart(JNIEnv *env, jobject self, jstring config)
{
	jclass cls = (*env)->GetObjectClass(env, self);
	on_event = (*env)->GetMethodID(env, cls, "onEvent", "(I)V");
	proof = (*env)->GetFieldID(env, cls, "proof", "I");
}
JNIEXPORT void JNICALL Java_dev_glassworks_shard_intercom_NativeBaresip_nativeStop(JNIEnv *env, jobject self) {}
'''


def dex(classes, members):
    """A dex with just what the check reads: strings, types, class defs, and a method id per (class, name)."""
    strings = sorted({f"L{c};" for c in classes} | {f"L{c};" for c, _ in members} | {n for _, n in members} | {"V"})
    types = sorted({s for s in strings if s.startswith("L") or s == "V"})
    head = 0x70
    off_str = head
    off_type = off_str + 4 * len(strings)
    off_method = off_type + 4 * len(types)
    off_class = off_method + 8 * len(members)
    off_data = off_class + 32 * len(classes)
    data, offsets = b"", []
    for s in strings:
        offsets.append(off_data + len(data))
        raw = s.encode()
        data += bytes([len(raw)]) + raw + b"\0"
    out = bytearray(off_data + len(data))
    out[0:8] = b"dex\n035\0"
    struct.pack_into("<II", out, 0x38, len(strings), off_str)
    struct.pack_into("<II", out, 0x40, len(types), off_type)
    struct.pack_into("<II", out, 0x50, 0, 0)
    struct.pack_into("<II", out, 0x58, len(members), off_method)
    struct.pack_into("<II", out, 0x60, len(classes), off_class)
    for i, o in enumerate(offsets):
        struct.pack_into("<I", out, off_str + 4 * i, o)
    for i, t in enumerate(types):
        struct.pack_into("<I", out, off_type + 4 * i, strings.index(t))
    for i, (cls, name) in enumerate(members):
        struct.pack_into("<HHI", out, off_method + 8 * i, types.index(f"L{cls};"), 0, strings.index(name))
    for i, cls in enumerate(classes):
        struct.pack_into("<I", out, off_class + 32 * i, types.index(f"L{cls};"))
    out[off_data:] = data
    return bytes(out)


def bundle(*dexes):
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w") as z:
        for i, d in enumerate(dexes):
            z.writestr(f"base/dex/classes{i + 1 if i else ''}.dex", d)
    return out


NB = "dev/glassworks/shard/intercom/NativeBaresip"
KEPT = [(NB, "nativeStart"), (NB, "nativeStop"), (NB, "onEvent"), (NB, "proof")]


class JniNames(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        (Path(self.dir.name) / "intercom.c").write_text(C_SOURCE, encoding="utf-8")

    def tearDown(self):
        self.dir.cleanup()

    def test_demangles_jni_names(self):
        self.assertEqual((NB, "nativeStart"), c.demangle("dev_glassworks_shard_intercom_NativeBaresip_nativeStart"))
        self.assertEqual(("a/B_c", "d_e"), c.demangle("a_B_1c_d_1e"))
        self.assertEqual(("a/B", "f"), c.demangle("a_B_f__Ljava_lang_String_2"))

    def test_reads_what_the_sources_reach_by_name(self):
        classes, methods, members = c.wanted(self.dir.name)
        self.assertEqual({NB}, classes)
        self.assertEqual({"nativeStart", "nativeStop"}, methods[NB])
        self.assertEqual({"onEvent", "proof"}, members)

    def test_every_name_kept_passes_even_across_dex_files(self):
        c.check(bundle(dex([NB], KEPT[:2]), dex([], KEPT[2:])), self.dir.name)

    def test_a_renamed_or_removed_method_fails(self):
        renamed = [(NB, "nativeStart"), (NB, "nativeStop"), (NB, "a"), (NB, "proof")]
        with self.assertRaisesRegex(ValueError, f"onEvent on {NB}"):
            c.check(bundle(dex([NB], renamed)), self.dir.name)
        with self.assertRaisesRegex(ValueError, f"{NB}.nativeStop"):
            c.check(bundle(dex([NB], [m for m in KEPT if m[1] != "nativeStop"])), self.dir.name)

    def test_a_renamed_class_fails(self):
        other = "dev/glassworks/shard/intercom/a"
        with self.assertRaisesRegex(ValueError, f"class {NB}"):
            c.check(bundle(dex([other], [(other, n) for _, n in KEPT])), self.dir.name)

    def test_find_class_and_register_natives_names_count(self):
        (Path(self.dir.name) / "more.c").write_text(
            'jclass k = (*env)->FindClass(env, "dev/glassworks/Other");\n'
            'static JNINativeMethod m[] = {{"bound", "()V", (void *)f}};\n(*env)->RegisterNatives(env, k, m, 1);\n',
            encoding="utf-8")
        with self.assertRaisesRegex(ValueError, "class dev/glassworks/Other.*bound on"):
            c.check(bundle(dex([NB], KEPT)), self.dir.name)
        c.check(bundle(dex([NB, "dev/glassworks/Other"], KEPT + [("dev/glassworks/Other", "bound")])), self.dir.name)

    def test_no_dex_or_no_sources_never_passes(self):
        with self.assertRaisesRegex(ValueError, "no DEX"):
            c.check(bundle(), self.dir.name)
        with tempfile.TemporaryDirectory() as empty, self.assertRaisesRegex(ValueError, "no C sources"):
            c.check(bundle(dex([NB], KEPT)), empty)


if __name__ == "__main__":
    unittest.main()

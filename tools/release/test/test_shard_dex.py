"""The Play bundle and GitHub release APK must differ in what code they ship."""

import io
from pathlib import Path
import sys
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from check_shard_dex import check


def package(**files):
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, data in files.items():
            archive.writestr(name, data)
    return out


class ShardDex(unittest.TestCase):
    def test_play_fails_even_in_a_second_dex_or_another_module(self):
        for loader in (b"Ldalvik/system/DexClassLoader;", b"Ldalvik/system/InMemoryDexClassLoader;",
                       b"dalvik.system.PathClassLoader", b"ShardParentLoader", b"Ldev/glassworks/shards/ShardHost;",
                       b"Ldev/glassworks/shard/Shard;", b"dev.glassworks.shard.format.ShardPackage"):
            for name in ("base/dex/classes2.dex", "feature/dex/classes.dex"):
                with self.subTest(loader=loader, name=name), self.assertRaisesRegex(ValueError, "Play contains"):
                    check(package(**{"base/dex/classes.dex": b"ok", name: loader}), play=True)

    def test_play_fails_on_a_shard_class_r8_renamed_in_its_package(self):
        # The Play build is shrunk and obfuscated by R8 (#2287): a stray shard class keeps its package only because of
        # the app's -keeppackagenames rule, and its name is a letter. The package alone must fail it.
        for name in (b"Ldev/glassworks/shards/a;", b"Ldev/glassworks/shard/b;", b"Ldev/glassworks/shards/a$b;"):
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, "Play contains"):
                check(package(**{"base/dex/classes.dex": b"ok" + name}), play=True)

    def test_play_checks_code_not_resource_text(self):
        check(package(**{"base/dex/classes.dex": b"Ldalvik/system/BaseDexClassLoader;",
                         "assets/words.json": b"dev.glassworks.shards."}), play=True)

    def test_github_must_contain_the_host_not_just_the_sdk(self):
        with self.assertRaisesRegex(ValueError, "missing ShardHost"):
            check(package(**{"classes.dex": b"Ldev/glassworks/shard/Shard;"}), play=False)
        check(package(**{"classes.dex": b"ok", "classes2.dex": b"Ldev/glassworks/shards/ShardHost;"}), play=False)

    def test_missing_dex_never_passes(self):
        for play in (False, True):
            with self.assertRaisesRegex(ValueError, "no DEX"):
                check(package(), play=play)

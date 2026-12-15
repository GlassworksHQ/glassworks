"""The Play bundle and GitHub release APK must differ in what code they ship (#2286, #2483)."""

import io
from pathlib import Path
import sys
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from check_shard_dex import check

BUILT_IN = b"Ldev/glassworks/shards/BuiltInShards;"


def package(**files):
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as archive:
        for name, data in files.items():
            archive.writestr(name, data)
    return out


class ShardDex(unittest.TestCase):
    def test_play_fails_on_any_loader_even_in_a_second_dex_or_another_module(self):
        for loader in (b"Ldalvik/system/DexClassLoader;", b"Ldalvik/system/InMemoryDexClassLoader;",
                       b"dalvik.system.PathClassLoader", b"Ldev/glassworks/shards/ShardParentLoader;",
                       b"Ldev/glassworks/shards/ShardLoader;", b"Ldev/glassworks/shards/ShardStore;",
                       b"Ldev/glassworks/shards/ShardStore$Staged;", b"dev.glassworks.shards.ShardLinks"):
            for name in ("base/dex/classes2.dex", "feature/dex/classes.dex"):
                with self.subTest(loader=loader, name=name), self.assertRaisesRegex(ValueError, "Play contains"):
                    check(package(**{"base/dex/classes.dex": BUILT_IN, name: loader}), play=True)

    def test_play_may_carry_the_sdk_the_host_and_the_built_in_shards(self):
        # #2483: the official shards run compiled in, against the SDK, in the host. None of that loads code.
        check(package(**{"base/dex/classes.dex": BUILT_IN + b"Ldev/glassworks/shard/Shard;Ldev/glassworks/shards/ShardPane;"
                         b"Ldev/glassworks/shards/ShardSentinel;Ldev/glassworks/shard/photos/PhotosShard;"
                         b"Ldev/glassworks/shard/format/ShardManifest;Ldalvik/system/BaseDexClassLoader;"}), play=True)

    def test_play_must_carry_the_built_in_shards(self):
        with self.assertRaisesRegex(ValueError, "missing BuiltInShards"):
            check(package(**{"base/dex/classes.dex": b"Ldev/glassworks/shard/Shard;"}), play=True)
        check(package(**{"base/dex/classes.dex": b"ok", "base/dex/classes2.dex": BUILT_IN}), play=True)

    def test_a_name_that_only_starts_like_a_forbidden_one_passes(self):
        check(package(**{"base/dex/classes.dex": BUILT_IN + b"Ldev/glassworks/shards/ShardStoreless;"
                         b"Ldev/glassworks/other/ShardLoader;"}), play=True)

    def test_play_checks_code_not_resource_text(self):
        check(package(**{"base/dex/classes.dex": BUILT_IN, "assets/words.json": b"dalvik.system.DexClassLoader"}), play=True)

    def test_github_must_contain_the_host_not_just_the_sdk(self):
        with self.assertRaisesRegex(ValueError, "missing ShardHost"):
            check(package(**{"classes.dex": b"Ldev/glassworks/shard/Shard;"}), play=False)
        check(package(**{"classes.dex": b"ok", "classes2.dex": b"Ldev/glassworks/shards/ShardHost;"}), play=False)

    def test_missing_dex_never_passes(self):
        for play in (False, True):
            with self.assertRaisesRegex(ValueError, "no DEX"):
                check(package(), play=play)


if __name__ == "__main__":
    unittest.main()

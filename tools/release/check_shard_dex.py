"""Check the distribution boundary in the actual DEX files, across all modules and ABIs (#2286, #2483).

Google Play's Device and Network Abuse policy says an app from Play may not run code it didn't get from Play: no
dex, JAR or .so downloaded from anywhere else. A shard package is exactly that, so the Play build never loads one
(#2286). Since #2483 it runs the official shards compiled into it instead, which arrive with each Play update: their
code, the shard SDK they're written against and the host that runs them are in the Play dex, and that's allowed. What
must never be there is a way to load code: a class loader of Android's that loads dex or jars from a path, or the
GitHub builds' loader, package store and link fetcher. This checks the built bundle, not the source:

- The Play dex has none of DexClassLoader, InMemoryDexClassLoader, PathClassLoader, ShardParentLoader, ShardLoader,
  ShardStore or ShardLinks. Android's loaders are framework classes, which R8 never renames; the Play build's R8 rules
  keep the names of dev.glassworks.shards' classes (frames/generic-android/android/proguard-rules.pro), so one of the
  GitHub builds' classes is still found by name if it ever comes in.
- The Play dex has BuiltInShards, the official shards compiled in.
- A GitHub release APK has ShardHost, the host with the loader.
"""

import argparse
import re
import zipfile

# DEX descriptors and dotted names (e.g. reflection). Match whole names so dalvik.system.BaseDexClassLoader, the
# superclass, isn't taken for DexClassLoader, and ShardLoaderTest-like names in another package don't count.
FORBIDDEN = re.compile(
    rb"(?<![A-Za-z0-9_])(?:InMemoryDexClassLoader|DexClassLoader|PathClassLoader)\b|"
    rb"dev[./]glassworks[./]shards[./](?:ShardParentLoader|ShardLoader|ShardStore|ShardLinks|HostedCatalog|CommunityCatalogs|ShardIndex)(?![A-Za-z0-9_])|"
    rb"dev[./]glassworks[./]manage[./]ManageMarketplace(?![A-Za-z0-9_])"
)
BUILT_IN = re.compile(rb"dev[./]glassworks[./]shards[./]BuiltInShards(?![A-Za-z0-9_])")
HOST = b"Ldev/glassworks/shards/ShardHost;"


def check(archive, *, play):
    seen = False
    found = False
    with zipfile.ZipFile(archive) as package:
        for entry in package.infolist():
            if not entry.filename.endswith(".dex"):
                continue
            seen = True
            dex = package.read(entry)
            if play:
                match = FORBIDDEN.search(dex)
                if match:
                    raise ValueError(f"{entry.filename} in Play contains {match[0].decode()}")
                found = found or bool(BUILT_IN.search(dex))
            elif HOST in dex:
                found = True
    if not seen:
        raise ValueError("no DEX files in the package")
    if play and not found:
        raise ValueError("the Play bundle is missing BuiltInShards, the official shards compiled in")
    if not play and not found:
        raise ValueError("GitHub release APK is missing ShardHost")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("aab")
    parser.add_argument("--github-apk")
    args = parser.parse_args()
    try:
        check(args.aab, play=True)
        if args.github_apk:
            check(args.github_apk, play=False)
    except (OSError, ValueError, zipfile.BadZipFile) as error:
        raise SystemExit(f"::error::{error}") from error

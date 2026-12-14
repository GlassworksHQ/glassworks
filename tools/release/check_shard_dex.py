"""Check the distribution boundary in the actual DEX files, across all modules and ABIs (#2286)."""

import argparse
import re
import zipfile

# DEX descriptors and dotted names (e.g. reflection). Match whole loader names so
# dalvik.system.BaseDexClassLoader, the superclass, is not mistaken for DexClassLoader.
FORBIDDEN = re.compile(
    rb"dev[./]glassworks[./]shards?[./]|ShardParentLoader|"
    rb"(?<![A-Za-z0-9_])(?:InMemoryDexClassLoader|DexClassLoader|PathClassLoader)\b"
)
HOST = b"Ldev/glassworks/shards/ShardHost;"


def check(archive, *, play):
    seen = False
    host = False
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
            elif HOST in dex:
                host = True
    if not seen:
        raise ValueError("no DEX files in the package")
    if not play and not host:
        raise ValueError("GitHub release APK is missing ShardHost")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("aab")
    parser.add_argument("--github-apk")
    args = parser.parse_args()
    try:
        check(args.aab, play=True)
        if args.github_apk:
            check(args.github_apk, play=False)
    except (OSError, ValueError, zipfile.BadZipFile) as error:
        raise SystemExit(f"::error::{error}") from error

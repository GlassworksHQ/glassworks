"""Check the official shard catalog, shards/catalog.json (#2483), against the repo and, for a release, the signed assets.

The catalog ships inside the app: every official shard the panel can install from Manage or its Shards page, each
with the SHA-256 of its signed .gwp on the shard's GitHub release. The panel downloads that .gwp and refuses any
other bytes, then runs the usual signature check, so the catalog and the release must agree before an app is built.

  python3 tools/release/check_shard_catalog.py            # offline, in PR CI: the format and the repo
  python3 tools/release/check_shard_catalog.py --release  # also each released .gwp, and what's "latest"

Offline, each entry must name a shard folder whose Gradle `shard { }` block has the same id and publisher, be signed
(by its `key`) with one of Glassworks' keys in OfficialShards.KEYS, and, once released, point at
`shards/<id>/v<version>/<id>-<version>.gwp` on this repo's releases. A released entry keeps its version and pin while
the shard's code moves ahead to its next release, never behind; `uses` is compared when the versions match. An entry
never released is the shard's own version.

With --release, each released entry's .gwp is downloaded: its size and SHA-256 must be the catalog's, its manifest
must say what the entry says, and its SIGNATURE must name the entry's key. A shard release must never be the repo's
"latest" release: apps up to 0.4.3 read releases/latest for their own update (docs/releasing.md, "3e").
"""

import argparse
import hashlib
import io
import json
import os
import re
import sys
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
CATALOG = "shards/catalog.json"
OFFICIAL = "core/src/withShards/java/dev/glassworks/shards/OfficialShards.kt"
REPO = "GlassworksHQ/glassworks"

FORMAT = 1
FIELDS = ["id", "name", "description", "version", "publisher", "apiVersion", "minSdk", "abis", "uses",
          "requires", "key", "license", "source", "gwp"]
GWP_FIELDS = ["url", "sha256", "size"]
# As ShardManifest: what a shard may use and run on, and what a panel can need of the hardware.
USES = {"network", "microphone", "speaker", "camera"}
ABIS = {"armeabi-v7a", "arm64-v8a", "x86", "x86_64"}
REQUIRES = {"microphone", "speaker", "camera"}
# ShardPackage.MAX_ZIP: MAX_TOTAL (96 MiB) and 8 MiB of zip overhead.
MAX_ZIP = 104 * 1024 * 1024
# Match ShardIndex.kt panel caps so CI catches entries that panels would silently drop.
MAX_OFFICIAL = 32
MAX_TOTAL = 200
MAX_TEXT = {"name": 80, "description": 300, "publisher": 80, "license": 80}
# The manifest fields an entry repeats, which a released .gwp's manifest.json must match.
MANIFEST_FIELDS = ["id", "name", "version", "publisher", "apiVersion", "minSdk", "abis", "uses"]
# Tags no release that panels or Kiln read may have: an official shard's, and a throwaway test one's.
SHARD_TAGS = ("shards/", "shards-test/")

ID = re.compile(r"^[a-z][a-z0-9]{1,31}$")
SEMVER = re.compile(r"^(0|[1-9][0-9]{0,3})\.(0|[1-9][0-9]{0,3})\.(0|[1-9][0-9]{0,3})$")
SHA256 = re.compile(r"^[0-9a-f]{64}$")
KEY = re.compile(r'key\(\s*ed25519\s*=\s*"([0-9a-f]{64})",\s*slhDsa\s*=\s*"([0-9a-f]{64})",?\s*\)')


def fingerprint(ed25519_hex, slh_dsa_hex):
    """ShardKey.fingerprint: the first 16 bytes of SHA-256 over both public halves, in groups of four hex digits."""
    digest = hashlib.sha256(bytes.fromhex(ed25519_hex) + bytes.fromhex(slh_dsa_hex)).hexdigest()[:32]
    return " ".join(digest[i:i + 4] for i in range(0, 32, 4))


def official_keys(root):
    """Glassworks' shard keys, as OfficialShards.KEYS writes them: fingerprint -> 'ed25519 slh-dsa' hex."""
    text = (root / OFFICIAL).read_text(encoding="utf-8")
    keys = {fingerprint(ed, slh): f"{ed} {slh}" for ed, slh in KEY.findall(text)}
    if not keys:
        raise ValueError(f"{OFFICIAL} lists no keys")
    return keys


def semver(v):
    return tuple(int(x) for x in v.split("."))


def release_tag(entry):
    return f"shards/{entry['id']}/v{entry['version']}"


def release_url(entry):
    return f"https://github.com/{REPO}/releases/download/{release_tag(entry)}/{entry['id']}-{entry['version']}.gwp"


def gradle_shard(root, shard_id):
    """The `shard { }` block of shards/<id>/build.gradle.kts: id, version, publisher and uses, as written there."""
    path = root / "shards" / shard_id / "build.gradle.kts"
    if not path.is_file():
        raise ValueError(f"{shard_id}: no shards/{shard_id}/build.gradle.kts")
    text = path.read_text(encoding="utf-8")
    block = re.search(r"^shard \{\n(.*?)^\}", text, re.S | re.M)
    if not block:
        raise ValueError(f"{shard_id}: shards/{shard_id}/build.gradle.kts has no shard {{ }} block")
    body = block[1]

    def value(name):
        m = re.search(rf"^\s*{name} = (.+)$", body, re.M)
        if not m:
            raise ValueError(f"{shard_id}: its shard {{ }} block sets no {name}")
        raw = m[1].strip()
        if raw.startswith('"'):
            return raw.strip('"')
        # A val named in the build script, such as intercom's `version = shardVersion`.
        val = re.search(rf'^val {re.escape(raw)} = "([^"]*)"$', text, re.M)
        if not val:
            raise ValueError(f"{shard_id}: can't read {name} = {raw}")
        return val[1]

    uses = re.search(r"^\s*uses = listOf\(([^)]*)\)$", body, re.M)
    return {
        "id": value("id"),
        "version": value("version"),
        "publisher": value("publisher"),
        "uses": re.findall(r'"([^"]+)"', uses[1]) if uses else [],
    }


def check_entry(entry, root, keys):
    """One entry's own fields and what the repo says of its shard. Raises ValueError."""
    if not isinstance(entry, dict):
        raise ValueError("an entry isn't a JSON object")
    sid = entry.get("id")
    where = sid if isinstance(sid, str) else "an entry"
    unknown = [k for k in entry if k not in FIELDS]
    missing = [k for k in FIELDS if k not in entry]
    if unknown:
        raise ValueError(f"{where}: unknown field {unknown[0]!r}")
    if missing:
        raise ValueError(f"{where}: no {missing[0]!r}")
    if not isinstance(sid, str) or not ID.match(sid):
        raise ValueError(f"{where}: id must be 2 to 32 lowercase letters and digits, starting with a letter")
    for k in ("name", "description", "publisher", "license", "key", "source"):
        if not isinstance(entry[k], str) or not entry[k].strip():
            raise ValueError(f"{sid}: {k} must be a string")
        limit = MAX_TEXT.get(k)
        # Count UTF-16 code units to match Kotlin/Android String.length in ShardIndex.kt.
        if limit is not None and len(entry[k].strip().encode("utf-16-le")) // 2 > limit:
            raise ValueError(f"{sid}: {k} must be at most {limit} UTF-16 code units")
    if not isinstance(entry["version"], str) or not SEMVER.match(entry["version"]):
        raise ValueError(f"{sid}: version must be MAJOR.MINOR.PATCH")
    for k in ("apiVersion", "minSdk"):
        if not isinstance(entry[k], int) or isinstance(entry[k], bool) or entry[k] < 1:
            raise ValueError(f"{sid}: {k} must be a whole number")
    for k, allowed in (("abis", ABIS), ("uses", USES), ("requires", REQUIRES)):
        v = entry[k]
        if not isinstance(v, list) or any(x not in allowed for x in v) or len(set(v)) != len(v):
            raise ValueError(f"{sid}: {k} must list, once each, only {', '.join(sorted(allowed))}")
    if entry["abis"] != sorted(entry["abis"]):
        raise ValueError(f"{sid}: abis must be sorted, as a package's manifest lists them")
    if not set(entry["requires"]) <= set(entry["uses"]):
        raise ValueError(f"{sid}: requires names hardware it doesn't use")
    if not entry["source"].startswith(f"https://github.com/{REPO}/tree/main/shards/{sid}"):
        raise ValueError(f"{sid}: source must be its folder on GitHub")
    if entry["key"] not in keys:
        raise ValueError(f"{sid}: key {entry['key']} isn't one of OfficialShards.KEYS")

    gradle = gradle_shard(root, sid)
    where = f"shards/{sid}/build.gradle.kts"
    for k in ("id", "publisher"):
        if gradle[k] != entry[k]:
            raise ValueError(f"{sid}: {k} is {entry[k]!r} here but {gradle[k]!r} in {where}")
    # A released entry keeps its version and pin until the pin PR moves both (docs/releasing.md, 3e): the shard's code
    # may be ahead of it, with a release pending, never behind. What can change between versions is compared only when
    # they're the same; --release checks a pinned entry against its own package.
    gwp = entry["gwp"]
    if not isinstance(gradle["version"], str) or not SEMVER.match(gradle["version"]):
        raise ValueError(f"{sid}: {where} has version {gradle['version']!r}, not MAJOR.MINOR.PATCH")
    ahead = semver(gradle["version"]) > semver(entry["version"])
    if gwp is None and ahead:
        raise ValueError(f"{sid}: version is {entry['version']!r} here but {gradle['version']!r} in {where}, and it was "
                         "never released: an unreleased entry is the shard's own version")
    if semver(entry["version"]) > semver(gradle["version"]):
        raise ValueError(f"{sid}: version is {entry['version']!r} here, newer than {where}'s {gradle['version']!r}")
    if not ahead and gradle["uses"] != entry["uses"]:
        raise ValueError(f"{sid}: uses is {entry['uses']!r} here but {gradle['uses']!r} in {where}")

    if gwp is None:
        return
    if not isinstance(gwp, dict) or sorted(gwp) != sorted(GWP_FIELDS):
        raise ValueError(f"{sid}: gwp must be null or {{url, sha256, size}}")
    if gwp["url"] != release_url(entry):
        raise ValueError(f"{sid}: gwp.url must be {release_url(entry)}")
    if not isinstance(gwp["sha256"], str) or not SHA256.match(gwp["sha256"]):
        raise ValueError(f"{sid}: gwp.sha256 must be 64 lowercase hex digits")
    if not isinstance(gwp["size"], int) or isinstance(gwp["size"], bool) or not 0 < gwp["size"] <= MAX_ZIP:
        raise ValueError(f"{sid}: gwp.size must be 1 to {MAX_ZIP} bytes")


def check_catalog(catalog, root, keys):
    """The whole catalog, offline. Returns its entries. Raises ValueError."""
    if not isinstance(catalog, dict) or sorted(catalog) != ["format", "shards"]:
        raise ValueError("the catalog must be {format, shards}")
    if not isinstance(catalog["format"], int) or isinstance(catalog["format"], bool) or catalog["format"] != FORMAT:
        raise ValueError(f"format {catalog['format']}, but this check reads format {FORMAT}")
    entries = catalog["shards"]
    if not isinstance(entries, list) or not entries:
        raise ValueError("shards must be a list with at least one entry")
    if len(entries) > MAX_OFFICIAL:
        raise ValueError(f"at most {MAX_OFFICIAL} official shards are allowed (found {len(entries)})")
    for entry in entries:
        check_entry(entry, root, keys)
    ids = [e["id"] for e in entries]
    if len(set(ids)) != len(ids):
        raise ValueError("an id is listed twice")
    return entries


def check_released(entry, data, keys):
    """A downloaded .gwp ([data]) against its entry. Raises ValueError."""
    sid, gwp = entry["id"], entry["gwp"]
    if len(data) != gwp["size"]:
        raise ValueError(f"{sid}: the release's .gwp is {len(data)} bytes, the catalog says {gwp['size']}")
    digest = hashlib.sha256(data).hexdigest()
    if digest != gwp["sha256"]:
        raise ValueError(f"{sid}: the release's .gwp has SHA-256 {digest}, the catalog says {gwp['sha256']}")
    try:
        with zipfile.ZipFile(io.BytesIO(data)) as z:
            manifest = json.loads(z.read("manifest.json"))
            signature = z.read("SIGNATURE").decode("utf-8")
    except (KeyError, zipfile.BadZipFile, ValueError) as e:
        raise ValueError(f"{sid}: the release's .gwp doesn't read: {e}") from e
    for k in MANIFEST_FIELDS:
        if manifest.get(k) != entry[k]:
            raise ValueError(f"{sid}: its manifest's {k} is {manifest.get(k)!r}, the catalog says {entry[k]!r}")
    key = next((line[4:] for line in signature.splitlines() if line.startswith("key ")), None)
    if key is None or key != keys.get(entry["key"]):
        raise ValueError(f"{sid}: the release's .gwp isn't signed with key {entry['key']}")


def fetch(url, limit):
    """GET [url] over HTTPS, following redirects; at most [limit] bytes."""
    req = urllib.request.Request(url, headers={"User-Agent": "glassworks-release-check"})
    token = os.environ.get("GH_TOKEN") or os.environ.get("GITHUB_TOKEN")
    if token and url.startswith("https://api.github.com/"):
        req.add_header("Authorization", f"Bearer {token}")
        req.add_header("Accept", "application/vnd.github+json")
    with urllib.request.urlopen(req, timeout=60) as r:  # nosec: fixed https URLs from the catalog and GitHub's API
        if not r.geturl().startswith("https://"):
            raise ValueError(f"{url} redirected off HTTPS")
        data = r.read(limit + 1)
    if len(data) > limit:
        raise ValueError(f"{url} is larger than {limit} bytes")
    return data


def check_latest(get=fetch):
    """The repo's "latest" release must not be a shard's. Raises ValueError."""
    latest = json.loads(get(f"https://api.github.com/repos/{REPO}/releases/latest", 1024 * 1024))
    tag = latest.get("tag_name", "")
    if tag.startswith(SHARD_TAGS):
        raise ValueError(f"the repo's latest release is {tag}, a shard's: apps up to 0.4.3 would read it as their own "
                         "update. Mark the app's release latest again (docs/releasing.md, 3e)")


def main(argv=None, root=ROOT, get=fetch):
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--release", action="store_true", help="also download and check each released .gwp")
    args = parser.parse_args(argv)
    try:
        keys = official_keys(root)
        entries = check_catalog(json.loads((root / CATALOG).read_text(encoding="utf-8")), root, keys)
        if args.release:
            check_latest(get)
            for e in entries:
                if e["gwp"] is None:
                    print(f"::warning::{e['id']} {e['version']} has no release yet: GitHub builds won't offer it")
                    continue
                check_released(e, get(e["gwp"]["url"], MAX_ZIP), keys)
                print(f"ok: {e['id']} {e['version']}, {e['gwp']['sha256']}")
    except (OSError, ValueError) as error:
        print(f"::error::{CATALOG}: {error}", file=sys.stderr)
        return 1
    print(f"ok: {CATALOG}, {len(entries)} shards")
    return 0


if __name__ == "__main__":
    sys.exit(main())

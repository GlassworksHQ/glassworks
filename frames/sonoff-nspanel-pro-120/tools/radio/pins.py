"""Check the five NSPanel frame inputs, downloading them first for signing."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess

LOCK = Path(__file__).resolve().parents[4] / "kiln/assets.lock.json"
PREFIX = "https://github.com/GlassworksHQ/glassworks/releases/download/blobs/nspanel-radio/"
FILES = ("radio-tool", "otbr-agent", "ot-ctl", "rcp.gbl", "router.gbl")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fetch", action="store_true")
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    assets = json.loads(LOCK.read_text())["assets"]
    if args.fetch:
        args.directory.mkdir(parents=True, exist_ok=True)
    for filename in FILES:
        name = "ns-" + filename.removesuffix(".gbl")
        matches = [a for a in assets if a["name"] == name]
        if len(matches) != 1:
            raise SystemExit(f"Expected one pin for {name}, found {len(matches)}")
        asset = matches[0]
        url = asset["url"]
        if not url.startswith(PREFIX) or not url.endswith("/" + filename):
            raise SystemExit(f"Unexpected release URL for {name}")
        path = args.directory / filename
        if args.fetch:
            subprocess.run(["curl", "-fsSL", "--retry", "3", "-o", path, url], check=True)
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        if digest != asset["sha256"]:
            raise SystemExit(f"{filename}: SHA-256 mismatch, got {digest}, expected {asset['sha256']}")
        print(f"{digest}  {filename}")


if __name__ == "__main__":
    main()

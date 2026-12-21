"""Check or fetch the SONOFF NSPanel Pro (Gen 2) radio files pinned in kiln/assets.lock.json."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess  # nosec B404

LOCK = Path(__file__).resolve().parents[4] / "kiln/assets.lock.json"
GEN2_PREFIX = "https://github.com/GlassworksHQ/glassworks/releases/download/blobs/nspanel-gen2-radio/"
SHARED_PREFIX = "https://github.com/GlassworksHQ/glassworks/releases/download/blobs/nspanel-radio/"
# (lock_name, output_filename, expected_url_prefix)
FILES = (
    ("ns-radio-tool", "radio-tool", SHARED_PREFIX),
    ("ns-otbr-agent", "otbr-agent", SHARED_PREFIX),
    ("ns-ot-ctl", "ot-ctl", SHARED_PREFIX),
    ("gen2-ncp", "ncp.gbl", GEN2_PREFIX),
    ("gen2-rcp", "rcp.gbl", GEN2_PREFIX),
    ("gen2-router", "router.gbl", GEN2_PREFIX),
)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fetch", action="store_true")
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    assets = json.loads(LOCK.read_text())["assets"]
    if args.fetch:
        args.directory.mkdir(parents=True, exist_ok=True)
    for name, filename, prefix in FILES:
        matches = [a for a in assets if a["name"] == name]
        if len(matches) != 1:
            raise SystemExit(f"Expected one pin for {name}, found {len(matches)}")
        asset = matches[0]
        url = asset["url"]
        if not url.startswith(prefix) or not url.endswith("/" + filename):
            raise SystemExit(f"Unexpected release URL for {name}: {url}")
        path = args.directory / filename
        if args.fetch:
            # Fixed curl invocation with URL already validated against our GitHub Releases prefix above.
            # nosemgrep: python.lang.security.audit.dangerous-subprocess-use-audit.dangerous-subprocess-use-audit
            subprocess.run(["curl", "-fsSL", "--retry", "3", "-o", path, url], check=True)  # nosec B603 B607
            if not filename.endswith(".gbl"):
                path.chmod(0o755)
        digest = hashlib.sha256(path.read_bytes()).hexdigest()
        if digest != asset["sha256"]:
            raise SystemExit(f"{filename}: SHA-256 mismatch, got {digest}, expected {asset['sha256']}")
        print(f"{digest}  {filename}")


if __name__ == "__main__":
    main()

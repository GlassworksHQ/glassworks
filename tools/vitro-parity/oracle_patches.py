"""Case-scoped fixes to the pinned frontend, served from memory by the parity fake."""
import hashlib
import json
from pathlib import Path
import re


def load(directory):
    """Only checked-in definitions supply filenames or JavaScript. A fixture selects an issue ID."""
    patches = {}
    for file in sorted(directory.glob("*.json")):
        spec = json.loads(file.read_text(encoding="utf-8"))
        issue = spec.pop("issue", "")
        if not isinstance(issue, str) or not re.fullmatch(r"#[1-9]\d*", issue) or issue in patches:
            raise ValueError(f"{file}: expected a unique upstream bug issue number")
        chunks = spec.get("chunks")
        if not spec.get("introduced_by") or not spec.get("version") or not isinstance(chunks, dict) or not chunks:
            raise ValueError(f"{file}: supply the introducing PR or commit, frontend version and chunks")
        for path, edit in chunks.items():
            if not re.fullmatch(r"/frontend_(latest|es5)/[\w.-]+\.js", path):
                raise ValueError(f"{file}: unexpected frontend chunk {path}")
            if (not isinstance(edit, dict) or
                    not all(isinstance(edit.get(k), str) and edit[k] for k in ("sha256", "before", "after")) or
                    edit["before"] == edit["after"]):
                raise ValueError(f"{file}: expected a SHA-256 and a nonempty change for {path}")
        patches[issue] = spec
    return patches


def identity(patches, fixture, version):
    """The fake stamps the exact definition it serves, independent of JSON formatting or key order."""
    if "oracle_patch" not in fixture:
        return {}
    issue = fixture["oracle_patch"]
    if not isinstance(issue, str) or issue not in patches:
        raise ValueError("unknown oracle patch")
    spec = patches[issue]
    if spec["version"] != version:
        raise ValueError(f"{issue} requires frontend {spec['version']}. Check the new pin for the upstream fix.")
    canonical = json.dumps({"issue": issue, **spec}, sort_keys=True, separators=(",", ":"), ensure_ascii=False)
    return {"oraclePatch": issue, "oraclePatchSha256": hashlib.sha256(canonical.encode()).hexdigest()}


def fresh(patches, fixture, version, ref):
    try:
        expected = identity(patches, fixture, version)
    except ValueError:
        return False
    return expected == {key: ref[key] for key in ("oraclePatch", "oraclePatchSha256") if key in ref}


def prepare(patches, fixture, version, frontend_root):
    """Check every declared build before publishing any of the replacements."""
    stamp = identity(patches, fixture, version)
    if not stamp:
        return {}, {}
    issue = stamp["oraclePatch"]
    root = Path(frontend_root())
    chunks = {}
    for path, edit in patches[issue]["chunks"].items():
        source = (root / path[1:]).read_bytes()
        if hashlib.sha256(source).hexdigest() != edit["sha256"]:
            raise ValueError(f"{issue}: unexpected SHA-256 for {path}")
        before = edit["before"].encode()
        if source.count(before) != 1:
            raise ValueError(f"{issue}: expected source must occur exactly once in {path}")
        chunks[path] = source.replace(before, edit["after"].encode())
    return stamp, chunks

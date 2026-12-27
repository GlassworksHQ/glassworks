#!/usr/bin/env python3
"""Checks a library's dev.glassworks dependencies before it's released (libs-release.yml, #2366).

A POM names each dev.glassworks dependency at the `version` in that library's gradle.properties. Being on Maven Central
isn't enough: the library was compiled against the dependency's code in this commit, so the release tagged
libs/<dep>/v<version> must hold that same artifact. Otherwise users get the released dependency, without what this
library was built against (shard-sdk built against an esphome-api whose API moved on since its last release, say).

For each dev.glassworks library this one reaches, directly or through another (the POM's dependencies and what it runs,
then each library's own `project(":…")` dependencies in its build file), this checks that the tag for its current version exists
and that nothing that shapes its artifact changed since: its sources, API dump, build file, gradle.properties and
consumer rules.

  tools/release/check-lib-deps.py <pom> [--repo DIR]

Exits 1, naming each library to release first.
"""
import argparse
import pathlib
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

NS = {"m": "http://maven.apache.org/POM/4.0.0"}
# The configurations that reach a library's POM (compileOnly and test ones don't).
PROJECT_DEP = re.compile(r'^\s*(?:api|implementation|runtimeOnly)\(project\(":([a-z0-9-]+)"\)\)', re.M)
# What a library runs without depending on it, by a version it carries (shard-gradle-plugin's studio.version): no POM says so.
RUNS = {"shard-gradle-plugin": ["shard-studio"]}
# What shapes a library's artifact, under libs/<name>/.
ARTIFACT_PATHS = ("src/main", "api", "build.gradle.kts", "gradle.properties", "consumer-rules.pro")


def pom_deps(pom):
    root = ET.parse(pom).getroot()
    yield from RUNS.get(root.findtext("m:artifactId", namespaces=NS), [])
    for d in root.iterfind("m:dependencies/m:dependency", NS):
        group, artifact = (d.findtext(f"m:{k}", namespaces=NS) for k in ("groupId", "artifactId"))
        if group == "dev.glassworks":
            yield artifact


def version(repo, name):
    props = pathlib.Path(repo, "libs", name, "gradle.properties")
    if not props.is_file():
        return None
    m = re.search(r"^version=(.+)$", props.read_text(), re.M)
    return m.group(1).strip() if m else None


def library_deps(repo, name):
    """The published libraries `libs/<name>/build.gradle.kts` reaches through api, implementation or runtimeOnly."""
    build = pathlib.Path(repo, "libs", name, "build.gradle.kts")
    if not build.is_file():
        return []
    return [d for d in PROJECT_DEP.findall(build.read_text()) if version(repo, d)]


def closure(repo, direct):
    seen, order, todo = set(), [], list(direct)
    while todo:
        name = todo.pop(0)
        if name in seen:
            continue
        seen.add(name)
        order.append(name)
        todo.extend(library_deps(repo, name))
    return order


def problems(pom, repo, in_batch=()):
    batch = set(in_batch)
    found = []
    for name in closure(repo, list(pom_deps(pom))):
        v = version(repo, name)
        if v is None:
            found.append(f"{name}: no libs/{name}/gradle.properties with a version")
            continue
        if name in batch:
            continue
        tag = f"libs/{name}/v{v}"
        if subprocess.run(["git", "-C", repo, "rev-parse", "-q", "--verify", f"refs/tags/{tag}"],
                          capture_output=True).returncode != 0:
            found.append(f"{name} {v}: no tag {tag}. Release it first")
            continue
        diff = subprocess.run(["git", "-C", repo, "diff", "--name-only", tag, "HEAD", "--",
                               *(f"libs/{name}/{p}" for p in ARTIFACT_PATHS)],
                              capture_output=True, text=True, check=True).stdout.split()
        if diff:
            shown = ", ".join(diff[:5]) + (", …" if len(diff) > 5 else "")
            found.append(f"{name} {v}: changed since {tag} ({shown}). Release a new {name} first, and build this "
                         "against it")
    return found


def main():
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("pom")
    p.add_argument("--repo", default=".")
    p.add_argument("--in-batch", nargs="*", default=[],
                   help="libraries being released in this same Central Portal deployment bundle")
    a = p.parse_args()
    found = problems(a.pom, a.repo, a.in_batch)
    for f in found:
        print(f"::error::{f}", file=sys.stderr)
    if found:
        return 1
    print("ok: every dev.glassworks library this one reaches is the released code")
    return 0


if __name__ == "__main__":
    sys.exit(main())

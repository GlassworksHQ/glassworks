#!/usr/bin/env python3
"""Checks a library's dev.glassworks dependencies before it's released (libs-release.yml, #2366).

A POM names each dev.glassworks dependency at the `version` in that library's gradle.properties. Being on Maven Central
isn't enough: the library was compiled against the dependency's code in this commit, so the release tagged
libs/<dep>/v<version> must hold that same code. Otherwise users get the released dependency, without what this library
was built against (shard-sdk built against an esphome-api whose API moved on since its last release, say). This checks
that the tag exists and that nothing under libs/<dep>/src/main or libs/<dep>/api changed since it.

  tools/release/check-lib-deps.py <pom> [--repo DIR]

Exits 1, naming each dependency to release first.
"""
import argparse
import subprocess
import sys
import xml.etree.ElementTree as ET

NS = {"m": "http://maven.apache.org/POM/4.0.0"}


def glassworks_deps(pom):
    root = ET.parse(pom).getroot()
    for d in root.iterfind("m:dependencies/m:dependency", NS):
        group, artifact, version = (d.findtext(f"m:{k}", namespaces=NS) for k in ("groupId", "artifactId", "version"))
        if group == "dev.glassworks":
            yield artifact, version


def problems(pom, repo):
    found = []
    for artifact, version in glassworks_deps(pom):
        tag = f"libs/{artifact}/v{version}"
        if subprocess.run(["git", "-C", repo, "rev-parse", "-q", "--verify", f"refs/tags/{tag}"],
                          capture_output=True).returncode != 0:
            found.append(f"{artifact} {version}: no tag {tag}. Release it first")
            continue
        diff = subprocess.run(["git", "-C", repo, "diff", "--name-only", tag, "HEAD", "--",
                               f"libs/{artifact}/src/main", f"libs/{artifact}/api"],
                              capture_output=True, text=True, check=True).stdout.split()
        if diff:
            shown = ", ".join(diff[:5]) + (", …" if len(diff) > 5 else "")
            found.append(f"{artifact} {version}: changed since {tag} ({shown}). Release a new {artifact} first, and "
                         "build this against it")
    return found


def main():
    p = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    p.add_argument("pom")
    p.add_argument("--repo", default=".")
    a = p.parse_args()
    found = problems(a.pom, a.repo)
    for f in found:
        print(f"::error::{f}", file=sys.stderr)
    if found:
        return 1
    print("ok: every dev.glassworks dependency is the released code")
    return 0


if __name__ == "__main__":
    sys.exit(main())

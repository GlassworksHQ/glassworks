#!/usr/bin/env python3
"""A stand-in for `gh` in test_report_issues.py: no network, no token.

FAKE_GH_DIR holds `issues.json` (what `gh issue list --json …` prints) and gets `calls.jsonl`, one line per call with
its arguments and, for --body-file, the body. `gh issue create` prints a new issue's URL, numbered from 9001.
`--help` says whether it has --attach (FAKE_GH_ATTACH=0: it hasn't, as an older gh).
"""
import json
import os
import sys

d = os.environ["FAKE_GH_DIR"]
args = sys.argv[1:]
if "--help" in args:
    # `gh issue create --help`: whether this gh has --attach (FAKE_GH_ATTACH=0: an older gh). Not logged as a call.
    print("      --attach file          Attach an image or video file" if os.environ.get("FAKE_GH_ATTACH", "1") == "1" else "")
    sys.exit(0)
call = {"args": args}
if "--body-file" in args:
    with open(args[args.index("--body-file") + 1], encoding="utf-8") as fh:
        call["body"] = fh.read()
with open(os.path.join(d, "calls.jsonl"), "a", encoding="utf-8") as fh:
    fh.write(json.dumps(call) + "\n")

if args[:2] == ["issue", "list"]:
    p = os.path.join(d, "issues.json")
    if os.path.isfile(p):
        with open(p, encoding="utf-8") as fh:
            print(fh.read())
    else:
        print("[]")
elif args[:2] == ["issue", "create"]:
    with open(os.path.join(d, "calls.jsonl"), encoding="utf-8") as fh:
        n = 9000 + sum(1 for line in fh if json.loads(line)["args"][:2] == ["issue", "create"])
    print(f"https://github.com/example/repo/issues/{n}")
elif args[:2] == ["issue", "comment"]:
    print(f"https://github.com/example/repo/issues/{args[2]}#issuecomment-1")
else:
    print(f"fake gh: unexpected {args}", file=sys.stderr)
    sys.exit(2)

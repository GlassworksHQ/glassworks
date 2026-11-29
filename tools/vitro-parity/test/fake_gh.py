#!/usr/bin/env python3
"""A stand-in for `gh` in test_report_issues.py: no network, no token.

FAKE_GH_DIR holds `issues.json` (what `gh issue list --json …` prints) and gets `calls.jsonl`, one line per call with
its arguments and, for --body-file, the body. `gh issue create` prints a new issue's URL, numbered from 9001.
`--help` says whether it has --attach (FAKE_GH_ATTACH=0: it hasn't, as an older gh). FAKE_GH_ATTACH=refused: it has
--attach, but an upload fails as it does with a workflow's GITHUB_TOKEN ("attaching files requires write access").
"""
import json
import os
import sys

d = os.environ["FAKE_GH_DIR"]
args = sys.argv[1:]
if "--help" in args:
    # `gh issue create --help`: whether this gh has --attach (FAKE_GH_ATTACH=0: an older gh). Not logged as a call.
    print("      --attach file          Attach an image or video file" if os.environ.get("FAKE_GH_ATTACH", "1") != "0" else "")
    sys.exit(0)
call = {"args": args}
if "--body-file" in args:
    with open(args[args.index("--body-file") + 1], encoding="utf-8") as fh:
        call["body"] = fh.read()
if "--attach" in args and os.environ.get("FAKE_GH_ATTACH") == "refused":
    # gh fails before it creates anything: the call isn't logged.
    print(f"could not upload {args[args.index('--attach') + 1].split('#')[0]}: attaching files requires write access to the repository",
          file=sys.stderr)
    sys.exit(1)
with open(os.path.join(d, "calls.jsonl"), "a", encoding="utf-8") as fh:
    fh.write(json.dumps(call) + "\n")

if args[:2] == ["issue", "list"]:
    # --label keeps the issues with that label (an issue without "labels" has "area: vitro"); --search keeps the
    # ones whose title holds the quoted words, as GitHub's `"…" in:title` does.
    p = os.path.join(d, "issues.json")
    if os.path.isfile(p):
        with open(p, encoding="utf-8") as fh:
            text = fh.read()
        try:
            issues = json.loads(text)
        except ValueError:
            print(text)  # a broken answer, as the test wants it
            sys.exit(0)
        if "--label" in args:
            label = args[args.index("--label") + 1]
            issues = [i for i in issues if label in i.get("labels", ["area: vitro"])]
        if "--search" in args:
            words = args[args.index("--search") + 1].split('"')[1].lower()
            issues = [i for i in issues if words in i.get("title", "").lower()]
        print(json.dumps([{k: v for k, v in i.items() if k != "labels"} for i in issues]))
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

#!/usr/bin/env python3
"""A stand-in for `gh` in test_report_issues.py: no network, no token.

FAKE_GH_DIR holds `issues.json` (what `gh issue list --json …` prints) and gets `calls.jsonl`, one line per call with
its arguments and, for --body-file, the body. `gh issue create` prints a new issue's URL, numbered from 9001. An issue
without "state" is open; `--state open` keeps the open ones, `--state all` every one. A `fail` file holding N makes the
next N writes (create, comment, close, reopen) fail as GitHub's GraphQL "Something went wrong" does.
"""
import json
import os
import sys

d = os.environ["FAKE_GH_DIR"]
args = sys.argv[1:]
call = {"args": args}
if "--body-file" in args:
    with open(args[args.index("--body-file") + 1], encoding="utf-8") as fh:
        call["body"] = fh.read()
fail = os.path.join(d, "fail")
if args[:2] != ["issue", "list"] and os.path.isfile(fail):
    with open(fail, encoding="utf-8") as fh:
        left = int(fh.read().strip() or 0)
    if left > 0:
        with open(fail, "w", encoding="utf-8") as fh:
            fh.write(str(left - 1))
        print("GraphQL: Something went wrong while executing your query. Please include `0000:0000` when reporting "
              "this issue.", file=sys.stderr)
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
        if "--state" in args and args[args.index("--state") + 1] == "open":
            issues = [i for i in issues if i.get("state", "OPEN") == "OPEN"]
        if "--search" in args:
            words = args[args.index("--search") + 1].split('"')[1].lower()
            issues = [i for i in issues if words in i.get("title", "").lower()]
        # gh prints labels as objects; an issue without "labels" has "area: vitro".
        print(json.dumps([{**i, "labels": [{"name": l} for l in i.get("labels", ["area: vitro"])]} for i in issues]))
    else:
        print("[]")
elif args[:2] == ["issue", "view"]:
    p = os.path.join(d, "issues.json")
    found = None
    if os.path.isfile(p):
        with open(p, encoding="utf-8") as fh:
            for i in json.loads(fh.read()):
                if str(i.get("number")) == str(args[2]):
                    found = {**i, "labels": [{"name": l} for l in i.get("labels", ["area: vitro"])]}
                    break
    if found is None:
        print(f"not found: #{args[2]}", file=sys.stderr)
        sys.exit(1)
    print(json.dumps(found))
elif args[:2] == ["issue", "create"]:
    with open(os.path.join(d, "calls.jsonl"), encoding="utf-8") as fh:
        n = 9000 + sum(1 for line in fh if json.loads(line)["args"][:2] == ["issue", "create"])
    print(f"https://github.com/example/repo/issues/{n}")
elif args[:2] == ["issue", "comment"]:
    print(f"https://github.com/example/repo/issues/{args[2]}#issuecomment-1")
elif args[:2] in (["issue", "close"], ["issue", "reopen"]):
    print(f"✓ {args[1]} issue example/repo#{args[2]}")
else:
    print(f"fake gh: unexpected {args}", file=sys.stderr)
    sys.exit(2)

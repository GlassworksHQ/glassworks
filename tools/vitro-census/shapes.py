#!/usr/bin/env python3
"""Group the census sample's card configs by shape, and rank the shapes Vitro draws natively (or, with `--route island`,
hands to an island) that the parity corpus has no case for
(docs/research/vitro-device-parity.md#cases-from-the-census-samples-common-shapes-2026-12-02, and
#the-census-samples-next-tier-and-its-island-shapes-2026-12-02).

Touches: reads the sample (fetched by sample.py, outside the repo) and this repo's parity corpus. `scratch` writes one
temporary case per config into ANOTHER worktree's corpus, which you remove afterwards: the sample's configs never touch
this checkout. `rank` prints counts and shapes only. No network, no HA, no device.

  python3 tools/vitro-census/shapes.py scratch SAMPLE SCRATCH    # SCRATCH: a throwaway `git worktree add --detach`
  (cd SCRATCH && ./gradlew :engine-vitro:testDebugUnitTest --tests '*ParityRoutesDumpTest*' \\
      '-PvitroParityCases=zz-census-*' -PvitroParityRoutes=SAMPLE/shape-routes.json)
  git worktree remove --force SCRATCH
  python3 tools/vitro-census/shapes.py rank SAMPLE [--top 60] [--skip x-census-] [--route island]

Why the scratch worktree: a config is native only if the strict compat rule says so for its whole view, and the one
place that rule runs is ParityRoute, over the corpus's cases. CensusLocalTest's verdict only says whether a card goes to
an island, so it misses the view's fallback to HA's frontend (a gauge's `unit`, a camera tile, vertical-stack-in-card).

A shape is a card's type and the keys it sets: a nested object's own keys (`severity{green,red,yellow}`), a row list's
key sets (`entities=[{entity,name}]`), `card_mod` as one key, and for a container the set of its cards' shapes. Tap,
hold and double-tap actions and `view_layout` are left out: they don't change the drawing.
"""
import collections, glob, json, os, re, sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
CORPUS = os.path.join(ROOT, "engines/engine-vitro/src/test/parity/corpus")
sys.path.insert(0, HERE)
import census  # noqa: E402

BEHAVIOR = re.compile(r"(^|_)(tap|hold|double_tap)_action$|^view_layout$")
ROWLISTS = ("entities", "chips", "features", "elements", "badges")
# The community cards the harness can draw (tools/vitro-parity/cards.json's Lovelace resources).
PINNED = ("custom:mushroom-", "custom:stack-in-card", "custom:layout-card", "custom:auto-entities", "custom:mini-graph-card",
          "custom:mini-media-player", "custom:bubble-card", "custom:vertical-stack-in-card", "custom:bar-card",
          "custom:clock-weather-card", "custom:modern-circular-gauge")


def configs(sample):
    """Every card config of the sample's dashboards (census.py's walk, folders with 5 or more cards), in order, with
    its id, the id of the card it sits in, and its dashboard's button_card_templates."""
    out = []
    for d in sorted({os.path.dirname(f) for f in glob.glob(os.path.join(sample, "comm", "*", "*.yaml"))}):
        del census.CONFIGS[:]
        types = []
        for f in sorted(glob.glob(os.path.join(d, "*.yaml"))):
            try:
                types += [t for x in census.load(f) for t in census.cards(x)]
            except Exception as e:  # noqa: BLE001  (the census skips a file PyYAML can't read too)
                print(f"skip {f}: {type(e).__name__}", file=sys.stderr)
        if len(types) < 5:
            continue
        cfgs = list(census.CONFIGS)
        ids = {id(c): f"{os.path.basename(d)}#{i}" for i, c in enumerate(cfgs)}
        parent = {}

        def mark(node, p):
            if isinstance(node, dict):
                for k, v in node.items():
                    kids = v if k == "cards" and isinstance(v, list) else [v] if k == "card" and isinstance(v, dict) else None
                    if kids is not None:
                        for c in kids:
                            if id(c) in ids:
                                parent[id(c)] = p
                            mark(c, ids.get(id(c), p))
                    elif isinstance(v, (dict, list)) and k not in ("entities", "elements", "chips", "badges"):
                        mark(v, p)
            elif isinstance(node, list):
                for x in node:
                    mark(x, p)
        for c in cfgs:
            mark(c, ids[id(c)])
        out += [{"id": ids[id(c)], "parent": parent.get(id(c)), "card": c} for c in cfgs]
    return out


def _rows(v):
    if not isinstance(v, list):
        return type(v).__name__
    kinds = {"str" if isinstance(r, str) else "{" + ",".join(sorted(k for k in r if not BEHAVIOR.search(k))) + "}"
             for r in v if isinstance(r, (str, dict))}
    return "[" + "|".join(sorted(kinds)) + "]"


def shape(c):
    kids = c.get("cards") if isinstance(c.get("cards"), list) else [c["card"]] if isinstance(c.get("card"), dict) else []
    kid_shapes = sorted({shape(k) for k in kids if isinstance(k, dict)}) if isinstance(c.get("cards"), list) else \
        [shape(k) for k in kids if isinstance(k, dict)]
    parts = []
    for k in sorted(c):
        v = c[k]
        if k == "type" or BEHAVIOR.search(k):
            continue
        parts.append(f"{k}={_rows(v)}" if k in ROWLISTS else f"{k}=<{' ; '.join(kid_shapes)}>" if k in ("cards", "card")
                     else k if k == "card_mod" or not isinstance(v, dict) else f"{k}{{{','.join(sorted(v))}}}")
    return f"{c.get('type')}({', '.join(parts)})"


def _types(v):
    if isinstance(v, dict):
        if isinstance(v.get("type"), str):
            yield v["type"]
        for x in v.values():
            yield from _types(x)
    elif isinstance(v, list):
        for x in v:
            yield from _types(x)


def scratch(sample, worktree):
    worktree = os.path.realpath(worktree)
    if worktree == os.path.realpath(ROOT) or not os.path.isfile(os.path.join(worktree, ".git")):
        sys.exit("scratch writes into a throwaway worktree (`git worktree add --detach DIR`), never this checkout")
    folder = os.path.join(worktree, "engines/engine-vitro/src/test/parity/corpus")
    ids = {}
    for n, r in enumerate(configs(sample)):
        cid = f"zz-census-{n:04d}"
        ids[cid] = r["id"]
        with open(os.path.join(folder, cid + ".json"), "w") as f:
            json.dump({"frames": ["s1"], "card": r["card"], "fixture": {"states": {}}}, f, default=str)
    with open(os.path.join(sample, "shape-ids.json"), "w") as f:
        json.dump(ids, f)
    print(f"{len(ids)} temporary cases in {folder}")


def rank(sample, top=60, skip=None, want="native"):
    """The shapes the strict rule routes [want] (`native`, or `island`: a card Vitro builds in an island at any depth),
    that the harness can draw and the corpus has no case for. An island shape counts as covered only by a case that
    draws its islands for real (`"islands": true`): without it the corpus compares Vitro's native fallback."""
    rows = configs(sample)
    with open(os.path.join(sample, "shape-ids.json")) as f:
        ids = json.load(f)
    with open(os.path.join(sample, "shape-routes.json")) as f:
        route = {ids[c]: v["route"] for c, v in json.load(f).items()}
    ptype = {r["id"]: r["card"].get("type") for r in rows}
    native = [r for r in rows if route[r["id"]] == want]
    drawable = [r for r in native if all(not t.startswith("custom:") or t.startswith(PINNED) for t in _types(r["card"]))]
    alone = [r for r in drawable if ptype.get(r["parent"]) not in ("custom:auto-entities", "entity-filter")]
    have = set()

    def walk(node):
        if isinstance(node, dict):
            if isinstance(node.get("type"), str):
                have.add(shape(node))
            for k, v in node.items():
                if k in ("cards", "card", "sections"):
                    walk(v)
        elif isinstance(node, list):
            for x in node:
                walk(x)
    for f in glob.glob(os.path.join(CORPUS, "*.json")):
        if skip and os.path.basename(f).startswith(skip):
            continue
        with open(f) as fh:
            case = json.load(fh)
        if want == "island" and not case.get("islands"):
            continue
        walk(case.get("card"))
        walk((case.get("view_config") or {}).get("cards"))
        walk((case.get("view_config") or {}).get("sections"))
    count, dash = collections.Counter(), collections.defaultdict(set)
    for r in alone:
        s = shape(r["card"])
        count[s] += 1
        dash[s].add(r["id"].split("#")[0])
    print(f"{len(rows)} configs: {len(native)} {want} ({collections.Counter(route.values())}), {len(drawable)} drawable "
          f"by the harness, {len(alone)} standalone in {len(count)} shapes; the corpus has {sum(s in have for s in count)} "
          f"of them ({sum(n for s, n in count.items() if s in have)} configs)")
    print("configs  dashboards  shape (no corpus case)")
    for i, (s, n) in enumerate([x for x in count.most_common() if x[0] not in have][:top], 1):
        print(f"{n:7d} {len(dash[s]):11d}  {s[:200]}")


if __name__ == "__main__":
    a = sys.argv[1:]
    if len(a) >= 3 and a[0] == "scratch":
        scratch(os.path.expanduser(a[1]), a[2])
    elif len(a) >= 2 and a[0] == "rank":
        rank(os.path.expanduser(a[1]), int(a[a.index("--top") + 1]) if "--top" in a else 60,
             a[a.index("--skip") + 1] if "--skip" in a else None, a[a.index("--route") + 1] if "--route" in a else "native")
    else:
        print(__doc__)

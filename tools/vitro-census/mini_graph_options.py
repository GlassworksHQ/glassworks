#!/usr/bin/env python3
"""Which mini-graph-card options the census sample sets, and roughly how many of its configs Vitro's native renderer
claims (docs/research/vitro-mini-graph.md).

Touches: reads the sample sample.py fetched (outside the repo); prints counts only. No network, no HA, no device.

  python3 tools/vitro-census/mini_graph_options.py SAMPLE      # SAMPLE: the folder `sample.py fetch` wrote

The claim count is by key: a config passes when every key it sets (and each `show` flag and entity key) is one
native-options.json lists, `show.graph` is `line` and `group_by` is `interval`. It doesn't check values or the
combinations MiniGraphCompat checks, so it's an estimate, not the compat checker's verdict.
"""
import collections, glob, json, os, sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import census  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
NATIVE = os.path.join(ROOT, "engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json")


def cards_in(sample):
    out = []

    def walk(n):
        if isinstance(n, dict):
            if n.get("type") == "custom:mini-graph-card":
                out.append(n)
            for v in n.values():
                walk(v)
        elif isinstance(n, list):
            for v in n:
                walk(v)
    for p in sorted(glob.glob(os.path.join(sample, "comm", "*", "*.yaml"))):
        try:
            for d in census.load(p):
                walk(d)
        except Exception as e:  # a file the loader can't read is left out, and said so
            print("skip", p, e, file=sys.stderr)
    return out


def main(sample):
    cards = cards_in(sample)
    spec = json.load(open(NATIVE, encoding="utf-8"))
    common = set(spec["common"]["keys"]) if "keys" in spec.get("common", {}) else set(spec.get("common", {}))
    keys = spec["cards"]["custom:mini-graph-card"]["keys"]
    top = set(keys) | common
    show = set(keys["show"]["keys"])
    ent = set(keys["entities"]["list"]["anyOf"][1]["keys"])
    domains = set(keys["entities"]["list"]["anyOf"][0]["entity"])
    print("cards", len(cards))
    used = collections.Counter(k for c in cards for k in c)
    print("keys", used.most_common())
    print("show", collections.Counter(k for c in cards for k in (c.get("show") or {})).most_common())
    print("entity keys", collections.Counter(k for c in cards for e in (c.get("entities") or []) if isinstance(e, dict) for k in e).most_common())
    why = collections.Counter()
    ok = 0
    for c in cards:
        r = {k for k in c if k not in top}
        # card-mod's sheets on this card mostly reach inside it (.state, .graph), which Vitro doesn't style: counted
        # as a fallback, though a sheet on ha-card alone can stay native.
        if "card_mod" in c:
            r.add("card_mod")
        r |= {f"show.{k}" for k in (c.get("show") or {}) if k not in show}
        if (c.get("show") or {}).get("graph", "line") != "line":
            r.add("show.graph=" + str(c["show"]["graph"]))
        if c.get("group_by", "interval") != "interval":
            r.add("group_by")
        es = c.get("entities")
        if not isinstance(es, list) or not es:
            r.add("no entities list")
        for e in es if isinstance(es, list) else []:
            eid = e.get("entity", "") if isinstance(e, dict) else str(e)
            r |= {f"entity.{k}" for k in (e if isinstance(e, dict) else {}) if k not in ent}
            if eid.split(".")[0] not in domains:
                r.add("domain " + eid.split(".")[0])
        if r:
            why.update(r)
        else:
            ok += 1
    print(f"claimed by key: {ok}/{len(cards)} = {ok / max(1, len(cards)):.0%}")
    print("what sends the rest to the island:", why.most_common(20))


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    main(sys.argv[1])

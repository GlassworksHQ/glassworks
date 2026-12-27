#!/usr/bin/env python3
"""Transition cases: a card drawn, its entity changed through the fake HA, and the card compared after the change.

What it touches: writes `corpus/t-*.json` in engines/engine-vitro/src/test/parity (and deletes the ones it wrote before
that it no longer makes). No network, no HA, no device.

    python3 tools/vitro-parity/transitions.py            write the cases
    python3 tools/vitro-parity/transitions.py --check    exit 1 when the committed cases differ from what it makes (CI)
    python3 tools/vitro-parity/transitions.py --list     print the case ids
    python3 tools/vitro-parity/transitions.py --routes FILE   stamp each case's route from ParityRoutesDumpTest's dump

Why it exists: a static capture draws a card once, in one state. A review of 2026-11-28 found two bugs only a change
shows: Mushroom's "?" badge of an unavailable entity stayed after the entity came back, and a number card's controls
stayed live while its entity was unavailable. Vitro builds a card once and updates it; HA's frontend renders again.

For every card, row, feature and chip the branch sweep has a minimal config for (sweep.py), with an entity:

- `t-<target>-unavailable-to-available` and `-available-to-unavailable`: an availability flip, both ways;
- `t-<target>-removed-to-added` and `-added-to-removed`: the entity disappearing and coming back;
- `t-<target>-state-<a>-to-<b>`: the entity's state changing between the states of its domain the state matrix has
  (a light on and off, a cover open and closed, a number's value, a lock locked and unlocked), the stateful controls'.

Each case's fixture holds the states before; its `transition` the change (a state, or null for an entity removed). The
capture draws the card, has the fake HA push the change (`POST /vitro-parity/transition`) and captures after it, with
the states before and the controls HA's card leaves enabled. Vitro draws the states before, applies the change as HA's
subscription would, and draws again. Where HA disables every control after the change, a tap on each of Vitro's must
call no service. Each case lists the availability checks of its target's source (branches.json), where they exist.
"""
import argparse
import copy
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import frontend_pin  # noqa: E402
import matrix  # noqa: E402
import sweep  # noqa: E402

CORPUS = sweep.CORPUS
MARK = "tools/vitro-parity/transitions.py"
PREFIX = "t-"
ENTITY = re.compile(r"\b([a-z_]+)\.([a-z0-9_]+)\b")


def primary_entity(target, card, fx):
    """The entity the target's minimal config is about: its own `entity`, else the first one it names that the fixture has."""
    obj = sweep.inner(target, card)
    e = obj.get("entity") if isinstance(obj, dict) else None
    if isinstance(e, str) and e in fx.get("states", {}):
        return e
    for m in ENTITY.finditer(json.dumps(card)):
        eid = m.group(0)
        if eid in fx.get("states", {}):
            return eid
    return None


def matrix_variant(eid):
    """(domain, variant) when [eid] is one of the state matrix's entities, else None."""
    for domain, d in matrix.DOMAINS.items():
        for variant in d["states"]:
            if matrix.entity(domain, variant)[0] == eid:
                return domain, variant
    return None


def kept_when_unavailable(release=frontend_pin.DEFAULT):
    """HA core's `unavailable` table (hacore.py) for a release the harness pins: the attributes every entity keeps
    when it isn't available, and each domain's capability attributes. The default release's, whatever
    GW_VITRO_PARITY_HA selects, so the generated cases are the same on every run."""
    with open(os.path.join(HERE, f"hacore-{frontend_pin.RELEASES[release][2]}.json"), encoding="utf-8") as fh:
        return json.load(fh)["unavailable"]


KEPT = kept_when_unavailable()


def unavailable(eid, st):
    """[eid]'s state [st] as HA writes it when the entity stops being available while HA runs: Entity's
    __async_calculate_state keeps the capability attributes of its domain (a select's options, a climate's hvac_modes
    and temperature range, a light's color modes) and the attributes every entity writes (its name, icon, picture,
    device class, unit, supported features), and drops the state attributes (a light's brightness, a climate's
    current temperature). No `restored`: that is the entity registry's state for an entity that isn't loaded."""
    keep = set(KEPT["shared"]) | set(KEPT["domains"].get(eid.split(".", 1)[0], ()))
    attrs = {k: v for k, v in (st.get("attributes") or {}).items() if k in keep}
    return {"state": "unavailable", "last_changed": "-1m", "attributes": attrs}


def transition_cases():
    with open(sweep.BRANCHES, encoding="utf-8") as fh:
        branches = json.load(fh)["targets"]
    out = {}
    for target, (card0, fx0, _) in sorted(sweep.bases().items()):
        fields = branches.get(target, {}).get("fields", {})
        card = sweep.minimal(target, card0, fields)
        if sweep.draws_nothing(target, card):
            continue
        eid = primary_entity(target, card, fx0)
        if not eid:
            continue
        avail = branches.get(target, {}).get("availability", [])
        st = fx0["states"][eid]
        slug = sweep.target_slug(target)

        def add(name, title, before_states, change):
            # A side of the change where HA draws no card can't be captured: a conditional whose condition entity is
            # gone or unavailable, a Mushroom chip whose entity is gone (it renders nothing), a mini-media-player whose
            # entity was never there (main.ts:115-126 renders nothing until it has a player).
            if (target == "card:conditional" and name in ("unavailable-to-available", "removed-to-added")) or \
                    (target.startswith("chip:") and name in ("added-to-removed", "removed-to-added")) or                     (target == "card:custom:mini-media-player" and name == "removed-to-added"):
                return
            fx = copy.deepcopy(fx0)
            for k, v in before_states.items():
                if v is None:
                    fx["states"].pop(k, None)
                else:
                    fx["states"][k] = v
            after = {k: v for k, v in fx0["states"].items()}
            for k, v in change.items():
                if v is None:
                    after.pop(k, None)
                else:
                    after[k] = v
            case = {"title": f"{target}: {title} (transition)", "generated": MARK, "frames": ["s1"],
                    "expect": {k: after[k]["state"] for k in sorted(after) if ENTITY.search(json.dumps(card)) and k in json.dumps(card)},
                    "transition": {"states": change, "source": avail}, "card": card, "fixture": fx}
            if target in sweep.ORACLE_TARGETS:
                case["fixture"] = {"oracle_patch": sweep.ORACLE_TARGETS[target], **fx}
            if not case["expect"]:
                del case["expect"]
            out[f"{PREFIX}{slug}-{name}"] = case

        down = unavailable(eid, st)
        # An entity with a history series starts where its series is at now (one timeline: fakehome.py sync): it only
        # changes away from it.
        series = eid in (fx0.get("history") or {})
        if not series:
            add("unavailable-to-available", f"{eid} comes back from unavailable", {eid: down}, {eid: st})
            add("removed-to-added", f"{eid} appears", {eid: None}, {eid: st})
        add("available-to-unavailable", f"{eid} becomes unavailable", {}, {eid: down})
        add("added-to-removed", f"{eid} disappears", {}, {eid: None})
        dv = matrix_variant(eid)
        if dv:
            domain, variant = dv
            others = [v for v in matrix.DOMAINS[domain]["states"] if v not in (variant, "unavailable", "long-name", "unknown")]
            mine = matrix.DOMAINS[domain]["states"][variant][0]
            # one change of state (a light turned off) and one of attributes only (its brightness), where the domain has them
            picks = [next((v for v in others if matrix.DOMAINS[domain]["states"][v][0] != mine), None),
                     next((v for v in others if matrix.DOMAINS[domain]["states"][v][0] == mine), None)]
            for other in [p for p in picks if p]:
                _, ost, _, _ = matrix.entity(domain, other)
                add(f"state-{variant}-to-{other}", f"{eid} goes from {variant} to {other}", {}, {eid: dict(ost)})
    return out


def dump(case):
    return json.dumps(case, indent=1, ensure_ascii=False) + "\n"


def on_disk():
    out = {}
    for f in sorted(os.listdir(CORPUS)):
        if f.startswith(PREFIX) and f.endswith(".json"):
            with open(os.path.join(CORPUS, f), encoding="utf-8") as fh:
                text = fh.read()
            if json.loads(text).get("generated") == MARK:
                out[f[:-5]] = text
    return out


def with_routes(cases, routes):
    have = on_disk()
    for cid, c in cases.items():
        r = routes.get(cid) if routes is not None and cid in routes else (
            json.loads(have[cid]).get("route") if cid in have and sweep.same_inputs(json.loads(have[cid]), c) else None)
        if r and r != "native":
            items = list(c.items())
            i = [k for k, _ in items].index("card")
            extra = [("route", r)] + ([("islands", True)] if r == "island" else [])
            c.clear()
            c.update(items[:i] + extra + items[i:])
    return cases


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--list", action="store_true")
    ap.add_argument("--routes", metavar="FILE")
    a = ap.parse_args(argv)
    routes = None
    if a.routes:
        with open(a.routes, encoding="utf-8") as fh:
            routes = {k: v["route"] for k, v in json.load(fh).items()}
    cases = with_routes(transition_cases(), routes)
    if a.list:
        print("\n".join(cases))
        return 0
    have = on_disk()
    taken = sorted(cid for cid in cases if cid not in have and os.path.exists(os.path.join(CORPUS, cid + ".json")))
    if taken:
        print(f"transitions.py: generated id(s) name hand-written cases: {', '.join(taken)}", file=sys.stderr)
        return 1
    stale = sorted(set(have) - set(cases))
    changed = sorted(cid for cid, c in cases.items() if have.get(cid) != dump(c))
    if a.check:
        if stale or changed:
            print(f"transitions.py: {len(changed)} case(s) differ, {len(stale)} stale: run python3 tools/vitro-parity/transitions.py. "
                  f"{', '.join((changed + stale)[:12])}", file=sys.stderr)
            return 1
        print(f"transitions.py: {len(cases)} generated cases match")
        return 0
    for cid in stale:
        os.remove(os.path.join(CORPUS, cid + ".json"))
    for cid in changed:
        with open(os.path.join(CORPUS, cid + ".json"), "w", encoding="utf-8") as fh:
            fh.write(dump(cases[cid]))
    print(f"transitions.py: {len(cases)} cases ({len(changed)} written, {len(stale)} removed)")
    return 0


if __name__ == "__main__":
    sys.exit(main())

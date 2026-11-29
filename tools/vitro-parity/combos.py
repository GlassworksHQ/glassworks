#!/usr/bin/env python3
"""Combinations and real-shaped dashboards for the parity corpus.

What it touches: writes `corpus/x-*.json` and `corpus/r-*.json` in engines/engine-vitro/src/test/parity (and deletes
the ones it wrote before that it no longer makes). No network, no HA, no device.

    python3 tools/vitro-parity/combos.py            write the cases
    python3 tools/vitro-parity/combos.py --check    exit 1 when the committed cases differ from what it makes (CI)
    python3 tools/vitro-parity/combos.py --list     print the case ids
    python3 tools/vitro-parity/combos.py --routes FILE   stamp each case's route from ParityRoutesDumpTest's dump

Why it exists: cards were compared alone. On 2026-11-28 a card that Vitro draws in an island, inside stack-in-card with
card_mod (`ha-card { background: none; border: none; }`), drew as a white card with grey controls where HA draws it
transparent and dark. The 11-26 tablet run had noted "island ha-card: no card background and no rounded corners", and
it stayed a note.

- `x-<container>-<child>-<mod>-<theme>`: every container Vitro handles (vertical-stack, horizontal-stack, grid,
  conditional, stack-in-card, vertical-stack-in-card, layout-card, and a sections grid with no container at all) x a
  native child (a tile) and an island child (Mushroom's lock card, which Vitro hands to an island) x with or without
  card_mod on the child x HA's light and dark theme and a named theme of the home's (Vitro Glass). On the S1.
- `r-<name>`: whole dashboards shaped like real tablet and wall-panel homes (a media cluster in stack-in-card, rooms of
  Mushroom template cards, chips, a to-do list, camera tiles with features, a subview), with made-up entities. On every
  frame. They're for structure, not content.
"""
import argparse
import copy
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import matrix  # noqa: E402
import sweep  # noqa: E402

CORPUS = sweep.CORPUS
MARK = "tools/vitro-parity/combos.py"
E = sweep.E
LIGHT, LOCK = ("light", "on-dimmed"), ("lock", "locked")

# What stack-in-card's own docs and real dashboards put on a card inside it: no background, no border.
CARD_MOD = {"style": "ha-card { background: none; border: none; }"}

CHILDREN = {
    "tile": lambda: ({"type": "tile", "entity": E(*LIGHT)}, [LIGHT]),
    # Mushroom's lock card is a gap in native-options.json: Vitro always hands it to an island.
    "island": lambda: ({"type": "custom:mushroom-lock-card", "entity": E(*LOCK)}, [LOCK]),
}
SIBLING = ({"type": "tile", "entity": E("switch", "on")}, [("switch", "on")])


def contain(kind, child, sibling):
    """[child] in a container of [kind] (with [sibling] next to it where a container holds a list)."""
    if kind == "sections":
        return child
    if kind == "conditional":
        return {"type": "conditional", "conditions": [{"condition": "state", "entity": E("switch", "on"), "state": "on"}], "card": child}
    if kind == "grid":
        return {"type": "grid", "columns": 2, "square": False, "cards": [child, sibling]}
    if kind == "layout-card":
        return {"type": "custom:layout-card", "layout_type": "custom:grid-layout", "layout": {"grid-template-columns": "1fr 1fr"},
                "cards": [child, sibling]}
    if kind in ("stack-in-card", "vertical-stack-in-card"):
        return {"type": f"custom:{kind}", "cards": [child, sibling]}
    return {"type": kind, "cards": [child, sibling]}


CONTAINERS = ["sections", "vertical-stack", "horizontal-stack", "grid", "conditional", "stack-in-card", "vertical-stack-in-card", "layout-card"]


def combo_cases():
    out = {}
    for kind in CONTAINERS:
        for child_id, child in CHILDREN.items():
            for mod in (False, True):
                # HA's default theme dark and light, and a named theme of the home's (a view `theme`): the reported
                # island-in-stack-in-card miss was on a dashboard with a theme of its own
                for theme in ("dark", "light", "glass"):
                    dark = theme != "light"
                    card, pairs = child()
                    card = copy.deepcopy(card)
                    if mod:
                        card["card_mod"] = copy.deepcopy(CARD_MOD)
                    sib, sib_pairs = SIBLING
                    eids, fx = matrix.fixture(pairs + ([("switch", "on")]))
                    cid = f"x-{kind}-{child_id}-{'cardmod' if mod else 'plain'}-{theme}"
                    case = {
                        "title": f"{kind} holding a {'native tile' if child_id == 'tile' else 'card Vitro draws in an island'}"
                                 f"{', card_mod on it' if mod else ''}, {'the Vitro Glass theme' if theme == 'glass' else theme + ' theme'} (combinations)",
                        "generated": MARK, "frames": ["s1"], "dark": dark,
                            **({"theme": "Vitro Glass"} if theme == "glass" else {}),
                            # the island child is drawn for real: Chromium draws its island page over Vitro's render
                        **({"islands": True} if child_id == "island" else {}),
                        "expect": {e: fx["states"][e]["state"] for e in dict.fromkeys(eids)},
                        "card": contain(kind, card, copy.deepcopy(sib)),
                        "fixture": fx,
                    }
                    out[cid] = case
    return out


# ---- real-shaped dashboards

def _t(e, **o):
    return dict({"type": "tile", "entity": e}, **o)


def _room(name, icon, light, temp):
    """A room tile as people build it from Mushroom's template card: its lights' state and its temperature."""
    return {"type": "custom:mushroom-template-card", "primary": name, "icon": icon, "entity": light,
            "secondary": "{{ states('%s') }} °C · {{ 'On' if is_state('%s', 'on') else 'Off' }}" % (temp, light),
            "icon_color": "{{ 'amber' if is_state('%s', 'on') else 'disabled' }}" % light,
            "tap_action": {"action": "navigate", "navigation_path": "/vitro-harness/r-subview-room"}}


def dashboard_cases():
    out = {}

    def add(cid, title, pairs, view, extra=None):
        _, fx = matrix.fixture(pairs)
        if extra:
            for k, v in extra.items():
                if isinstance(v, dict):
                    fx.setdefault(k, {}).update(v)
                else:
                    fx[k] = fx.get(k, []) + v
        out[cid] = {"title": title, "generated": MARK, "view_config": view, "fixture": fx}

    cam_state = {"camera.clarity_hls_1": {"state": "idle", "last_changed": "-2h", "attributes": {
        "friendly_name": "Driveway", "entity_picture": "/local/vitro-harness-fixtures/images/camera.png",
        "frontend_stream_type": "hls", "supported_features": 2}}}
    todo = {"todo.chores": [
        {"uid": "t1", "summary": "Water the plants", "status": "needs_action"},
        {"uid": "t2", "summary": "Take the bins out", "status": "needs_action"},
        {"uid": "t3", "summary": "Descale the kettle", "status": "completed"}]}
    todo_state = {"todo.chores": {"state": "2", "last_changed": "-1h", "attributes": {"friendly_name": "Chores", "supported_features": 15}}}

    home = (matrix.pick("light", "on-dimmed", "on-color", "off") + matrix.pick("sensor", "temperature", "power")
            + matrix.pick("media_player", "playing") + matrix.pick("person", "home") + matrix.pick("weather", "sunny")
            + matrix.pick("switch", "on", "off") + matrix.pick("lock", "locked") + matrix.pick("cover", "open-position")
            + matrix.pick("climate", "heat") + matrix.pick("fan", "on-speed"))
    chips = {"type": "custom:mushroom-chips-card", "chips": [
        {"type": "entity", "entity": E("person", "home")},
        {"type": "weather", "entity": E("weather", "sunny"), "show_conditions": True, "show_temperature": True},
        {"type": "entity", "entity": E("lock", "locked")},
        {"type": "template", "icon": "mdi:flash", "content": "{{ states('%s') | float(0) | round(0) | int }} W" % E("sensor", "power")}]}
    media = {"type": "custom:stack-in-card", "cards": [
        {"type": "media-control", "entity": E("media_player", "playing")},
        {"type": "custom:mushroom-chips-card", "alignment": "center", "chips": [
            {"type": "action", "icon": "mdi:skip-previous"}, {"type": "action", "icon": "mdi:play-pause"}, {"type": "action", "icon": "mdi:skip-next"}]}]}
    rooms = [_room("Kitchen", "mdi:silverware-fork-knife", E("light", "on-dimmed"), E("sensor", "temperature")),
             _room("Lounge", "mdi:sofa", E("light", "on-color"), E("sensor", "temperature")),
             _room("Office", "mdi:desk", E("light", "off"), E("sensor", "temperature"))]

    add("r-tablet-home", "Real-shaped: a tablet home in sections (chips, a stack-in-card media cluster, Mushroom rooms, a to-do list, camera tiles)",
        home, {
            "title": "Home", "type": "sections", "max_columns": 3,
            "sections": [
                {"type": "grid", "cards": [dict(chips, grid_options={"columns": 12}), dict(media, grid_options={"columns": 12})]},
                {"type": "grid", "cards": [{"type": "heading", "heading": "Rooms"}] + [dict(r, grid_options={"columns": 6}) for r in rooms]},
                {"type": "grid", "cards": [
                    {"type": "heading", "heading": "Outside"},
                    {"type": "picture-glance", "title": "Driveway", "camera_image": "camera.clarity_hls_1", "aspect_ratio": "16:9",
                     "entities": [E("light", "on-color")], "grid_options": {"columns": 12}},
                    _t(E("cover", "open-position"), features=[{"type": "cover-open-close"}], features_position="bottom", grid_options={"columns": 12}),
                    {"type": "todo-list", "entity": "todo.chores", "grid_options": {"columns": 12}}]},
            ]}, {"states": dict(cam_state, **todo_state), "todo": todo})

    add("r-wall-panel", "Real-shaped: a wall panel in masonry (a greeting, chips, room stacks, climate and a lights grid)",
        home, {
            "title": "Panel", "path": "panel",
            "cards": [
                {"type": "vertical-stack", "cards": [
                    {"type": "custom:mushroom-title-card", "title": "Good evening", "subtitle": "Everything's quiet"}, chips]},
                {"type": "custom:stack-in-card", "mode": "vertical", "cards": [
                    {"type": "custom:mushroom-template-card", "primary": "Kitchen", "icon": "mdi:silverware-fork-knife", "entity": E("light", "on-dimmed")},
                    {"type": "custom:mushroom-light-card", "entity": E("light", "on-dimmed"), "show_brightness_control": True, "use_light_color": True},
                    {"type": "custom:mushroom-chips-card", "chips": [{"type": "entity", "entity": E("switch", "on")}, {"type": "entity", "entity": E("switch", "off")}]}]},
                {"type": "thermostat", "entity": E("climate", "heat")},
                {"type": "grid", "columns": 3, "square": False, "cards": [
                    {"type": "button", "entity": E("light", "on-dimmed")}, {"type": "button", "entity": E("light", "on-color")},
                    {"type": "button", "entity": E("light", "off")}]},
                {"type": "custom:mushroom-fan-card", "entity": E("fan", "on-speed"), "show_percentage_control": True},
            ]})

    add("r-subview-room", "Real-shaped: a room subview (Mushroom cards, a camera tile with a feature, a to-do list)",
        home, {
            "title": "Lounge", "path": "r-subview-room", "subview": True, "type": "sections", "max_columns": 2,
            "sections": [
                {"type": "grid", "cards": [
                    {"type": "heading", "heading": "Lights"},
                    {"type": "custom:mushroom-light-card", "entity": E("light", "on-color"), "show_brightness_control": True, "use_light_color": True},
                    {"type": "custom:mushroom-light-card", "entity": E("light", "off")},
                    {"type": "custom:mushroom-cover-card", "entity": E("cover", "open-position"), "show_position_control": True}]},
                {"type": "grid", "cards": [
                    {"type": "heading", "heading": "Media"},
                    {"type": "tile", "entity": E("media_player", "playing"), "grid_options": {"columns": 12}},
                    {"type": "todo-list", "entity": "todo.chores", "grid_options": {"columns": 12}}]},
            ]}, {"states": dict(todo_state), "todo": todo})
    return out


def all_cases():
    out = combo_cases()
    out.update(dashboard_cases())
    return out


def dump(case):
    return json.dumps(case, indent=1, ensure_ascii=False) + "\n"


def on_disk():
    out = {}
    for f in sorted(os.listdir(CORPUS)):
        if f.startswith(("x-", "r-")) and f.endswith(".json"):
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
            i = [k for k, _ in items].index("card" if "card" in c else "view_config")
            c.clear()
            c.update(items[:i] + [("route", r)] + items[i:])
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
    cases = with_routes(all_cases(), routes)
    if a.list:
        print("\n".join(cases))
        return 0
    have = on_disk()
    taken = sorted(cid for cid in cases if cid not in have and os.path.exists(os.path.join(CORPUS, cid + ".json")))
    if taken:
        print(f"combos.py: generated id(s) name hand-written cases: {', '.join(taken)}", file=sys.stderr)
        return 1
    stale = sorted(set(have) - set(cases))
    changed = sorted(cid for cid, c in cases.items() if have.get(cid) != dump(c))
    if a.check:
        if stale or changed:
            print(f"combos.py: {len(changed)} case(s) differ, {len(stale)} stale: run python3 tools/vitro-parity/combos.py. "
                  f"{', '.join((changed + stale)[:12])}", file=sys.stderr)
            return 1
        print(f"combos.py: {len(cases)} generated cases match")
        return 0
    for cid in stale:
        os.remove(os.path.join(CORPUS, cid + ".json"))
    for cid in changed:
        with open(os.path.join(CORPUS, cid + ".json"), "w", encoding="utf-8") as fh:
            fh.write(dump(cases[cid]))
    print(f"combos.py: {len(cases)} cases ({len(changed)} written, {len(stale)} removed)")
    return 0


if __name__ == "__main__":
    sys.exit(main())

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
  native child (a tile) and an island child (Mushroom's vacuum card with icon_animation, which Vitro hands to an island) x with or without
  card_mod on the child x HA's light and dark theme and a named theme of the home's (Vitro Glass). On the S1.
- `r-<name>`: whole dashboards shaped like real tablet and wall-panel homes (a media cluster in stack-in-card, rooms of
  Mushroom template cards, chips, a to-do list, camera tiles with features, a subview), with made-up entities. On every
  frame. They're for structure, not content.
- `x-census-<shape>`: the most common card shapes (the keys a config sets, its rows' keys, the cards it nests) among the
  island census's community sample that Vitro draws natively and the corpus had no case for, and the most common ones
  it hands to an island (drawn for real, `"islands": true`), rebuilt with made-up entities (tools/vitro-census/shapes.py
  ranks them). On the S1.
"""
import argparse
import copy
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import matrix  # noqa: E402
import sweep  # noqa: E402

CORPUS = sweep.CORPUS
MARK = "tools/vitro-parity/combos.py"
E = sweep.E
LIGHT, DOCKED = ("light", "on-dimmed"), ("vacuum", "docked")

# What stack-in-card's own docs and real dashboards put on a card inside it: no background, no border.
CARD_MOD = {"style": "ha-card { background: none; border: none; }"}

CHILDREN = {
    "tile": lambda: ({"type": "tile", "entity": E(*LIGHT)}, [LIGHT]),
    # Mushroom's vacuum card with `collapsible_controls: true`, an option that card doesn't have, so native-options.json
    # doesn't list it: Vitro hands it to an island, and Mushroom draws the card as without it. (Until Vitro drew them
    # natively, this was Mushroom's lock card, then its media player card, then this card's `icon_animation`.)
    "island": lambda: ({"type": "custom:mushroom-vacuum-card", "entity": E(*DOCKED), "collapsible_controls": True}, [DOCKED]),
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
                    {"type": "todo-list", "entity": "todo.chores", "item_tap_action": "toggle", "grid_options": {"columns": 12}}]},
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
                    {"type": "todo-list", "entity": "todo.chores", "item_tap_action": "toggle", "grid_options": {"columns": 12}}]},
            ]}, {"states": dict(todo_state), "todo": todo})
    return out


# ---- the census's most common card shapes

# Why: real dashboards combine options, nest cards and theme them in ways one option at a time doesn't reach (a Mushroom
# template card with no icon, an island in a stack-in-card that ignored card_mod). These are the most common card
# shapes in the island census's community sample (tools/vitro-census) that Vitro draws natively and the corpus had no
# case for, rebuilt with the matrix's made-up entities: how they were picked, and the counts, are in
# docs/research/vitro-device-parity.md#cases-from-the-census-samples-common-shapes-2026-12-02.

# Made-up helpers and a camera for the shapes whose rows are helpers or a camera. Each helper sits on one made-up
# device, as the matrix's entities do (`np: device`): (state, attributes, last_changed, name).
HELPER_DEVICE = "House"
HELPERS = {
    "input_boolean.house_guest_mode": ("on", {"icon": "mdi:account-multiple"}, "-2h", "Guest Mode"),
    "input_boolean.house_quiet_hours": ("on", {"icon": "mdi:volume-off"}, "-50m", "Quiet Hours"),
    "input_boolean.house_vacation_mode": ("off", {"icon": "mdi:airplane"}, "-3d", "Vacation Mode"),
    "input_boolean.house_night_mode": ("off", {"icon": "mdi:weather-night"}, "-9h", "Night Mode"),
    "input_number.house_target_humidity": ("45.0", {"initial": None, "editable": True, "min": 30.0, "max": 70.0, "step": 1.0,
                                                    "mode": "slider", "unit_of_measurement": "%", "icon": "mdi:water-percent"}, "-1d", "Target Humidity"),
    "input_number.house_boost_minutes": ("20.0", {"initial": None, "editable": True, "min": 0.0, "max": 120.0, "step": 5.0,
                                                  "mode": "box", "unit_of_measurement": "min", "icon": "mdi:timer-outline"}, "-4h", "Boost Minutes"),
    "script.house_good_night": ("off", {"last_triggered": "@-1d", "mode": "single", "current": 0, "icon": "mdi:weather-night"}, "-1d", "Good Night"),
    "script.house_movie_time": ("off", {"last_triggered": "@-2d", "mode": "single", "current": 0, "icon": "mdi:movie-open"}, "-2d", "Movie Time"),
    "script.house_morning": ("off", {"last_triggered": "@-14h", "mode": "single", "current": 0, "icon": "mdi:weather-sunset-up"}, "-14h", "Morning"),
    "sensor.house_humidity": ("72", {"state_class": "measurement", "unit_of_measurement": "%", "device_class": "humidity"}, "-3m", "Humidity"),
    "sensor.house_watering_minutes": ("14", {"state_class": "measurement", "unit_of_measurement": "min", "icon": "mdi:sprinkler"}, "-5h", "Watering Minutes"),
}
# The apexcharts-card shapes' series (power, price, network, voltage and per-room energy sensors), on the same House
# device. A graphed one gets a history series (_wave), which sets its state.
_W = {"state_class": "measurement", "unit_of_measurement": "W", "device_class": "power"}
_KWH = {"state_class": "total_increasing", "unit_of_measurement": "kWh", "device_class": "energy"}
_V = {"state_class": "measurement", "unit_of_measurement": "V", "device_class": "voltage"}
_MBIT = {"state_class": "measurement", "unit_of_measurement": "Mbit/s", "device_class": "data_rate"}
HELPERS.update({
    "sensor.house_solar_power": ("0", dict(_W), "-1m", "Solar Power"),
    "sensor.house_grid_power": ("0", dict(_W), "-1m", "Grid Power"),
    "sensor.house_battery_power": ("0", dict(_W), "-1m", "Battery Power"),
    "sensor.house_heat_pump_power": ("0", dict(_W), "-1m", "Heat Pump Power"),
    "sensor.house_download_speed": ("0", dict(_MBIT), "-1m", "Download Speed"),
    "sensor.house_upload_speed": ("0", dict(_MBIT), "-1m", "Upload Speed"),
    "sensor.house_phase_1_voltage": ("231.4", dict(_V), "-1m", "Phase 1 Voltage"),
    "sensor.house_phase_2_voltage": ("229.8", dict(_V), "-1m", "Phase 2 Voltage"),
    "sensor.house_phase_3_voltage": ("233.1", dict(_V), "-1m", "Phase 3 Voltage"),
    "sensor.house_kitchen_energy": ("3.42", dict(_KWH), "-4m", "Kitchen Energy"),
    "sensor.house_laundry_energy": ("2.17", dict(_KWH), "-9m", "Laundry Energy"),
    "sensor.house_office_energy": ("1.36", dict(_KWH), "-6m", "Office Energy"),
    "sensor.house_heating_energy": ("6.85", dict(_KWH), "-2m", "Heating Energy"),
    "sensor.house_lighting_energy": ("0.94", dict(_KWH), "-12m", "Lighting Energy"),
})
CAMERA = "camera.porch"
CAMERA_STATE = {"state": "idle", "last_changed": "-6h", "attributes": {
    "friendly_name": "Porch Camera", "supported_features": 0, "entity_picture": "/local/vitro-harness-fixtures/images/camera.png"}}


def _census_fixture(pairs, helpers=(), camera=False):
    """The matrix's entities for [pairs], with the named helpers (on the made-up House device) and the camera."""
    _, fx = matrix.fixture(pairs)
    for eid in helpers:
        state, attrs, changed, name = HELPERS[eid]
        domain = eid.split(".")[0]
        fx.setdefault("states", {})[eid] = {"state": state, "last_changed": changed, "attributes": dict(
            {k: v for k, v in attrs.items() if v is not None}, friendly_name=f"{HELPER_DEVICE} {name}")}
        fx.setdefault("entities", []).append({"ei": eid, "pl": domain if domain.startswith("input_") or domain == "script" else "demo",
                                              "di": "dev-house", "en": name, "np": "device"})
        if not any(d["id"] == "dev-house" for d in fx.get("devices", [])):
            fx.setdefault("devices", []).append({"id": "dev-house", "name": HELPER_DEVICE})
    if camera:
        fx.setdefault("states", {})[CAMERA] = copy.deepcopy(CAMERA_STATE)
    return fx


L_DIM, L_COLOR, L_OFF, L_CT = E("light", "on-dimmed"), E("light", "on-color"), E("light", "off"), E("light", "on-ct")
S_ON, S_OFF, S_OUTLET = E("switch", "on"), E("switch", "off"), E("switch", "outlet-on")
TEMP, POWER, BATTERY, NO_UNIT = E("sensor", "temperature"), E("sensor", "power"), E("sensor", "battery-low"), E("sensor", "no-unit")
CLIMATE = E("climate", "heat")
MOTION, DOOR_OPEN, DOOR_SHUT = E("binary_sensor", "motion"), E("binary_sensor", "door-open"), E("binary_sensor", "door-closed")
GUEST, QUIET, VACATION, NIGHT = (f"input_boolean.house_{x}" for x in ("guest_mode", "quiet_hours", "vacation_mode", "night_mode"))
HUMIDITY_TARGET, BOOST = "input_number.house_target_humidity", "input_number.house_boost_minutes"
HUMIDITY = "sensor.house_humidity"
WATERING = "sensor.house_watering_minutes"
MOVIE, MORNING, GOOD_NIGHT = "script.house_movie_time", "script.house_morning", "script.house_good_night"
LOCKED, UNLOCKED = E("lock", "locked"), E("lock", "unlocked")
FAN = E("fan", "on-speed")
WEATHER = E("weather", "sunny")
MP_PLAYING, MP_PAUSED, MP_IDLE = E("media_player", "playing"), E("media_player", "paused"), E("media_player", "idle")

# Rebuilt card_mod sheets, in the forms the sample's shapes use: a stripe on ha-card, a header strip, a card stripped of
# its border and shadow, an alert tint, and a sheet with a template in it.
MOD_STRIPE = {"style": "ha-card { border-left: 4px solid var(--primary-color); }\n"}
MOD_HEADER = {"style": "ha-card {\n  background: var(--secondary-background-color);\n  border-left: 4px solid var(--accent-color);\n"
                       "  padding: 4px 12px;\n  font-size: 13px;\n  font-weight: bold;\n  margin-bottom: 0;\n}\n"}
MOD_FLUSH = {"style": "ha-card { margin-top: 0; }\n"}
MOD_BARE = {"style": "ha-card {\n  box-shadow: none;\n  border: none;\n}\n"}
MOD_ALERT = {"style": "ha-card {\n  background: rgba(219, 68, 55, 0.15);\n  border: 2px solid #db4437;\n}\n"}
MOD_TEMPLATE = {"style": "ha-card {\n  {% set t = states('" + TEMP + "') | float(0) %}\n"
                         "  {% if t < 18 %}background: rgba(33, 150, 243, 0.15);{% elif t > 24 %}background: rgba(255, 152, 0, 0.15);"
                         "{% endif %}\n}\n"}


def _named(*rows):
    return [{"entity": e, "name": n} for e, n in rows]


def _glance_block(heading, target, current):
    """A card_mod header (markdown) over a two-column glance with card_mod, in a vertical stack."""
    return {"type": "vertical-stack", "cards": [
        {"type": "markdown", "content": f"**{heading}**", "card_mod": copy.deepcopy(MOD_HEADER)},
        {"type": "glance", "show_name": True, "show_state": True, "columns": 2,
         "entities": _named((target, "Target"), (current, "Now")), "card_mod": copy.deepcopy(MOD_FLUSH)}]}


def _timeline(fx, eid, *steps):
    """Step history [(offset, state)] (oldest first) for one of [fx]'s entities, its state set to the last step as
    `fakehome.py sync` writes it (seconds from now)."""
    fx.setdefault("history", {})[eid] = {"steps": [list(x) for x in steps]}
    fx["states"][eid]["state"] = steps[-1][1]
    fx["states"][eid]["last_changed"] = _seconds(steps[-1][0])
    return fx


def _seconds(spec):
    """'-2h30m' in seconds, as the fake HA reads a fixture's times."""
    sign, rest = (-1, spec[1:]) if spec.startswith("-") else (1, spec.lstrip("+"))
    units = {"s": 1, "m": 60, "h": 3600, "d": 86400}
    return sign * sum(int(n) * units[u] for n, u in re.findall(r"(\d+)([smhd])", rest))


def _hand(case_id, **card):
    """A hand-written case's card (with [card]'s options over it) and its fixture: the graph cards' history."""
    base, fx, _ = sweep.hand(case_id)
    return dict(base, **card), copy.deepcopy(fx)


# (case id, the sample's configs with this shape that Vitro draws natively, the dashboards they come from, what the
# shape is, card, fixture). Every shape with 6 or more such configs, the 5-config shapes from 2 or more dashboards, and
# the most common grid shape (4) so a grid is among the nestings.
def census_shapes():
    return [
        ("tile-color-icon-name", 26, 1, "a tile with its own name, icon and color",
         {"type": "tile", "entity": CLIMATE, "name": "Heating", "icon": "mdi:thermostat", "color": "cyan"},
         _census_fixture([("climate", "heat")])),
        ("entities-rows-no-header-toggle", 21, 3, "an entities card of entity rows, header toggle off, no title",
         {"type": "entities", "show_header_toggle": False, "entities": [{"entity": TEMP}, {"entity": POWER}]},
         _census_fixture([("sensor", "temperature"), ("sensor", "power")])),
        ("entity-button-icon-name", 18, 3, "the legacy entity-button for a script, with its own name and icon",
         {"type": "entity-button", "name": "Good Night", "icon": "mdi:weather-night", "entity": "script.house_good_night"},
         _census_fixture([], ["script.house_good_night"])),
        ("vertical-stack-markdown-glance-cardmod", 16, 1, "a vertical stack of a card_mod header (markdown) over a two-column glance with card_mod",
         _glance_block("Humidity", HUMIDITY_TARGET, HUMIDITY),
         _census_fixture([], [HUMIDITY_TARGET, HUMIDITY])),
        ("picture-entity-camera-bare", 15, 1, "a camera's picture-entity with its name and state hidden",
         {"type": "picture-entity", "show_state": False, "show_name": False, "entity": CAMERA, "camera_image": CAMERA},
         _census_fixture([], camera=True)),
        ("tile-icon-name", 13, 2, "a tile with its own name and icon",
         {"type": "tile", "entity": S_ON, "name": "Sofa lamp", "icon": "mdi:sofa-outline"},
         _census_fixture([("switch", "on")])),
        ("entities-ids-titled-no-header-toggle", 13, 6, "an entities card of entity ids with a title, header toggle off",
         {"type": "entities", "title": "Lights", "show_header_toggle": False, "entities": [L_DIM, L_OFF, S_ON]},
         _census_fixture([("light", "on-dimmed"), ("light", "off"), ("switch", "on")])),
        ("picture-entity-camera-no-state", 13, 1, "a camera's picture-entity with its state hidden",
         {"type": "picture-entity", "show_state": False, "entity": CAMERA, "camera_image": CAMERA},
         _census_fixture([], camera=True)),
        ("glance-icons-titled-no-state", 13, 2, "a titled glance of switches with their own names and icons, states hidden",
         {"type": "glance", "title": "Patio", "show_state": False, "entities": [
             {"entity": S_ON, "name": "Heater", "icon": "mdi:radiator"}, {"entity": S_OFF, "name": "Fountain", "icon": "mdi:fountain"},
             {"entity": S_OUTLET, "name": "String lights", "icon": "mdi:string-lights"}]},
         _census_fixture([("switch", "on"), ("switch", "off"), ("switch", "outlet-on")])),
        ("entities-sections-full-width", 12, 1, "a titled entities card of named toggles, header toggle off, a full-width row in a section",
         {"type": "entities", "title": "Away", "show_header_toggle": False,
          "entities": _named((VACATION, "Vacation mode while everyone is away"), (NIGHT, "Night mode"), (GUEST, "Guests staying")),
          "grid_options": {"columns": "full", "rows": "auto"}},
         _census_fixture([], [VACATION, NIGHT, GUEST])),
        ("button-no-entity-grid", 12, 1, "a button with no entity, its own name and icon, state hidden, 6 by 2 in a section",
         {"type": "button", "name": "Energy", "icon": "mdi:lightning-bolt", "show_state": False, "grid_options": {"columns": 6, "rows": 2}},
         {"states": {}}),
        ("light-icon-name", 12, 2, "the light card with its own name and icon",
         {"type": "light", "name": "Sofa", "icon": "mdi:sofa", "entity": L_DIM},
         _census_fixture([("light", "on-dimmed")])),
        ("glance-cardmod-columns-no-icons", 11, 1, "a four-column glance of named sensors without icons, card_mod taking its border and shadow",
         {"type": "glance", "card_mod": copy.deepcopy(MOD_BARE), "columns": 4, "show_icon": False,
          "entities": _named((TEMP, "Inside"), (HUMIDITY, "Humidity"), (POWER, "Load"), (BATTERY, "Remote"))},
         _census_fixture([("sensor", "temperature"), ("sensor", "power"), ("sensor", "battery-low")], [HUMIDITY])),
        ("markdown-titled-sections-full-width", 11, 1, "a titled markdown card with headings, a list and a table, a full-width row in a section",
         {"type": "markdown", "title": "House notes", "grid_options": {"columns": "full", "rows": "auto"}, "content":
             "## This week\n\n- Bins out on **Tuesday**\n- Window cleaner on Thursday morning\n- Filter change due\n\n"
             "### Heating\n\n| Room | Target |\n|---|---|\n| Lounge | 21 °C |\n| Bedroom | 18 °C |\n\n"
             "Inside it's {{ states('" + TEMP + "') }} °C."},
         _census_fixture([("sensor", "temperature")])),
        ("entities-named-rows-no-header-toggle", 10, 5, "an entities card of named sensor rows, header toggle off, no title",
         {"type": "entities", "show_header_toggle": False, "entities": _named((TEMP, "Inside"), (HUMIDITY, "Humidity"), (POWER, "Load"), (BATTERY, "Remote"))},
         _census_fixture([("sensor", "temperature"), ("sensor", "power"), ("sensor", "battery-low")], [HUMIDITY])),
        ("entities-rows-titled", 10, 4, "a titled entities card of sensor rows",
         {"type": "entities", "title": "Energy and climate", "entities": [{"entity": e} for e in (TEMP, POWER, BATTERY, NO_UNIT)]},
         _census_fixture([("sensor", "temperature"), ("sensor", "power"), ("sensor", "battery-low"), ("sensor", "no-unit")])),
        ("glance-icons-titled", 10, 1, "a titled glance of binary sensors and a sensor with their own names and icons",
         {"type": "glance", "title": "Downstairs", "entities": [
             {"entity": MOTION, "icon": "mdi:run-fast", "name": "Motion"}, {"entity": DOOR_SHUT, "icon": "mdi:door-closed", "name": "Back"},
             {"entity": DOOR_OPEN, "icon": "mdi:door-open", "name": "Garage"}, {"entity": TEMP, "icon": "mdi:thermometer", "name": "Temperature"}]},
         _census_fixture([("binary_sensor", "motion"), ("binary_sensor", "door-closed"), ("binary_sensor", "door-open"), ("sensor", "temperature")])),
        ("entities-last-changed-state-color", 9, 1, "an entities card whose rows show when they last changed, in state colors, header toggle off",
         {"type": "entities", "show_header_toggle": False, "entities": [
             {"entity": DOOR_OPEN, "secondary_info": "last-changed", "state_color": True}, {"entity": S_ON, "secondary_info": "last-changed", "state_color": True}]},
         _census_fixture([("binary_sensor", "door-open"), ("switch", "on")])),
        ("picture-entity-camera-named-no-state", 9, 1, "a camera's picture-entity with its own name, state hidden",
         {"type": "picture-entity", "name": "Porch", "show_state": False, "entity": CAMERA, "camera_image": CAMERA},
         _census_fixture([], camera=True)),
        ("picture-entity-camera", 9, 3, "a camera's picture-entity with nothing else set",
         {"type": "picture-entity", "entity": CAMERA},
         _census_fixture([], camera=True)),
        ("entities-rows-titled-no-header-toggle", 8, 3, "a titled entities card of toggle rows, header toggle off",
         {"type": "entities", "title": "Modes", "show_header_toggle": False, "entities": [{"entity": e} for e in (GUEST, QUIET, VACATION, NIGHT)]},
         _census_fixture([], [GUEST, QUIET, VACATION, NIGHT])),
        ("tile-visibility", 8, 1, "a light tile with two visibility conditions that both hold",
         {"type": "tile", "entity": L_DIM, "visibility": [
             {"condition": "state", "entity": GUEST, "state": "on"}, {"condition": "state", "entity": L_DIM, "state_not": "unavailable"}]},
         _census_fixture([("light", "on-dimmed")], [GUEST])),
        ("entities-named-rows-cardmod", 8, 1, "an entities card of named helper rows (toggles, a slider, a box) with a card_mod stripe",
         {"type": "entities", "entities": _named((GUEST, "Guests"), (HUMIDITY_TARGET, "Target humidity"), (QUIET, "Quiet"), (BOOST, "Boost for")),
          "card_mod": copy.deepcopy(MOD_STRIPE)},
         _census_fixture([], [GUEST, HUMIDITY_TARGET, QUIET, BOOST])),
        ("mushroom-template-vertical-fill", 8, 1, "a vertical Mushroom template card that fills its slot, with a colored icon and template text",
         {"type": "custom:mushroom-template-card", "primary": "{{ states('" + E("weather", "sunny") + "') | title }}",
          "secondary": "{{ state_attr('" + E("weather", "sunny") + "', 'temperature') }} °C outside", "icon": "mdi:weather-partly-cloudy",
          "icon_color": "blue", "layout": "vertical", "fill_container": True},
         _census_fixture([("weather", "sunny")])),
        ("entities-named-rows-titled-no-header-toggle", 7, 5, "a titled entities card of named switch rows, header toggle off",
         {"type": "entities", "title": "Outlets", "show_header_toggle": False, "entities": _named((S_ON, "Heater"), (S_OFF, "Fountain"), (S_OUTLET, "Lights"))},
         _census_fixture([("switch", "on"), ("switch", "off"), ("switch", "outlet-on")])),
        ("history-graph-timeline-48h-sections-full-width", 6, 1, "a titled two-day history graph of named toggles, a full-width row in a section",
         {"type": "history-graph", "title": "Modes, last two days", "hours_to_show": 48, "grid_options": {"columns": "full", "rows": "auto"},
          "entities": _named((GUEST, "Guests"), (QUIET, "Quiet hours"), (NIGHT, "Night"))},
         _timeline(_timeline(_timeline(_census_fixture([], [GUEST, QUIET, NIGHT]),
                                       GUEST, ("-48h", "off"), ("-30h", "on"), ("-26h", "off"), ("-2h", "on")),
                             QUIET, ("-48h", "on"), ("-41h", "off"), ("-27h", "on"), ("-17h", "off"), ("-50m", "on")),
                   NIGHT, ("-48h", "off"), ("-34h", "on"), ("-25h", "off"), ("-15h", "on"), ("-9h", "off"))),
        ("bubble-button-switch-attribute", 6, 1, "a Bubble Card switch button showing its state and an attribute, with an empty button_action",
         {"type": "custom:bubble-card", "card_type": "button", "button_type": "switch", "entity": S_ON, "name": "Patio heater",
          "show_state": True, "show_attribute": True, "attribute": "friendly_name", "button_action": {}},
         _census_fixture([("switch", "on")])),
        ("horizontal-stack-of-vertical-stacks", 6, 1, "a horizontal stack of two vertical stacks, each a card_mod header over a card_mod glance",
         {"type": "horizontal-stack", "cards": [_glance_block("Humidity", HUMIDITY_TARGET, HUMIDITY), _glance_block("Boost", BOOST, POWER)]},
         _census_fixture([("sensor", "power")], [HUMIDITY_TARGET, HUMIDITY, BOOST])),
        ("entities-icon-name-rows-titled-no-header-toggle", 6, 2, "a titled entities card of switches with their own names and icons, header toggle off",
         {"type": "entities", "title": "Network", "show_header_toggle": False, "entities": [
             {"entity": S_ON, "name": "Access point", "icon": "mdi:access-point"}, {"entity": S_OFF, "name": "Guest network", "icon": "mdi:wifi"},
             {"entity": S_OUTLET, "name": "Switch", "icon": "mdi:ethernet"}]},
         _census_fixture([("switch", "on"), ("switch", "off"), ("switch", "outlet-on")])),
        ("mushroom-template-cardmod-color-vertical", 6, 1, "a vertical Mushroom template card whose color and card_mod sheet are templates, features at the bottom",
         {"type": "custom:mushroom-template-card", "primary": "Lounge", "vertical": True, "icon": "mdi:thermometer",
          "secondary": "{{ states('" + TEMP + "') }} °C", "features_position": "bottom",
          "color": "{% set t = states('" + TEMP + "') | float(0) %}{% if t < 18 %}blue{% elif t > 24 %}orange{% else %}green{% endif %}",
          "card_mod": copy.deepcopy(MOD_TEMPLATE)},
         _census_fixture([("sensor", "temperature")])),
        ("history-graph-named-titled-24h", 5, 3, "a titled one-day history graph of two named sensors",
         *_hand("history-graph-two", title="Pressure today", hours_to_show=24)),
        ("sensor-graph-detail-24h", 5, 2, "a sensor card's line graph with its own name, the finer detail and one day shown",
         *_hand("sensor-graph", name="Barometer", graph="line", detail=2, hours_to_show=24)),
        ("heading-title-icon", 5, 2, "a heading in the title style with an icon",
         {"type": "heading", "heading": "Around the house", "heading_style": "title", "icon": "mdi:compass-outline"},
         {"states": {}}),
        ("auto-entities-glob-titled", 5, 2, "auto-entities by an entity id pattern into a titled entities card, header toggle off",
         {"type": "custom:auto-entities", "card": {"type": "entities", "title": "Sensors", "show_header_toggle": False},
          "filter": {"include": [{"entity_id": "sensor.*"}]}},
         _census_fixture([("sensor", "temperature"), ("sensor", "power"), ("sensor", "battery-low")])),
        ("horizontal-stack-lights-icon-name", 5, 2, "a horizontal stack of two light cards, each with its own name and icon",
         {"type": "horizontal-stack", "cards": [{"type": "light", "name": "Sofa", "icon": "mdi:sofa", "entity": L_DIM},
                                                {"type": "light", "name": "Dining table", "icon": "mdi:silverware-fork-knife", "entity": L_CT}]},
         _census_fixture([("light", "on-dimmed"), ("light", "on-ct")])),
        ("horizontal-stack-lights", 5, 2, "a horizontal stack of two light cards with nothing else set",
         {"type": "horizontal-stack", "cards": [{"type": "light", "entity": L_COLOR}, {"type": "light", "entity": L_OFF}]},
         _census_fixture([("light", "on-color"), ("light", "off")])),
        ("conditional-mushroom-template-cardmod", 5, 2, "a conditional card on a toggle holding a Mushroom template card with a card_mod alert tint",
         {"type": "conditional", "conditions": [{"condition": "state", "entity": GUEST, "state": "on"}], "card": {
             "type": "custom:mushroom-template-card", "primary": "Guests are staying", "secondary": "The alarm stays off at night",
             "icon": "mdi:shield-off", "icon_color": "red", "card_mod": copy.deepcopy(MOD_ALERT)}},
         _census_fixture([], [GUEST])),
        ("grid-tiles-color-icon-name", 4, 1, "a two-column grid of sensor tiles, each with its own name, icon and color",
         {"type": "grid", "columns": 2, "square": False, "cards": [
             {"type": "tile", "entity": TEMP, "name": "Lounge", "icon": "mdi:thermometer", "color": "orange"},
             {"type": "tile", "entity": HUMIDITY, "name": "Humidity", "icon": "mdi:water-percent", "color": "cyan"},
             {"type": "tile", "entity": POWER, "name": "Workshop", "icon": "mdi:flash", "color": "amber"},
             {"type": "tile", "entity": BATTERY, "name": "Plant sensor", "icon": "mdi:sprout", "color": "light-green"}]},
         _census_fixture([("sensor", "temperature"), ("sensor", "power"), ("sensor", "battery-low")], [HUMIDITY])),
    ] + census_shapes_2()


# The next tier (docs/research/vitro-device-parity.md#the-census-samples-next-tier-and-its-island-shapes-2026-12-02):
# every remaining native shape with 3 to 5 configs seen in 2 or more dashboards.
def census_shapes_2():
    return [
        ("entities-icon-name-rows-titled", 4, 2, "a titled entities card of toggles with their own names and icons",
         {"type": "entities", "title": "Overrides", "entities": [
             {"entity": GUEST, "name": "Guest room in use", "icon": "mdi:bed"},
             {"entity": QUIET, "name": "Heating held by hand", "icon": "mdi:hand-back-right"},
             {"entity": VACATION, "name": "Ignore the window sensors", "icon": "mdi:thermometer-off"}]},
         _census_fixture([], [GUEST, QUIET, VACATION])),
        ("glance-icons-named", 4, 3, "a glance of two locks and a door with their own names and icons",
         {"type": "glance", "entities": [
             {"entity": LOCKED, "name": "Front", "icon": "mdi:door-closed-lock"}, {"entity": UNLOCKED, "name": "Side gate", "icon": "mdi:gate"},
             {"entity": DOOR_SHUT, "name": "Back", "icon": "mdi:door"}]},
         _census_fixture([("lock", "locked"), ("lock", "unlocked"), ("binary_sensor", "door-closed")])),
        ("glance-rows-titled", 4, 2, "a titled glance of a light, a fan and a switch as entity rows",
         {"type": "glance", "title": "Upstairs", "entities": [{"entity": L_DIM}, {"entity": L_OFF}, {"entity": FAN}, {"entity": S_ON}]},
         _census_fixture([("light", "on-dimmed"), ("light", "off"), ("fan", "on-speed"), ("switch", "on")])),
        ("horizontal-stack-entity-buttons-icon-name", 4, 2, "a horizontal stack of three legacy entity-buttons for scripts, each with its own name and icon",
         {"type": "horizontal-stack", "cards": [
             {"type": "entity-button", "entity": MOVIE, "name": "Movie", "icon": "mdi:television-play"},
             {"type": "entity-button", "entity": MORNING, "name": "Morning", "icon": "mdi:coffee"},
             {"type": "entity-button", "entity": GOOD_NIGHT, "name": "Night", "icon": "mdi:power-sleep"}]},
         _census_fixture([], [MOVIE, MORNING, GOOD_NIGHT])),
        ("picture-glance-camera-ids-titled", 4, 2, "a titled picture-glance on a camera's still with three entity ids",
         {"type": "picture-glance", "title": "Front door", "entities": [DOOR_OPEN, MOTION, TEMP], "camera_image": CAMERA},
         _census_fixture([("binary_sensor", "door-open"), ("binary_sensor", "motion"), ("sensor", "temperature")], camera=True)),
        ("entity-icon-name", 4, 2, "the entity card for a sensor with its own name and icon",
         {"type": "entity", "entity": TEMP, "name": "Outside", "icon": "mdi:sun-thermometer"},
         _census_fixture([("sensor", "temperature")])),
        ("markdown-sections-full-width", 3, 2, "a markdown card of short paragraphs and a template, a full-width row in a section",
         {"type": "markdown", "grid_options": {"columns": "full"}, "content":
             "**Now:** solar, the grid meter and the home battery.\n\n**Next:** the car charger and the heat pump.\n\n"
             "The house draws {{ states('" + POWER + "') }} W right now."},
         _census_fixture([("sensor", "power")])),
        ("sensor-graph-line", 3, 3, "a sensor card's line graph with nothing else set",
         *(lambda c, fx: ({"type": "sensor", "entity": c["entity"], "graph": "line"}, fx))(*_hand("sensor-graph"))),
        ("auto-entities-include-sorted-titled", 3, 2, "auto-entities by two entity id patterns, sorted by name, into a titled entities card, header toggle off",
         {"type": "custom:auto-entities", "card": {"type": "entities", "show_header_toggle": False, "title": "House"},
          "filter": {"include": [{"entity_id": "input_boolean.house_*"}, {"entity_id": "script.house_*"}]}, "sort": {"method": "name"}},
         _census_fixture([], [VACATION, GUEST, GOOD_NIGHT, NIGHT, QUIET])),
        ("bubble-separator-name", 3, 2, "a Bubble Card separator with only a name",
         {"type": "custom:bubble-card", "card_type": "separator", "name": "Today and tomorrow"},
         {"states": {}}),
    ]


# ---- the census's most common island shapes

# Why: the cards Vitro hands to its island web view are where island integration breaks: the island's size and slot,
# card_mod reaching into the card, HA's variables and themes. These are the most common shapes in the same sample that
# the strict rule sends to an island and the harness can draw (Mushroom with card_mod, mini-graph-card,
# mini-media-player, bar-card, Bubble Card): every shape with 6 or more configs, and the one with 3 or more from 2 or
# more dashboards. Each case draws its islands for real (`"islands": true`). Each rebuilt card_mod sheet keeps the part
# that sends the sample's card to an island (a selector inside the card, a left border on a Mushroom card).

MOD_NAV = {"style": "ha-card { background: transparent !important; border: none !important; box-shadow: none !important; "
                    "padding: 8px 2px !important; }\n"
                    "mushroom-shape-icon { --shape-color: transparent !important; --icon-color: var(--primary-color) !important; "
                    "--icon-size: 24px !important; }\n"
                    "mushroom-state-info { text-align: center !important; }\n"
                    ".container .primary { color: var(--primary-color) !important; font-size: 11px !important; font-weight: 500 !important; "
                    "line-height: 1.2 !important; }\n"}
MOD_NAV_MUTED = {"style": MOD_NAV["style"].replace("var(--primary-color)", "var(--secondary-text-color)")}
MOD_STAT = {"style": "ha-card {\n  background: var(--card-background-color) !important;\n  border: 1px solid var(--divider-color) !important;\n"
                     "  border-radius: 16px !important;\n  box-shadow: none !important;\n  padding: 16px !important;\n}\n"
                     "mushroom-shape-icon { display: none !important; }\n"
                     "mushroom-state-info { padding-left: 0 !important; width: 100% !important; }\n"
                     "mushroom-state-info > div {\n  display: flex !important;\n  flex-direction: column-reverse !important;\n  gap: 6px !important;\n}\n"
                     ".container .primary {\n  font-size: 28px !important;\n  font-weight: 400 !important;\n  line-height: 1 !important;\n"
                     "  white-space: normal !important;\n}\n"
                     ".container .secondary {\n  font-size: 11px !important;\n  font-weight: 500 !important;\n  letter-spacing: 0.08em !important;\n"
                     "  text-transform: uppercase !important;\n}\n"}
MOD_TINT_STRIPE = {"style": "ha-card {\nbackground: var(--secondary-background-color);\nborder-left: 4px solid var(--accent-color);\n}\n"}
MOD_TINT_HEADER = {"style": "ha-card {\nbackground: var(--secondary-background-color);\nborder-left: 4px solid var(--accent-color);\npadding: 4px 8px;\n}\n"}
MOD_TITLE = {"style": "ha-card {\n  background: transparent !important;\n  border: none !important;\n  box-shadow: none !important;\n"
                      "  padding: 12px 4px 4px !important;\n}\n.header { padding: 0 !important; }\n"
                      ".title {\n  font-weight: 400 !important;\n  font-size: 24px !important;\n  letter-spacing: -0.01em !important;\n"
                      "  color: var(--primary-text-color) !important;\n  margin: 0 !important;\n}\n"}
MOD_TITLE_SUB = {"style": "ha-card {\n  background: transparent !important;\n  border: none !important;\n  box-shadow: none !important;\n"
                          "  padding: 16px 4px 12px !important;\n}\n.header { padding: 0 !important; gap: 4px !important; }\n"
                          ".title {\n  font-weight: 400 !important;\n  font-size: clamp(30px, 6vw, 44px) !important;\n  line-height: 1.05 !important;\n"
                          "  margin: 0 !important;\n}\n"
                          ".subtitle {\n  font-size: 14px !important;\n  color: var(--secondary-text-color) !important;\n  line-height: 1.5 !important;\n"
                          "  margin: 0 !important;\n}\n"}
MOD_NAV_BAR = {"style": ":host {\n  display: block;\n  margin-top: 16px;\n  background: rgba(30, 30, 30, 0.85);\n"
                        "  border: 1px solid var(--divider-color);\n  border-radius: 20px;\n  padding: 4px 6px;\n}\n"}
MOD_ALERT_INNER = {"style": "ha-card {\n  background: rgba(200, 100, 60, 0.15) !important;\n  border: 1px solid var(--primary-color) !important;\n"
                            "  border-radius: 16px !important;\n  box-shadow: none !important;\n}\n"
                            ".container .primary {\n  font-size: 18px !important;\n}\n"}
MOD_GRAPH = {"style": ".state {\n  flex-wrap: wrap !important;\n}\n.state__uom {\n  overflow: unset !important;\n}\n"
                      "ha-card {\n  --ha-card-background: rgba(80, 80, 80, 0.06);\n}\n"}


def _nav(name, icon, mod):
    return {"type": "custom:mushroom-template-card", "primary": name, "icon": icon, "layout": "vertical", "card_mod": copy.deepcopy(mod)}


def _wave(fx, eid, lo, hi, period="24h", step="10m", decimals=1, phase=0.0):
    """A smooth history for [eid], its state put where the wave is at the home's now, as `fakehome.py sync` writes it
    (one timeline: the card's state and its graph's last point agree)."""
    fx.setdefault("history", {})[eid] = {"wave": {"min": lo, "max": hi, "period": period, "step": step, "decimals": decimals, "phase": phase}}
    import fakehome  # noqa: PLC0415  (the fake HA's own series; only these cases need it)
    with open(os.path.join(os.path.dirname(CORPUS), "home.json"), encoding="utf-8") as fh:
        fakehome.set_home(json.load(fh))
    s = fakehome.Series(eid, fx["history"][eid])
    fx["states"][eid]["state"] = s.value(fakehome.NOW)
    fx["states"][eid]["last_changed"] = round(s.last_change(fakehome.NOW) - fakehome.NOW)
    return fx


def _attrs(fx, eid, **attrs):
    """[fx] with more attributes on [eid]'s state."""
    fx["states"][eid]["attributes"].update(attrs)
    return fx


def _mushroom_light(e, name):
    return {"type": "custom:mushroom-light-card", "entity": e, "name": name, "layout": "horizontal", "fill_container": True,
            "show_brightness_control": True}


# Island shapes Vitro has learned to draw natively since they were picked (mini-graph-card's line graph and bars,
# docs/research/vitro-mini-graph.md, and its legacy `style`, which card-mod 4 ignores, #3681; Bubble Card's sub-buttons,
# #3544; bar-card 3.2.0, which ignores this shape's bar-card 1.x keys; mini-media-player,
# docs/research/vitro-mini-media-player.md). They keep their place and `"islands": true`, so every card's script is
# still a Lovelace resource and an option Vitro doesn't draw would still send them to the island, but their route is
# native.
NATIVE_SINCE = {
    "mini-graph-card-week-line-no-icon", "mini-graph-card-thresholds-24h", "mini-graph-card-two-axes-labels",
    "mini-graph-card-bounds-small", "mini-graph-card-weekly-bars", "bar-card-split-inside-severity",
    "mini-media-player-bare", "mini-media-player-cover", "mini-media-player-full-cover-progress-source",
    "mini-media-player-speaker-group",
    "bubble-separator-large-sub-buttons", "mini-graph-card-thresholds-extrema-style",
    "mushroom-entity-cardmod-horizontal-stripe", "mushroom-template-cardmod-horizontal-stripe",
    "vertical-stack-markdown-mushroom-cardmod",
    "horizontal-stack-cardmod-mushroom-nav", "mushroom-template-cardmod-alert-inner",
    "mushroom-template-cardmod-nav-vertical", "mushroom-template-cardmod-stat", "mushroom-title-cardmod-subtitle",
    "mushroom-title-cardmod",
    "button-card-picture-background", "button-card-picture-background-no-name",
    "horizontal-stack-button-card-picture-background",
    "conditional-mushroom-light-fill-brightness", "mushroom-light-fill-brightness",
}


def census_islands():
    return [
        ("mushroom-template-cardmod-nav-vertical", 36, 1, "a vertical Mushroom template card with only an icon and a name, card_mod making it a bare navigation button",
         _nav("Rooms", "mdi:floor-plan", MOD_NAV), {"states": {}}),
        ("mushroom-template-cardmod-stat", 16, 1, "a Mushroom template card of a templated value over a label, its empty icon hidden by card_mod",
         {"type": "custom:mushroom-template-card", "primary": "{{ states('" + POWER + "') }} W", "secondary": "Solar", "icon": "",
          "card_mod": copy.deepcopy(MOD_STAT)},
         _census_fixture([("sensor", "power")])),
        ("mushroom-template-cardmod-horizontal-stripe", 16, 1, "a horizontal Mushroom template card with a colored icon and template text, card_mod tinting it with a left stripe",
         {"type": "custom:mushroom-template-card", "primary": "Water the plants", "secondary": "{{ states('" + BATTERY + "') }} % left in the tank",
          "icon": "mdi:watering-can", "icon_color": "yellow", "layout": "horizontal", "card_mod": copy.deepcopy(MOD_TINT_STRIPE)},
         _census_fixture([("sensor", "battery-low")])),
        ("mushroom-title-cardmod", 14, 1, "a Mushroom title card whose card_mod clears its card and restyles the title inside it",
         {"type": "custom:mushroom-title-card", "title": "Today", "card_mod": copy.deepcopy(MOD_TITLE)}, {"states": {}}),
        ("mini-media-player-bare", 12, 3, "mini-media-player for a playing speaker with nothing else set",
         {"type": "custom:mini-media-player", "entity": MP_PLAYING}, _census_fixture([("media_player", "playing")])),
        ("mini-media-player-cover", 10, 3, "mini-media-player for a paused speaker with its cover art as the background",
         {"type": "custom:mini-media-player", "entity": MP_PAUSED, "artwork": "cover"}, _census_fixture([("media_player", "paused")])),
        ("mini-graph-card-week-line-no-icon", 10, 1, "mini-graph-card of a week of one sensor, a point a day, no icon",
         {"type": "custom:mini-graph-card", "entities": [{"entity": POWER}], "hours_to_show": 168, "name": "Load, last week",
          "points_per_hour": 0.04, "show": {"graph": "line", "icon": False}},
         _wave(_census_fixture([("sensor", "power")]), POWER, 400, 2200, period="72h", step="1h", phase=1.3)),
        ("mini-graph-card-thresholds-24h", 9, 1, "mini-graph-card of a day of temperature colored by four thresholds, with a lower bound",
         {"type": "custom:mini-graph-card", "name": "Lounge", "hours_to_show": 24, "points_per_hour": 4, "hour24": True, "lower_bound": 15,
          "entities": [{"entity": TEMP, "index": 0}], "color_thresholds": [
              {"color": "#990000", "value": 26}, {"color": "#996600", "value": 24}, {"color": "#009900", "value": 20}, {"color": "#006699", "value": 16}]},
         _wave(_census_fixture([("sensor", "temperature")]), TEMP, 18.2, 23.6, step="15m", decimals=2, phase=4.4)),
        ("mini-media-player-full-cover-progress-source", 8, 1, "mini-media-player for a TV with full-cover art and a border, its progress shown, and show_source with no source list (the harness keeps source lists out of fixtures and references, so the menu draws on neither side)",
         {"type": "custom:mini-media-player", "entity": MP_PLAYING, "icon": "mdi:television", "artwork_border": True, "artwork": "full-cover",
          "show_source": True, "show_progress": True},
         _attrs(_census_fixture([("media_player", "playing")]), MP_PLAYING, source="Turntable")),
        ("bar-card-split-inside-severity", 8, 1, "bar-card for a battery, split from the center, its blank title inside and HA's badge colors by severity",
         {"type": "custom:bar-card", "entity": BATTERY, "align": "center-split", "title": " ", "title_position": "inside", "height": "24px",
          "padding": "0px", "severity": [{"value": 30, "color": "var(--label-badge-red)"}, {"value": 70, "color": "var(--label-badge-yellow)"},
                                         {"value": 100, "color": "var(--label-badge-green)"}]},
         _census_fixture([("sensor", "battery-low")])),
        ("mini-graph-card-cardmod-big-state", 8, 1, "mini-graph-card with a large state, a thick accent line, no icon and card_mod on its state and card",
         {"type": "custom:mini-graph-card", "entities": [TEMP], "name": "Inside", "font_size": 80, "height": 50, "line_color": "var(--accent-color)",
          "line_width": 8, "show": {"icon": False}, "card_mod": copy.deepcopy(MOD_GRAPH)},
         _wave(_census_fixture([("sensor", "temperature")]), TEMP, 19.6, 23.4, decimals=2, phase=2.0)),
        ("mini-graph-card-thresholds-extrema-style", 8, 1, "mini-graph-card animated, colored by thresholds, with its extremes and a legacy `style` sheet",
         {"type": "custom:mini-graph-card", "style": "ha-card {\n  background-color: rgba(40, 40, 40, 0.5);\n  border-radius: 12px;\n}\n",
          "hours_to_show": 24, "points_per_hour": 0.5, "animate": True, "hour24": True, "show": {"extrema": True, "name_adaptive_color": True},
          "color_thresholds": [{"value": 0, "color": "#336699"}, {"value": 18, "color": "#999900"}, {"value": 27, "color": "#993333"}],
          "entities": [TEMP]},
         _wave(_census_fixture([("sensor", "temperature")]), TEMP, 17.1, 24.8, decimals=2, phase=0.7)),
        ("vertical-stack-markdown-mushroom-cardmod", 8, 1, "a vertical stack of a card_mod markdown header over Mushroom entity and template cards with card_mod stripes",
         {"type": "vertical-stack", "cards": [
             {"type": "markdown", "content": "**Pond pump**", "card_mod": copy.deepcopy(MOD_TINT_HEADER)},
             {"type": "custom:mushroom-entity-card", "entity": GUEST, "name": "Auto", "icon": "mdi:autorenew", "layout": "horizontal",
              "card_mod": copy.deepcopy(MOD_TINT_STRIPE)},
             {"type": "custom:mushroom-template-card", "primary": "Run now", "secondary": "{{ states('" + BOOST + "') | int }} min",
              "icon": "mdi:play-circle", "icon_color": "yellow", "layout": "horizontal", "card_mod": copy.deepcopy(MOD_TINT_STRIPE)},
             {"type": "custom:mushroom-template-card", "primary": "Water level", "secondary": "{{ states('" + HUMIDITY + "') }} %",
              "icon": "mdi:waves", "icon_color": "grey", "layout": "horizontal", "card_mod": copy.deepcopy(MOD_TINT_STRIPE)}]},
         _census_fixture([], [GUEST, BOOST, HUMIDITY])),
        ("mushroom-entity-cardmod-horizontal-stripe", 8, 1, "a horizontal Mushroom entity card with its own name and icon, card_mod tinting it with a left stripe",
         {"type": "custom:mushroom-entity-card", "entity": QUIET, "name": "Quiet", "icon": "mdi:bell-sleep", "layout": "horizontal",
          "card_mod": copy.deepcopy(MOD_TINT_STRIPE)},
         _census_fixture([], [QUIET])),
        ("mini-graph-card-two-axes-labels", 8, 1, "mini-graph-card of temperature and humidity on two axes, both labeled, with minimum ranges",
         {"type": "custom:mini-graph-card", "name": "Lounge climate", "points_per_hour": 6, "entities": [
             {"entity": TEMP, "name": "Temperature"}, {"entity": HUMIDITY, "name": "Humidity", "y_axis": "secondary"}],
          "min_bound_range": 5, "min_bound_range_secondary": 2, "show": {"labels": True, "labels_secondary": True}},
         _wave(_wave(_census_fixture([("sensor", "temperature")], [HUMIDITY]), TEMP, 19.9, 22.8, decimals=2, phase=3.1),
               HUMIDITY, 58, 74, step="20m", decimals=0, phase=0.4)),
        ("mini-graph-card-bounds-small", 7, 1, "a short mini-graph-card of a battery between fixed bounds, with a small state",
         {"type": "custom:mini-graph-card", "height": 60, "font_size": 60, "lower_bound": 0, "upper_bound": 100, "line_width": 2,
          "entities": [{"entity": BATTERY, "name": "Remote"}]},
         _timeline(_census_fixture([("sensor", "battery-low")]), BATTERY, ("-24h", "19"), ("-17h", "17"), ("-9h", "14"), ("-2h", "12"))),
        ("bubble-separator-large-sub-buttons", 7, 1, "a large Bubble Card separator with an icon and three sub-buttons",
         {"type": "custom:bubble-card", "card_type": "separator", "name": "Bedroom", "icon": "mdi:bed-double", "card_layout": "large",
          "sub_button": [{"entity": TEMP, "show_state": True, "show_background": False, "name": "Temperature"},
                         {"entity": DOOR_SHUT, "show_name": False, "icon": "", "name": "Door"},
                         {"entity": MOTION, "icon": "mdi:motion-sensor", "name": "Motion"}],
          "modules": ["default"]},
         _census_fixture([("sensor", "temperature"), ("binary_sensor", "door-closed"), ("binary_sensor", "motion")])),
        ("mini-media-player-speaker-group", 7, 1, "mini-media-player with cover art, its icon and power button hidden, and a speaker group",
         {"type": "custom:mini-media-player", "entity": MP_PLAYING, "artwork": "cover", "hide": {"icon": True, "power": True},
          "speaker_group": {"platform": "sonos", "show_group_count": True, "entities": [
              {"entity_id": MP_PLAYING, "name": "Den"}, {"entity_id": MP_PAUSED, "name": "Kitchen"}, {"entity_id": MP_IDLE, "name": "Bedroom"}]}},
         _census_fixture([("media_player", "playing"), ("media_player", "paused"), ("media_player", "idle")])),
        ("mushroom-title-cardmod-subtitle", 6, 1, "a Mushroom title card with a template subtitle, card_mod clearing its card and sizing the title by the viewport",
         {"type": "custom:mushroom-title-card", "title": "Good evening",
          "subtitle": "{{ states('" + WEATHER + "') | title }} · {{ state_attr('" + WEATHER + "', 'temperature') }} °C",
          "card_mod": copy.deepcopy(MOD_TITLE_SUB)},
         _census_fixture([("weather", "sunny")])),
        ("horizontal-stack-cardmod-mushroom-nav", 6, 1, "a horizontal stack with card_mod on its host, holding four Mushroom navigation buttons with card_mod",
         {"type": "horizontal-stack", "card_mod": copy.deepcopy(MOD_NAV_BAR), "cards": [
             _nav("Home", "mdi:home", MOD_NAV), _nav("Rooms", "mdi:floor-plan", MOD_NAV_MUTED),
             _nav("Energy", "mdi:lightning-bolt", MOD_NAV_MUTED), _nav("Cameras", "mdi:cctv", MOD_NAV_MUTED)]},
         {"states": {}}),
        ("mini-graph-card-weekly-bars", 6, 1, "mini-graph-card of a week's daily maximum as labeled bars, with its own icon, color and unit",
         {"type": "custom:mini-graph-card", "entities": [WATERING], "name": "Watering, last week", "icon": "mdi:sprinkler",
          "aggregate_func": "max", "hours_to_show": 168, "group_by": "date", "points_per_hour": 0.0416, "line_color": "#336699",
          "show": {"graph": "bar", "labels": True}, "unit": "min"},
         _timeline(_census_fixture([], [WATERING]), WATERING, ("-168h", "0"), ("-150h", "12"), ("-149h", "0"), ("-126h", "15"), ("-125h", "0"),
                   ("-78h", "9"), ("-77h", "0"), ("-54h", "18"), ("-53h", "0"), ("-5h", "14"))),
        ("conditional-mushroom-light-fill-brightness", 6, 1, "a conditional card on a light holding a Mushroom light card that fills its slot, with a brightness slider",
         {"type": "conditional", "conditions": [{"condition": "state", "entity": L_DIM, "state": "on"}], "card": _mushroom_light(L_DIM, "Bedroom")},
         _census_fixture([("light", "on-dimmed")])),
        ("mushroom-light-fill-brightness", 6, 1, "a horizontal Mushroom light card that fills its slot, with a brightness slider",
         _mushroom_light(L_COLOR, "Lounge"), _census_fixture([("light", "on-color")])),
        ("mushroom-template-cardmod-alert-inner", 4, 2, "a Mushroom template card with a colored icon, card_mod tinting the card and sizing its primary line",
         {"type": "custom:mushroom-template-card", "primary": "Bins go out tomorrow", "secondary": "Paper and plastic",
          "icon": "mdi:delete-clock", "icon_color": "deep-orange", "card_mod": copy.deepcopy(MOD_ALERT_INNER)},
         {"states": {}}),
    ]


# custom:button-card (pinned in cards.json since v7.1.1). Two templates, as a dashboard's `button_card_templates` holds
# them: a row that shows a name and a state on a tinted card, and a bold header bar with neither icon nor state.
BC_TEMPLATES = {
    "census_name_state_row": {"color_type": "card", "color": "rgb(54, 56, 60)", "show_state": True, "show_icon": False,
                              "layout": "name_state", "tap_action": {"action": "more-info"},
                              "styles": {"card": [{"padding": "3px"}, {"font-size": "14px"}]}},
    "census_header_bar": {"color_type": "card", "color": "rgb(32, 34, 56)", "show_state": False, "show_icon": False,
                          "styles": {"card": [{"background-color": "rgba(32, 34, 56, 0.6)"}, {"font-size": "14px"},
                                              {"font-weight": "bold"}, {"height": "24px"}]}},
}
VACUUM = E("vacuum", "docked")
HUMIDIFIER = E("humidifier", "on")
ALARM = E("alarm_control_panel", "disarmed")
SELECT = E("select", "option")
IMAGE = "/local/vitro-harness-fixtures/images/{}.png"


def _bc(**o):
    return dict({"type": "custom:button-card"}, **o)


def _picture_card(image):
    """A button-card's card styles that put a picture behind it: a `background` Vitro doesn't draw natively."""
    return {"card": [{"background": f"url(\"{IMAGE.format(image)}\")"}, {"background-size": "100% 100%"},
                     {"background-repeat": "no-repeat"}, {"border-radius": "10px"}]}


def census_button_cards():
    """(slug, configs, dashboards, what, card, fixture, islands, templates): the most common custom:button-card shapes
    of the census sample, with the dashboard's templates merged as button-card merges them (tools/vitro-census/shapes.py
    rank --card custom:button-card). Native first, then the ones Vitro hands to an island."""
    tpl = lambda *names: {n: copy.deepcopy(BC_TEMPLATES[n]) for n in names}  # noqa: E731
    return [
        ("button-card-template-name-state", 29, 1, "a button-card from a template that shows a sensor's name and state on a tinted card",
         _bc(template="census_name_state_row", entity=NO_UNIT, name="Washer"), _census_fixture([("sensor", "no-unit")]), False,
         tpl("census_name_state_row")),
        ("button-card-template-header", 21, 1, "a button-card from a template that makes a bold header bar of a name",
         _bc(template="census_header_bar", name="Garden"), {"states": {}}, False, tpl("census_header_bar")),
        # A lone blank card is 0x0 on HA's page (no card to compare), so the spacer sits where it spaces: in a stack.
        ("button-card-blank", 13, 3, "a blank button-card, a spacer, beside a button-card in a horizontal stack",
         {"type": "horizontal-stack", "cards": [_bc(color_type="blank-card"), _bc(icon="mdi:television", name="TV", tap_action={"action": "none"})]},
         {"states": {}}, False, None),
        ("horizontal-stack-button-card-template-name-state", 11, 1, "a horizontal stack of two template button-cards that show a sensor's name and state",
         {"type": "horizontal-stack", "cards": [_bc(template="census_name_state_row", entity=TEMP, name="Attic"),
                                                _bc(template="census_name_state_row", entity=POWER, name="Load")]},
         _census_fixture([("sensor", "temperature"), ("sensor", "power")]), False, tpl("census_name_state_row")),
        ("button-card-card-color-icon", 9, 2, "a button-card with no entity, only an icon on a card of its own color",
         _bc(color_type="card", color="rgb(12, 14, 24)", icon="mdi:television", tap_action={"action": "none"}), {"states": {}}, False, None),
        ("button-card-legacy-style", 9, 1, "a button-card for a light with a name and a legacy `style` sheet on its card",
         _bc(entity=L_DIM, name="Reading", style="ha-card {\n  background-color: rgba(60, 60, 60, 0.5);\n"
             "  border: 1px solid rgba(240, 240, 240, 0.25);\n  border-radius: 12px;\n}\n"),
         _census_fixture([("light", "on-dimmed")]), False, None),
        ("button-card-template-name-state-states", 7, 1, "a template button-card that shows a door's name and state, its card colored by state",
         _bc(template="census_name_state_row", entity=DOOR_OPEN, name="Back door",
             state=[{"value": "off", "color": "rgb(30, 150, 60)"}, {"value": "on", "color": "rgb(210, 50, 40)"}]),
         _census_fixture([("binary_sensor", "door-open")]), False, tpl("census_name_state_row")),
        ("button-card-states-size", 7, 1, "a small button-card for a door whose icon and color follow its state",
         _bc(entity=DOOR_SHUT, name="Side gate", show_state=False, size="25px", tap_action={"action": "more-info"},
             state=[{"value": "off", "color": "rgb(0, 190, 0)", "icon": "mdi:gate"}, {"value": "on", "color": "rgb(200, 0, 0)", "icon": "mdi:gate-open"}]),
         _census_fixture([("binary_sensor", "door-closed")]), False, None),
        ("button-card-legacy-action-style-list", 6, 1, "a button-card for a script with the old top-level `action` and `service`, and an old `style` list",
         _bc(entity=MOVIE, color_type="card", icon="mdi:chevron-up-circle", size="70%", action="call-service",
             service={"domain": "script", "action": "turn_on", "data": {"entity_id": MOVIE}}, style=[{"background-color": "rgb(32, 34, 56)"}]),
         _census_fixture([], [MOVIE]), False, None),
        ("button-card-card-color-state-no-name", 6, 1, "a button-card for a switch with no name, its card color changing when it's on",
         _bc(entity=S_ON, color_type="card", color="rgb(10, 12, 20)", icon="mdi:coffee", show_name=False,
             state=[{"value": "on", "color": "rgb(210, 210, 212)"}]),
         _census_fixture([("switch", "on")]), False, None),
        ("button-card-icon-name-size", 6, 1, "a button-card with no entity, an icon of a set size and a name",
         _bc(icon="mdi:power", size="50px", name="All off", tap_action={"action": "none"}), {"states": {}}, False, None),
        ("button-card-nav-icon-styles", 6, 1, "a navigation button-card of an icon, its card, icon and icon cell styled (values ending in `;`)",
         _bc(icon="mdi:home-floor-1", tap_action={"action": "navigate", "navigation_path": "#upstairs"},
             styles={"icon": [{"width": "24px;"}, {"color": "var(--primary-text-color);"}], "img_cell": [{"width": "48px;"}, {"height": "48px;"}],
                     "card": [{"background": "none;"}, {"padding": "0;"}]}),
         {"states": {}}, False, None),
        ("button-card-select-highlight", 5, 1, "a button-card for one option of a select, lit when that option is chosen",
         _bc(entity=SELECT, icon="mdi:leaf", name="Eco", show_state=False, state=[{"value": "Eco", "color": "rgb(250, 250, 60)"}]),
         _census_fixture([("select", "option")]), False, None),
        # island
        ("button-card-picture-background", 27, 1, "a button-card for a light with a picture as its card's background",
         _bc(entity=L_COLOR, name="Lounge", styles=_picture_card("album")), _census_fixture([("light", "on-color")]), True, None),
        ("horizontal-stack-button-card-picture-background", 10, 1, "a horizontal stack of button-cards with pictures as their backgrounds",
         {"type": "horizontal-stack", "cards": [_bc(entity=L_COLOR, name="Lounge", styles=_picture_card("album")),
                                                _bc(entity=S_OUTLET, name="Heater", styles=_picture_card("album"))]},
         _census_fixture([("light", "on-color"), ("switch", "outlet-on")]), True, None),
        ("button-card-js-state-cardmod", 8, 1, "a button-card for a humidifier whose `state` rules and tap action are JavaScript templates, card_mod clearing its card",
         _bc(card_mod={"style": "ha-card {\n  box-shadow: none;\n  border: none;\n}\n"}, entity=HUMIDIFIER, icon="mdi:air-humidifier", show_name=False,
             styles={"card": [{"height": "60px"}]}, hold_action={"action": "more-info"},
             tap_action={"action": "[[[ return entity.state === 'off' ? 'toggle' : 'more-info'; ]]]"},
             state=[{"operator": "template", "value": "[[[ return entity.state === 'on' && entity.attributes.mode === 'normal'; ]]]",
                     "styles": {"icon": [{"color": "var(--state-active-color)"}]}},
                    {"operator": "default", "styles": {"icon": [
                        {"color": "[[[ return entity.state === 'unavailable' ? 'var(--state-unavailable-color)' : 'var(--state-icon-color)'; ]]]"}]}}]),
         _census_fixture([("humidifier", "on")]), True, None),
        ("button-card-picture-background-no-name", 6, 1, "a button-card for a vacuum with a picture as its card's background and no name of its own",
         _bc(entity=VACUUM, styles=_picture_card("album")), _census_fixture([("vacuum", "docked")]), True, None),
        ("button-card-js-card-styles", 4, 1, "a button-card for a number helper, no icon, its card's colors JavaScript templates on the value",
         _bc(entity=BOOST, name="20 min", show_icon=False, tap_action={"action": "none"},
             styles={"card": [{"background": "[[[ return parseFloat(entity.state) === 20 ? 'var(--primary-color)' : 'var(--card-background-color)'; ]]]"},
                              {"color": "[[[ return parseFloat(entity.state) === 20 ? 'var(--text-primary-color)' : 'var(--secondary-text-color)'; ]]]"},
                              {"font-weight": "700"}, {"font-size": "0.85rem"}]}),
         _census_fixture([], [BOOST]), True, None),
        ("button-card-js-icon-styles-tooltip", 2, 1, "a button-card for an alarm whose icon and icon styles are JavaScript templates, with a tooltip, a `style` sheet and keys button-card ignores",
         _bc(name="Away", tooltip="Arm the house", color_type="icon", gridcol=2, gridrow=1, entity=ALARM,
             tap_action={"action": "[[[ return entity.state === 'disarmed' ? 'more-info' : 'none'; ]]]"},
             style="ha-card {\n  box-shadow: none;\n  height: 100%;\n}\n",
             icon="[[[ return entity.state === 'armed_away' ? 'mdi:shield-lock' : 'mdi:shield-outline'; ]]]",
             styles={"icon": [{"color": "[[[ return entity.state === 'disarmed' ? 'rgb(0, 96, 160)' : undefined; ]]]"},
                              {"filter": "[[[ return entity.state === 'disarmed' ? 'grayscale(0)' : 'grayscale(100%)'; ]]]"}]}),
         _census_fixture([("alarm_control_panel", "disarmed")]), True, None),
        ("button-card-js-custom-field-html", 1, 1, "a bare button-card whose one custom field is HTML from a JavaScript template, laid out by its grid styles",
         _bc(entity=VACUUM, show_icon=False, show_name=False, show_state=False, tap_action={"action": "more-info"},
             custom_fields={"summary": "[[[ const s = entity.state; return `<div style=\"display: flex; align-items: center; gap: 8px\">"
                                       "<b>${entity.attributes.friendly_name}</b><span>${s}, ${entity.attributes.battery_level} %</span></div>`; ]]]"},
             styles={"card": [{"background": "transparent"}, {"border": "none"}, {"box-shadow": "none"}, {"padding": "0px"}],
                     "grid": [{"grid-template-areas": "\"summary\""}, {"grid-template-columns": "1fr"}, {"grid-template-rows": "min-content"}],
                     "custom_fields": {"summary": [{"justify-self": "center"}, {"align-self": "center"}]}}),
         _census_fixture([("vacuum", "docked")]), True, None),
    ]


# apexcharts-card (pinned in cards.json since v2.2.3). Vitro hands every config of it to an island (it has no native
# apex chart), so each case draws its island for real. The series are the House sensors' made-up history and statistics.
SOLAR, GRID, HOME_BATTERY, HEAT_PUMP = (f"sensor.house_{x}_power" for x in ("solar", "grid", "battery", "heat_pump"))
DOWN, UP = "sensor.house_download_speed", "sensor.house_upload_speed"
PHASES = [f"sensor.house_phase_{n}_voltage" for n in (1, 2, 3)]
ROOMS_KWH = [f"sensor.house_{x}_energy" for x in ("kitchen", "laundry", "office", "heating", "lighting")]
POWER_WAVES = {SOLAR: (0, 3400, 1.1), GRID: (-1800, 2600, 4.0), HOME_BATTERY: (-1500, 1500, 2.3), HEAT_PUMP: (300, 2100, 5.2)}


def _apex(**o):
    return dict({"type": "custom:apexcharts-card"}, **o)


def _power_fixture(*eids, step="5m"):
    """The House power sensors [eids], each with a day of made-up history (W)."""
    fx = _census_fixture([], list(eids))
    for e in eids:
        lo, hi, phase = POWER_WAVES[e]
        _wave(fx, e, lo, hi, step=step, decimals=0, phase=phase)
    return fx


def _kw(e, name, color):
    """A power series drawn in kW, averaged by 5 minutes, as the sample's most common shape draws its series."""
    return {"entity": e, "name": name, "unit": "kW", "stroke_width": 2, "curve": "straight",
            "transform": "return x === null ? null : Number(x) / 1000;", "group_by": {"func": "avg", "duration": "5min"}, "color": color}


def _area(e, name, color, kind, opacity=None, transform=None):
    """A series of the annotated day chart: smoothed, averaged by 10 minutes, not drawn past its last point."""
    return {"entity": e, "name": name, "type": kind, **({"transform": transform} if transform else {}), "color": color, "curve": "smooth",
            "stroke_width": 2, **({"opacity": opacity} if opacity is not None else {}), "extend_to": False,
            "group_by": {"func": "avg", "duration": "10min"}}


def census_apexcharts():
    """(slug, configs, dashboards, what, card, fixture): the census sample's most common apexcharts-card shapes (tools/
    vitro-census/shapes.py rank --route island --card custom:apexcharts-card), every one with 2 or more configs, then
    single configs for keys the sample uses that those leave out: `statistics`, `stacked` (alone and in the minimal
    layout) and `all_series_config`. All go to an island."""
    return [
        ("apexcharts-card-power-kw-chrome", 6, 1, "a 2-hour line chart of three power sensors in kW, averaged by 5 minutes, its legend and toolbar set by apex_config",
         _apex(header={"show": True, "title": "Power flow"}, graph_span="2h",
               series=[_kw(SOLAR, "Solar", "rgb(240, 180, 40)"), _kw(GRID, "Grid", "rgb(70, 130, 220)"), _kw(HOME_BATTERY, "Battery", "rgb(60, 170, 110)")],
               yaxis=[{"decimals": 1, "apex_config": {"title": {"text": "kW"}}}], grid_options={"columns": "full", "rows": "auto"},
               apex_config={"chart": {"fontFamily": "inherit", "toolbar": {"show": False}},
                            "legend": {"show": True, "position": "bottom", "fontSize": "12px"}}),
         _power_fixture(SOLAR, GRID, HOME_BATTERY)),
        ("apexcharts-card-pie-energy", 5, 2, "a pie of five rooms' energy, its states left out of the header",
         _apex(header={"show": True, "title": "Energy by room", "show_states": False}, chart_type="pie",
               series=[{"entity": e, "name": n, "float_precision": 2} for e, n in zip(ROOMS_KWH, ("Kitchen", "Laundry", "Office", "Heating", "Lighting"))]),
         _census_fixture([], ROOMS_KWH)),
        ("apexcharts-card-radialbar-voltage-colorized", 3, 1, "a radial bar of three phase voltages between set bounds, their states colored in the header",
         _apex(chart_type="radialBar", header={"colorize_states": True, "show": True, "show_states": True, "title": "Mains voltage"},
               series=[{"entity": e, "max": 245, "min": 215, "name": f"Phase {n}"} for n, e in enumerate(PHASES, 1)]),
         _census_fixture([], PHASES)),
        ("apexcharts-card-boolean-5min-delay", 3, 1, "a 5-minute chart of an on/off helper turned into 1 and 0, drawn after a delay",
         _apex(update_delay="3s", graph_span="5min", series=[{"entity": GUEST, "transform": "return x === 'on' ? 1 : 0;"}]),
         _timeline(_census_fixture([], [GUEST]), GUEST, ("-30m", "off"), ("-4m", "on"), ("-150s", "off"), ("-70s", "on"))),
        ("apexcharts-card-color-threshold-header", 3, 1, "a 30-minute chart colored by thresholds, its header state colored by the same thresholds",
         _apex(graph_span="30min", header={"show": True, "show_states": True, "colorize_states": True}, experimental={"color_threshold": True},
               series=[{"entity": TEMP, "transform": "return x - 2;", "show": {"header_color_threshold": True}, "color_threshold": [
                   {"value": 16, "color": "rgb(40, 110, 200)", "opacity": 0}, {"value": 18, "color": "rgb(40, 170, 120)"},
                   {"value": 20, "color": "rgb(230, 170, 30)"}, {"value": 22, "color": "rgb(210, 60, 50)"}]}]),
         _wave(_census_fixture([("sensor", "temperature")]), TEMP, 19.6, 23.4, step="1m", decimals=2, phase=2.6)),
        ("apexcharts-card-line-title", 3, 2, "a titled 6-hour line chart of one sensor, nothing else set",
         _apex(header={"show": True, "title": "Heat pump"}, graph_span="6h", series=[{"entity": HEAT_PUMP}]),
         _power_fixture(HEAT_PUMP)),
        ("apexcharts-card-day-power-annotated", 2, 1, "a tall chart of today from midnight, power as areas and lines, with a now marker, a zero line and apex_config for its fill, grid, stroke and tooltip",
         _apex(grid_options={"columns": "full", "rows": 8}, header={"show": True, "title": "Today", "show_states": True, "colorize_states": True},
               graph_span="24h", span={"start": "day"}, now={"show": True, "label": "Now"}, update_interval="1min",
               yaxis=[{"id": "power", "decimals": 0, "apex_config": {"title": {"text": "Power (W)"}}}],
               apex_config={"chart": {"height": 430, "toolbar": {"show": True}, "zoom": {"enabled": True}}, "dataLabels": {"enabled": False},
                            "stroke": {"curve": "smooth"}, "grid": {"strokeDashArray": 4}, "fill": {"type": "solid"}, "legend": {"show": True},
                            "tooltip": {"shared": True, "intersect": False},
                            "annotations": {"yaxis": [{"y": 0, "borderWidth": 2, "strokeDashArray": 0, "label": {"show": False}}]}},
               series=[_area(SOLAR, "Solar", "rgb(240, 180, 40)", "area", opacity=0.24), _area(GRID, "Grid", "rgb(70, 130, 220)", "area", opacity=0.3),
                       _area(HOME_BATTERY, "Battery", "rgb(60, 170, 110)", "line", transform="return -x;"),
                       _area(HEAT_PUMP, "Heat pump", "rgb(200, 80, 160)", "line")]),
         _power_fixture(SOLAR, GRID, HOME_BATTERY, HEAT_PUMP)),
        ("apexcharts-card-donut-title", 2, 1, "a titled donut of two network speeds, one labeled in percent",
         _apex(chart_type="donut", header={"show": True, "title": "Network"},
               series=[{"entity": DOWN, "unit": "Mbit/s", "show": {"datalabels": "percent"}}, {"entity": UP}]),
         _census_fixture([], [DOWN, UP])),
        ("apexcharts-card-offset-states", 2, 1, "an hour of a sensor next to the same sensor an hour earlier, both states in the header",
         _apex(graph_span="1h", header={"show": True, "show_states": True},
               series=[{"entity": TEMP, "name": "Now"}, {"entity": TEMP, "name": "An hour ago", "offset": "-1h", "show": {"offset_in_name": False}}]),
         _wave(_census_fixture([("sensor", "temperature")]), TEMP, 19.6, 23.4, step="2m", decimals=2, phase=0.9)),
        # Single configs, for keys the shapes above leave out.
        ("apexcharts-card-statistics-mean-column", 1, 1, "a day of a sensor's 5-minute mean statistics as columns, next to another's history as a line, uncached",
         _apex(cache=False, graph_span="1d", header={"show": True, "title": "Heat pump", "show_states": True,
                                                    "title_actions": {"tap_action": {"action": "more-info", "entity": HEAT_PUMP}}},
               all_series_config={"stroke_width": 1},
               series=[{"entity": HEAT_PUMP, "type": "column", "statistics": {"type": "mean", "period": "5minute"}}, {"entity": GRID}]),
         _power_fixture(HEAT_PUMP, GRID)),
        ("apexcharts-card-stacked-colorized", 1, 1, "a 12-hour stacked line chart of three power sensors averaged by 2 minutes, their states colored in the header",
         _apex(chart_type="line", graph_span="12h", header={"colorize_states": True, "show": True, "show_states": True, "title": "Stacked"},
               stacked=True, series=[{"entity": e, "group_by": {"duration": "2m", "func": "avg"}, "name": n, "stroke_width": 3}
                                     for e, n in ((SOLAR, "Solar"), (GRID, "Grid"), (HEAT_PUMP, "Heat pump"))]),
         _power_fixture(SOLAR, GRID, HEAT_PUMP, step="2m")),
        ("apexcharts-card-minimal-stacked-areas", 1, 1, "a minimal 15-minute chart of two network speeds as stacked areas, its header floating over it",
         _apex(stacked=True, series=[{"entity": DOWN, "name": "Down", "unit": "Mbit/s", "type": "area", "curve": "smooth"},
                                     {"entity": UP, "name": "Up", "type": "area", "stroke_width": 20}],
               graph_span="15min", cache=True, layout="minimal", header={"floating": True}),
         _wave(_wave(_census_fixture([], [DOWN, UP]), DOWN, 40, 310, period="20m", step="30s", decimals=1, phase=1.7),
               UP, 4, 38, period="15m", step="30s", decimals=1, phase=0.6)),
        ("apexcharts-card-all-series-columns", 1, 1, "an hour of two sensors as columns set once for all series, one grouped by its last value, one by its first starting from the last",
         _apex(graph_span="1h", all_series_config={"type": "column"},
               series=[{"entity": SOLAR, "name": "Solar", "group_by": {"func": "last", "duration": "10min"}},
                       {"entity": GRID, "name": "Grid", "group_by": {"func": "first", "duration": "10min", "start_with_last": True}}]),
         _power_fixture(SOLAR, GRID)),
    ]


def census_cases():
    out = {}
    shapes = [(s + (None,), False) for s in census_shapes()] + [(s + (None,), True) for s in census_islands()] + \
        [((slug, n, dash, what, card, fx, tpl), islands) for slug, n, dash, what, card, fx, islands, tpl in census_button_cards()] + \
        [(s + (None,), True) for s in census_apexcharts()]
    for (slug, n, dash, what, card, fx, templates), islands in shapes:
        # A refresh writes no reference while a stateful entity is in another state (sensors and the camera aside).
        expect = {e: s["state"] for e, s in fx.get("states", {}).items()
                  if not e.startswith(("sensor.", "camera.")) and not str(s["state"]).startswith("@")}
        out[f"x-census-{slug}"] = {
            "title": f"Census shape: {what} ({n} cards in {dash} dashboard{'s' if dash > 1 else ''} of the community sample)",
            "generated": MARK, "frames": ["s1"],
            # an island shape is drawn for real: its card's pinned script is a Lovelace resource and Chromium draws the island
            **({"islands": True} if islands else {}),
            **({"expect": expect} if expect else {}), "card": card,
            # the dashboard's button-card templates the card names (`template:`)
            **({"button_card_templates": templates} if templates else {}), "fixture": fx,
        }
    return out


def all_cases():
    out = combo_cases()
    out.update(dashboard_cases())
    out.update(census_cases())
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

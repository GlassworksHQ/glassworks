#!/usr/bin/env python3
"""The branch sweep: one parity case per branch arm the upstream source has, from branches.json.

What it touches: writes `corpus/s-*.json` in engines/engine-vitro/src/test/parity (and deletes the ones it wrote before
that it no longer makes). `coverage` reads harness reports and writes only the files it's told to; `unchanged` reads the
committed references and writes nothing. No network, no HA, no device.

    python3 tools/vitro-parity/sweep.py                     write the cases
    python3 tools/vitro-parity/sweep.py --check             exit 1 when the committed cases differ from what it makes (CI)
    python3 tools/vitro-parity/sweep.py --list [glob]       print the case ids (all, or those matching a glob: 's-tile-*')
    python3 tools/vitro-parity/sweep.py --routes FILE       stamp each case's route from the harness's route dump
    python3 tools/vitro-parity/sweep.py coverage --report engines/engine-vitro/build/reports/vitro-parity/report.json
    python3 tools/vitro-parity/sweep.py coverage --report <dir>  every report.json under it (CI's shard artifacts)
    python3 tools/vitro-parity/sweep.py unchanged           list the sampled cases whose reference draws what their control's does

Why it exists: hand-written cases, and the state matrix, cover what someone thought of. Two misses on 2026-11-28 were
an option left out (a Mushroom template card without `icon`, which Mushroom draws without one) and a combination. The
branch list (branches.json, from tools/vitro-parity/branches.mjs) is every config field each native card's render path
reads in its upstream source at the pinned version, with every arm of every branch on it: left out, empty, each enum
value, each literal it's compared with, the default a `??` falls back to. This makes one case per distinct config.

Each case starts from a minimal valid config for its target (the card, or an entities card holding the row, a tile
holding the feature, a chips card holding the chip) and changes one field. Cases whose config is the same are one case
that covers several arms (`branches`). Fields that only change what a tap does (`*_action`) aren't drawn, so they get no
case; coverage lists them as behavior. A case's `route` is what the strict compat rule says (native, island, frontend):
an arm Vitro doesn't claim goes to HA's frontend or an island, which the harness checks without a reference.
"""
import argparse
import copy
import fnmatch
import glob
import json
import os
import re
import sys
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import matrix  # noqa: E402  (the state matrix's entities and fixtures)

PARITY = os.path.normpath(os.path.join(HERE, "..", "..", "engines", "engine-vitro", "src", "test", "parity"))
CORPUS = os.path.join(PARITY, "corpus")
BRANCHES = os.path.join(PARITY, "branches.json")
NATIVE_OPTIONS = os.path.normpath(os.path.join(
    HERE, "..", "..", "engines", "engine-vitro", "src", "main", "resources",
    "dev", "glassworks", "engine", "vitro", "compat", "native-options.json",
))
MARK = "tools/vitro-parity/sweep.py"
PREFIX = "s-"


def load_native_options():
    with open(NATIVE_OPTIONS, encoding="utf-8") as fh:
        return json.load(fh)


def claimed_keys(target, native=None):
    """The config keys native-options.json lets [target] use (what Vitro claims), computed at read time."""
    if native is None:
        native = load_native_options()
    kind, name = target.split(":", 1)
    defs = native.get("defs") or {}

    def resolve(spec):
        return defs.get(spec[1:]) if isinstance(spec, str) and spec.startswith("@") else spec

    if kind == "card":
        spec = (native.get("cards") or {}).get(name)
    elif kind == "row":
        cases = (defs.get("rowConfig") or {}).get("cases") or {}
        spec = resolve(cases.get("(entity)" if name.startswith("(entity") else name))
    elif kind == "feature":
        spec = ((defs.get("tileFeature") or {}).get("cases") or {}).get(name)
    elif kind == "chip":
        spec = ((defs.get("mushroomChipInner") or {}).get("cases") or {}).get(name)
    else:
        spec = None

    keys = set()

    def collect(s):
        s = resolve(s)
        if not isinstance(s, dict):
            return
        if isinstance(s.get("keys"), dict):
            keys.update(s["keys"].keys())
        if isinstance(s.get("cases"), dict):
            for v in s["cases"].values():
                collect(v)
        if isinstance(s.get("anyOf"), list):
            for v in s["anyOf"]:
                collect(v)

    collect(spec)
    return keys

E = lambda d, v: matrix.entity(d, v)[0]  # noqa: E731


# ---- the minimal configs

def hand(case_id):
    """A hand-written case's card and fixture: the base of a card whose inputs (history, events, a camera) it has."""
    with open(os.path.join(CORPUS, case_id + ".json"), encoding="utf-8") as fh:
        c = json.load(fh)
    return c["card"], c["fixture"], c.get("expect")


def view_fixture(case_id):
    """A hand-written view case's fixture: the inputs of cards it draws in a view (HA's admin tiles)."""
    with open(os.path.join(CORPUS, case_id + ".json"), encoding="utf-8") as fh:
        return json.load(fh)["fixture"]


def mat(card, *pairs):
    eids, fx = matrix.fixture(list(pairs))
    expect = {e: fx["states"][e]["state"] for e in dict.fromkeys(eids)}
    return card, fx, expect


# Cases whose reference HA's page draws with a bug of its own fixed (oracle-patches/), by id: the issue that has it.
ORACLE_PATCHES = {"s-statistics-graph-period-null": "#2440", "s-statistics-graph-period-empty": "#2440"}

# The same for every case of a target, the transitions' (transitions.py) included.
ORACLE_TARGETS = {"feature:media-player-playback": "#4287"}

# The fields a minimal config keeps from its base (besides `type` and the type's required fields): without them the card
# has nothing to draw, which is one arm, not the start of every other.
KEEP = {"entity", "entities", "cards", "card", "chips", "content", "image", "camera_image", "elements", "url", "statistic",
        "stat_type", "period", "conditions", "layout_type", "filter", "card_type", "button_type", "row", "action", "heading",
        "area", "primary", "text", "name"}

# A target that is handed off or refused without one more field keeps it, so its other arms are drawn by Vitro: without
# `forecast_type` HA's weather card shows no forecast (it keeps a daily one), without `style` a numeric input is a
# slider (Vitro draws only the buttons). Leaving it out is still an arm of its own.
KEEP_FOR = {"card:weather-forecast": {"forecast_type"}, "feature:numeric-input": {"style"},
            # an entity-filter needs `state_filter` (or `conditions`): without it HA refuses the card
            "card:entity-filter": {"state_filter"},
            # without `item_tap_action: toggle` a row tap opens HA's item dialog, which Vitro hands to HA's frontend
            "card:todo-list": {"item_tap_action"}, "card:shopping-list": {"item_tap_action"}}

# A target HA draws with another's code and options, and Vitro too: its minimal config is swept, the options are the other's.
SAME_CODE = {"card:gas-sankey": "card:water-sankey", "card:gas-flow-sankey": "card:water-flow-sankey"}

LIGHT, SWITCH = ("light", "on-dimmed"), ("switch", "on")


def bases():
    """target -> (card, fixture, expect). Built per call: the fixtures are fresh dicts."""
    b = {
        "card:tile": mat({"type": "tile", "entity": E(*LIGHT)}, LIGHT),
        "card:button": mat({"type": "button", "entity": E(*LIGHT)}, LIGHT),
        "card:entity-button": mat({"type": "entity-button", "entity": E(*LIGHT)}, LIGHT),
        "card:entity": mat({"type": "entity", "entity": E("sensor", "temperature")}, ("sensor", "temperature")),
        "card:light": mat({"type": "light", "entity": E(*LIGHT)}, LIGHT),
        "card:thermostat": mat({"type": "thermostat", "entity": E("climate", "heat")}, ("climate", "heat")),
        "card:humidifier": mat({"type": "humidifier", "entity": E("humidifier", "on")}, ("humidifier", "on")),
        "card:alarm-panel": mat({"type": "alarm-panel", "entity": E("alarm_control_panel", "disarmed")}, ("alarm_control_panel", "disarmed")),
        "card:media-control": mat({"type": "media-control", "entity": E("media_player", "playing")}, ("media_player", "playing")),
        "card:weather-forecast": mat({"type": "weather-forecast", "entity": E("weather", "sunny"), "forecast_type": "daily"}, ("weather", "sunny")),
        "card:entities": mat({"type": "entities", "entities": [E(*LIGHT), E(*SWITCH)]}, LIGHT, SWITCH),
        "card:glance": mat({"type": "glance", "entities": [E(*LIGHT), E(*SWITCH)]}, LIGHT, SWITCH),
        "card:toggle-group": mat({"type": "toggle-group", "entities": [E(*LIGHT), E(*SWITCH)]}, LIGHT, SWITCH),
        "card:entity-filter": mat({"type": "entity-filter", "entities": [E(*LIGHT), E("light", "off")], "state_filter": ["on"]}, LIGHT, ("light", "off")),
        "card:heading": mat({"type": "heading", "heading": "Living Room"}),
        "card:markdown": mat({"type": "markdown", "content": "Hello **there**"}),
        "card:iframe": mat({"type": "iframe", "url": "/local/vitro-harness-fixtures/images/album.png"}),
        "card:vertical-stack": mat({"type": "vertical-stack", "cards": [{"type": "tile", "entity": E(*LIGHT)}, {"type": "tile", "entity": E(*SWITCH)}]}, LIGHT, SWITCH),
        "card:horizontal-stack": mat({"type": "horizontal-stack", "cards": [{"type": "tile", "entity": E(*LIGHT)}, {"type": "tile", "entity": E(*SWITCH)}]}, LIGHT, SWITCH),
        "card:grid": mat({"type": "grid", "cards": [{"type": "tile", "entity": E(*LIGHT)}, {"type": "tile", "entity": E(*SWITCH)}]}, LIGHT, SWITCH),
        "card:conditional": mat({"type": "conditional", "conditions": [{"condition": "state", "entity": E(*SWITCH), "state": "on"}],
                                 "card": {"type": "tile", "entity": E(*LIGHT)}}, LIGHT, SWITCH),
        "card:custom:stack-in-card": mat({"type": "custom:stack-in-card", "cards": [{"type": "tile", "entity": E(*LIGHT)}, {"type": "tile", "entity": E(*SWITCH)}]}, LIGHT, SWITCH),
        "card:custom:mod-card": mat({"type": "custom:mod-card", "card": {"type": "vertical-stack", "cards": [{"type": "tile", "entity": E(*LIGHT)}, {"type": "tile", "entity": E(*SWITCH)}]}}, LIGHT, SWITCH),
        "card:custom:mushroom-entity-card": mat({"type": "custom:mushroom-entity-card", "entity": E(*LIGHT)}, LIGHT),
        "card:custom:mushroom-light-card": mat({"type": "custom:mushroom-light-card", "entity": E(*LIGHT)}, LIGHT),
        "card:custom:mushroom-fan-card": mat({"type": "custom:mushroom-fan-card", "entity": E("fan", "on-speed")}, ("fan", "on-speed")),
        "card:custom:mushroom-cover-card": mat({"type": "custom:mushroom-cover-card", "entity": E("cover", "open-position")}, ("cover", "open-position")),
        "card:custom:mushroom-climate-card": mat({"type": "custom:mushroom-climate-card", "entity": E("climate", "heat")}, ("climate", "heat")),
        "card:custom:mushroom-alarm-control-panel-card": mat({"type": "custom:mushroom-alarm-control-panel-card", "entity": E("alarm_control_panel", "disarmed")}, ("alarm_control_panel", "disarmed")),
        "card:custom:mushroom-vacuum-card": mat({"type": "custom:mushroom-vacuum-card", "entity": E("vacuum", "docked")}, ("vacuum", "docked")),
        "card:custom:mushroom-number-card": mat({"type": "custom:mushroom-number-card", "entity": E("number", "value")}, ("number", "value")),
        "card:custom:mushroom-select-card": mat({"type": "custom:mushroom-select-card", "entity": E("select", "option")}, ("select", "option")),
        "card:custom:mushroom-person-card": mat({"type": "custom:mushroom-person-card", "entity": E("person", "home")}, ("person", "home")),
        "card:custom:mushroom-lock-card": mat({"type": "custom:mushroom-lock-card", "entity": E("lock", "unlocked")}, ("lock", "unlocked")),
        "card:custom:mushroom-humidifier-card": mat({"type": "custom:mushroom-humidifier-card", "entity": E("humidifier", "on")}, ("humidifier", "on")),
        "card:custom:mushroom-media-player-card": mat({"type": "custom:mushroom-media-player-card", "entity": E("media_player", "playing")}, ("media_player", "playing")),
        "card:custom:mushroom-template-card": mat({"type": "custom:mushroom-template-card", "entity": E(*LIGHT), "primary": "Reading Lamp"}, LIGHT),
        "card:custom:mushroom-title-card": mat({"type": "custom:mushroom-title-card", "title": "Good evening"}),
        "card:custom:mushroom-chips-card": mat({"type": "custom:mushroom-chips-card", "chips": [{"type": "entity", "entity": E(*LIGHT)}, {"type": "entity", "entity": E(*SWITCH)}]}, LIGHT, SWITCH),
        "card:custom:mushroom-empty-card": mat({"type": "custom:mushroom-empty-card"}),
        "card:custom:mini-media-player": mat({"type": "custom:mini-media-player", "entity": E("media_player", "playing")}, ("media_player", "playing")),
        "card:custom:bubble-card": mat({"type": "custom:bubble-card", "card_type": "button", "button_type": "switch", "entity": E(*LIGHT)}, LIGHT),
    }
    # Cards whose inputs (history, statistics, events, items, pictures, a camera) a hand-written case already has.
    for target, case_id in {
        "card:calendar": "calendar-list", "card:clock": "clock", "card:date": "date", "card:gauge": "gauge",
        "card:history-graph": "history-graph-two", "card:statistics-graph": "statistics-graph", "card:sensor": "sensor-graph",
        "card:logbook": "logbook", "card:todo-list": "todo-list", "card:shopping-list": "todo-list", "card:statistic": "statistic-mean",
        "card:picture": "picture", "card:picture-entity": "picture-entity", "card:picture-glance": "picture-glance",
        "card:picture-elements": "picture-elements", "card:area": "area", "card:plant-status": "plant-status",
        "card:distribution": "distribution", "card:timer-list": "timer-list",
        "card:shortcut": "shortcut", "card:alert": "alert", "card:home-summary": "home-summary", "card:custom:auto-entities": "auto-entities",
        "card:custom:layout-card": "layout-card", "card:energy-distribution": "energy-distribution-grid",
        "card:energy-grid-neutrality-gauge": "energy-grid-neutrality-gauge",
        "card:energy-self-sufficiency-gauge": "energy-self-sufficiency-gauge",
        "card:energy-solar-consumed-gauge": "energy-solar-consumed-gauge",
        "card:energy-carbon-consumed-gauge": "energy-carbon-consumed-gauge",
        "card:energy-date-selection": "energy-date-selection", "card:energy-usage-graph": "energy-usage-graph",
        "card:energy-solar-graph": "energy-solar-graph", "card:energy-gas-graph": "energy-gas-graph",
        "card:energy-water-graph": "energy-water-graph-light", "card:energy-devices-graph": "energy-devices-graph",
        "card:energy-devices-detail-graph": "energy-devices-detail-graph", "card:power-sources-graph": "power-sources-graph",
        "card:energy-sources-table": "energy-sources-table", "card:energy-grid-balance": "energy-grid-balance",
        "card:energy-sankey": "energy-sankey", "card:power-sankey": "power-sankey",
        "card:water-sankey": "water-sankey", "card:gas-sankey": "gas-sankey",
        "card:water-flow-sankey": "water-flow-sankey", "card:gas-flow-sankey": "gas-flow-sankey",
    }.items():
        card, fx, expect = hand(case_id)
        if target == "card:shopping-list":
            card = dict(card, type="shopping-list")
        b[target] = (card, fx, expect)
    # HA's Home cards: the welcome's hand-written case, and the admin tiles on the admin tiles' fixture (updates that can
    # and can't install, an open and an ignored repair, a discovered and a user's flow). The starting card has no
    # options to sweep, and it's as tall as the window (`calc(100vh - var(--header-height))`), which a card slot's
    # capture can't settle: HomeAdminCardsTest and its compat case cover it.
    b["card:empty-state"] = hand("empty-state-welcome")
    admin = view_fixture("home-admin-tiles")
    for t in ("updates", "repairs", "discovered-devices"):
        b["card:" + t] = ({"type": t}, copy.deepcopy(admin), None)
    # Rows, in an entities card; features, in a tile; chips, in a chips card.
    rows = {
        "row:(entity)": ({"entity": E(*LIGHT)}, [LIGHT]),
        "row:(entity:sensor)": ({"entity": E("sensor", "temperature")}, [("sensor", "temperature")]),
        "row:simple-entity": ({"type": "simple-entity", "entity": E(*LIGHT)}, [LIGHT]),
        "row:toggle-entity": ({"type": "toggle-entity", "entity": E(*LIGHT)}, [LIGHT]),
        "row:attribute": ({"type": "attribute", "entity": E(*LIGHT), "attribute": "brightness"}, [LIGHT]),
        "row:section": ({"type": "section", "label": "Lights"}, []),
        "row:button": ({"type": "button", "entity": E(*LIGHT), "name": "Run"}, [LIGHT]),
        "row:call-service": ({"type": "call-service", "name": "Wake", "action": "homeassistant.update_entity"}, []),
        "row:perform-action": ({"type": "perform-action", "name": "Wake", "action": "homeassistant.update_entity"}, []),
        "row:text": ({"type": "text", "name": "Note", "text": "Bins go out tonight"}, []),
        "row:weblink": ({"type": "weblink", "name": "Help", "url": "/config"}, []),
        "row:buttons": ({"type": "buttons", "entities": [E(*LIGHT), E(*SWITCH)]}, [LIGHT, SWITCH]),
        "row:conditional": ({"type": "conditional", "conditions": [{"entity": E(*SWITCH), "state": "on"}], "row": {"entity": E(*LIGHT)}}, [LIGHT, SWITCH]),
        "row:divider": ({"type": "divider"}, []),
        "row:custom:slider-entity-row": ({"type": "custom:slider-entity-row", "entity": E(*LIGHT)}, [LIGHT]),
        "row:custom:multiple-entity-row": ({"type": "custom:multiple-entity-row", "entity": E(*LIGHT), "entities": [E(*SWITCH), {"entity": E(*SWITCH), "toggle": True}]}, [LIGHT, SWITCH]),
    }
    for target, (row, pairs) in rows.items():
        b[target] = mat({"type": "entities", "entities": [row]}, *pairs)
    features = {
        "feature:light-brightness": ({"type": "light-brightness"}, LIGHT),
        "feature:toggle": ({"type": "toggle"}, SWITCH),
        "feature:cover-open-close": ({"type": "cover-open-close"}, ("cover", "open-position")),
        "feature:fan-speed": ({"type": "fan-speed"}, ("fan", "on-speed")),
        "feature:select-options": ({"type": "select-options"}, ("select", "option")),
        "feature:numeric-input": ({"type": "numeric-input", "style": "buttons"}, ("number", "value")),
        "feature:climate-hvac-modes": ({"type": "climate-hvac-modes"}, ("climate", "heat-cool")),
        "feature:climate-fan-modes": ({"type": "climate-fan-modes"}, ("climate", "modes")),
        "feature:climate-preset-modes": ({"type": "climate-preset-modes"}, ("climate", "modes")),
        "feature:climate-swing-modes": ({"type": "climate-swing-modes"}, ("climate", "modes")),
        "feature:climate-swing-horizontal-modes": ({"type": "climate-swing-horizontal-modes"}, ("climate", "modes")),
        "feature:target-temperature": ({"type": "target-temperature"}, ("climate", "heat")),
        "feature:target-humidity": ({"type": "target-humidity"}, ("humidifier", "on")),
        "feature:humidifier-toggle": ({"type": "humidifier-toggle"}, ("humidifier", "on")),
        "feature:humidifier-modes": ({"type": "humidifier-modes"}, ("humidifier", "on")),
        "feature:cover-position": ({"type": "cover-position"}, ("cover", "open-position")),
        "feature:cover-position-favorite": ({"type": "cover-position-favorite"}, ("cover", "open-position")),
        "feature:light-color": ({"type": "light-color"}, ("light", "on-color")),
        "feature:light-color-temp": ({"type": "light-color-temp"}, ("light", "on-ct")),
        "feature:alarm-modes": ({"type": "alarm-modes"}, ("alarm_control_panel", "disarmed")),
        "feature:lock-commands": ({"type": "lock-commands"}, ("lock", "unlocked")),
        "feature:media-player-volume-slider": ({"type": "media-player-volume-slider"}, ("media_player", "playing")),
        "feature:media-player-volume-buttons": ({"type": "media-player-volume-buttons"}, ("media_player", "playing")),
        "feature:media-player-playback": ({"type": "media-player-playback"}, ("media_player", "playing")),
        "feature:area-controls": ({"type": "area-controls"}, LIGHT),
        "feature:vacuum-commands": ({"type": "vacuum-commands"}, ("vacuum", "cleaning")),
    }
    for target, (feat, pair) in features.items():
        b[target] = mat({"type": "tile", "entity": E(*pair), "features": [feat]}, pair)
    mp_fx = view_fixture("tile-media-player-features")
    for feat_type in ("media-player-source", "media-player-sound-mode"):
        b["feature:" + feat_type] = (
            {"type": "tile", "entity": "media_player.lounge", "features": [{"type": feat_type}]},
            copy.deepcopy(mp_fx),
            {"media_player.lounge": "playing"},
        )
    last_fx = view_fixture("tile-machine-features")
    gauge_fx = view_fixture("tile-bar-gauge")
    action_fx = view_fixture("tile-action-features")
    timer_fx = view_fixture("tile-timer-features")
    date_fx = view_fixture("tile-date-features")
    update_fx = view_fixture("tile-update-features")
    for feat_type, entity, state, fx in (
        ("button", "input_button.ring_doorbell", "unknown", action_fx), ("counter-actions", "counter.visits", "3", action_fx),
        ("date-set", "input_datetime.birthday", "2026-07-09", date_fx), ("update-actions", "update.hallway_display", "on", update_fx),
        ("lawn-mower-commands", "lawn_mower.garden", "mowing", last_fx), ("lock-open-door", "lock.front_door", "locked", last_fx),
        ("vacuum-fan-speed", "vacuum.robo", "cleaning", last_fx), ("bar-gauge", "sensor.phone_battery", "64", gauge_fx),
        ("timer-actions", "timer.tea", "paused", timer_fx), ("timer-presets", "timer.tea", "paused", timer_fx),
    ):
        b["feature:" + feat_type] = (
            {"type": "tile", "entity": entity, "features": [{"type": feat_type}]}, copy.deepcopy(fx), {entity: state},
        )
    light_fx = view_fixture("tile-light-features")
    for feat_type in ("light-color-favorites", "light-effect"):
        b["feature:" + feat_type] = (
            {"type": "tile", "entity": "light.living_room", "features": [{"type": feat_type}]},
            copy.deepcopy(light_fx),
            {"light.living_room": "on"},
        )
    fan_fx = view_fixture("tile-fan-features")
    for feat_type in ("fan-direction", "fan-oscillate", "fan-preset-modes"):
        b["feature:" + feat_type] = (
            {"type": "tile", "entity": "fan.bedroom_tower", "features": [{"type": feat_type}]},
            copy.deepcopy(fan_fx),
            {"fan.bedroom_tower": "on"},
        )
    forecast_fx = view_fixture("tile-forecast-features")
    # Include hourly slots inside the 6-hour window after home.json's 10:08 local now so hours_to_show=6 plots real data.
    forecast_fx["forecast"]["weather.forecast_home"]["hourly"] = [
        {"condition": "partlycloudy", "datetime": "@D+0 11:00", "temperature": 17.8, "precipitation": 0.4, "precipitation_probability": 20},
        {"condition": "cloudy", "datetime": "@D+0 12:00", "temperature": 19.2, "precipitation": 1.6, "precipitation_probability": 55},
        {"condition": "rainy", "datetime": "@D+0 13:00", "temperature": 18.5, "precipitation": 3.1, "precipitation_probability": 85},
        {"condition": "rainy", "datetime": "@D+0 14:00", "temperature": 17.1, "precipitation": 2.0, "precipitation_probability": 70},
        {"condition": "cloudy", "datetime": "@D+0 15:00", "temperature": 16.0, "precipitation": 0.5, "precipitation_probability": 30},
        {"condition": "partlycloudy", "datetime": "@D+0 16:00", "temperature": 15.2, "precipitation": 0.0, "precipitation_probability": 10},
    ] + forecast_fx["forecast"]["weather.forecast_home"]["hourly"]
    for feat_type in ("temperature-forecast", "precipitation-forecast"):
        b["feature:" + feat_type] = (
            {"type": "tile", "entity": "weather.forecast_home", "features": [{"type": feat_type}]},
            copy.deepcopy(forecast_fx),
            {"weather.forecast_home": "cloudy"},
        )
    cover_tilt_fx = view_fixture("tile-cover-tilt-features")
    for feat_type in ("cover-tilt", "cover-tilt-position", "cover-tilt-favorite"):
        b["feature:" + feat_type] = (
            {"type": "tile", "entity": "cover.venetian_blinds", "features": [{"type": feat_type}]},
            copy.deepcopy(cover_tilt_fx),
            {"cover.venetian_blinds": "open"},
        )
    valve_fx = view_fixture("tile-valve-features")
    for feat_type in ("valve-open-close", "valve-position", "valve-position-favorite"):
        b["feature:" + feat_type] = (
            {"type": "tile", "entity": "valve.garden_main", "features": [{"type": feat_type}]},
            copy.deepcopy(valve_fx),
            {"valve.garden_main": "open"},
        )
    chips = {
        "chip:entity": ({"type": "entity", "entity": E(*LIGHT)}, [LIGHT]),
        "chip:template": ({"type": "template", "entity": E(*LIGHT), "content": "Reading"}, [LIGHT]),
        "chip:weather": ({"type": "weather", "entity": E("weather", "sunny")}, [("weather", "sunny")]),
        "chip:action": ({"type": "action"}, []),
        "chip:spacer": ({"type": "spacer"}, []),
        "chip:light": ({"type": "light", "entity": E("light", "on-color")}, [("light", "on-color")]),
        "chip:alarm-control-panel": ({"type": "alarm-control-panel", "entity": E("alarm_control_panel", "armed-away")}, [("alarm_control_panel", "armed-away")]),
        "chip:back": ({"type": "back"}, []),
        "chip:menu": ({"type": "menu"}, []),
        "chip:quickbar": ({"type": "quickbar"}, []),
    }
    for target, (chip, pairs) in chips.items():
        b[target] = mat({"type": "custom:mushroom-chips-card", "chips": [chip]}, *pairs)
    return b


def inner(target, card):
    """The object a target's fields live in: the card, or its one row, feature or chip."""
    kind = target.split(":", 1)[0]
    if kind == "row":
        return card["entities"][0]
    if kind == "feature":
        return card["features"][0]
    if kind == "chip":
        return card["chips"][0]
    return card


def minimal(target, card, fields):
    """[card] cut to its type, the fields the type requires, and KEEP."""
    card = copy.deepcopy(card)
    obj = inner(target, card)
    for k in list(obj):
        if k == "type" or k in KEEP or k in KEEP_FOR.get(target, ()) or fields.get(k, {}).get("required"):
            continue
        del obj[k]
    return card


# ---- values for `$set`

# A plain value for a field left to "any value", by its name first, then its kind. Made up, and the same everywhere.
SAMPLES = {
    "icon": "mdi:lamp", "badge_icon": "mdi:alert-circle", "name": "Reading Lamp", "title": "Living Room", "heading": "Living Room",
    "primary": "Reading Lamp", "secondary": "Warm white", "subtitle": "All quiet", "content": "Hello **there**",
    "color": "red", "icon_color": "red", "badge_color": "orange", "badge_text": "3", "text": "Bins go out tonight",
    "unit": "kWh", "attribute": "brightness", "state_content": "last_changed", "theme": "", "format": "relative",
    "aspect_ratio": "2:1", "footer": None, "header": None, "min": 10, "max": 40, "hours_to_show": 6, "columns": 3,
    "column_width": "50%", "precision": 2, "decimals": 2, "hide_state": True, "show_name": False, "show_icon": False,
    "show_state": False, "picture": "/local/vitro-harness-fixtures/images/album.png",
    "entity_picture": "/local/vitro-harness-fixtures/images/person.png", "action_name": "Go",
    "image": "/local/vitro-harness-fixtures/images/album.png", "state_image": None, "camera_view": "auto",
    "features": [{"type": "toggle"}], "label": "Lounge", "sub_button": None, "time_format": "relative",
    "secondary_info": "last-changed", "time_zone": "Europe/Berlin", "entity": E("switch", "on"), "period": "day", "chart_type": "line", "days_to_show": 7, "fit_mode": "cover",
}
KIND_SAMPLES = {"string": "Lounge", "number": 2, "boolean": True, "array": None, "object": None, "any": None}

# A value for one target's field that no single sample fits: an object or a list whose shape is the card's own, or a
# flag read as "any" (`x ?? d`) whose type only the card's editor states. Each is the smallest config that takes the
# arm's path in the source at its pin (the file and line are the field's `reads` in branches.json); the entities are
# the base config's own or the sample entity, which joins the fixture. Ranked from the community sample of the island
# census (docs/research/vitro-island-census.md): the fields real dashboards set most come first.
F_SWITCH = SAMPLES["entity"]
ALBUM = "/local/vitro-harness-fixtures/images/album.png"
FIELD_SAMPLES = {
    # mini-media-player's `--mmp-unit` is 40 px times `scale` (main.ts:349-352); Vitro claims 1 to 1.25, where HA's 48 px
    # icon buttons still hold their icons (past that they grow, and the card goes to its island): the sample is the
    # largest scale it claims.
    ("card:custom:mini-media-player", "scale"): 1.25,
    # hui-gauge-card.ts: the old format's thresholds and the new format's segments (the base reads 74 %)
    ("card:gauge", "severity"): {"green": 0, "yellow": 50, "red": 80},
    # (hex with digits only: the case id carries the colors without their `#`, and "db4437" there reads as a MAC
    # fragment to the capture's scrub; a named color would be handed to HA's frontend, not drawn by Vitro)
    ("card:gauge", "segments"): [{"from": 0, "color": "#993333"}, {"from": 25, "color": "#996600"}, {"from": 50, "color": "#339933"}],
    # Bubble Card's editor: switches (bubble-card-editor.js), read with `??` (state-content.js, base-card/changes.js);
    # each the value that isn't the default, so the arm draws something the base doesn't. show_attribute, force_icon
    # and scrolling_effect draw only with what FIELD_CONTEXT gives them.
    ("card:custom:bubble-card", "show_last_changed"): True,
    ("card:custom:bubble-card", "show_last_updated"): True,
    ("card:custom:bubble-card", "show_attribute"): True,
    ("card:custom:bubble-card", "scrolling_effect"): False,
    ("card:custom:bubble-card", "use_accent_color"): True,
    ("card:custom:bubble-card", "force_icon"): True,
    # components/slider: read with no literal to compare with (FIELD_CONTEXT makes the button a slider)
    ("card:custom:bubble-card", "invert_slider_value"): True,
    ("card:custom:bubble-card", "slider_fill_orientation"): "right",
    # hui-entity-filter-card.ts: the card the matching entities go to, over its `entities` base
    ("card:entity-filter", "card"): {"type": "glance"},
    # hui-image.ts: a picture per state and a CSS filter per state, keyed by the state of the card's `entity`
    # (picture-entity's base light is off; FIELD_CONTEXT gives the other two the sample switch, which is on: without an
    # entity hui-image keys them on "unavailable"). The filter isn't grayscale(100%), hui-image's own for an entity
    # that is off, so the arm draws something the entity alone doesn't.
    ("card:picture-entity", "state_image"): {"off": ALBUM},
    ("card:picture-entity", "state_filter"): {"off": "sepia(100%)"},
    ("card:picture-glance", "state_image"): {"on": ALBUM},
    ("card:picture-glance", "state_filter"): {"on": "sepia(100%)"},
    ("card:picture-elements", "state_image"): {"on": ALBUM},
    ("card:picture-elements", "state_filter"): {"on": "sepia(100%)"},
    # media-player-card-config.ts: every control the card has, in its editor's order (the playing sample player has
    # power, skipping, pause and the volume slider and mute; the card draws only those, and the media control first)
    ("card:custom:mushroom-media-player-card", "media_controls"): ["on_off", "shuffle", "previous", "play_pause_stop", "next", "repeat"],
    ("card:custom:mushroom-media-player-card", "volume_controls"): ["volume_set", "volume_mute", "volume_buttons"],
    # stack-in-card.ts: what the stack keeps of its children's look (each false unless kept)
    ("card:custom:stack-in-card", "keep"): {"background": True, "margin": True},
    # hui-entities-card.ts: a header and a footer element (createHeaderFooterElement)
    ("card:entities", "header"): {"type": "picture", "image": "/local/vitro-harness-fixtures/images/album.png"},
    ("card:entities", "footer"): {"type": "buttons", "entities": [E(*LIGHT), E(*SWITCH)]},
    # hui-heading-card.ts: one entity badge
    ("card:heading", "badges"): [{"type": "entity", "entity": F_SWITCH}],
    # Mushroom: the controls each card shows for the modes and commands it's given
    ("card:custom:mushroom-climate-card", "hvac_modes"): ["heat", "off"],
    ("card:custom:mushroom-alarm-control-panel-card", "states"): ["armed_home", "armed_away"],
    ("card:custom:mushroom-vacuum-card", "commands"): ["start_pause", "return_home"],
    # HA's tile features: the modes, controls and commands each shows instead of its defaults (the base climate has
    # off, heat, cool and heat_cool; the base player plays and supports every control; the base vacuum every command)
    ("feature:climate-hvac-modes", "hvac_modes"): ["heat", "off"],
    ("feature:humidifier-modes", "modes"): ["eco"],
    ("feature:alarm-modes", "modes"): ["armed_home", "disarmed"],
    ("feature:media-player-playback", "controls"): ["media_play_pause", "media_stop", "volume_mute", "shuffle"],
    ("feature:vacuum-commands", "commands"): ["start_pause", "clean_spot", "locate"],
    # hui-thermostat-card.ts: a feature its editor offers (the base climate has off and heat)
    ("card:thermostat", "features"): [{"type": "climate-hvac-modes"}],
    # hui-humidifier-card.ts: the feature HA's card picker adds to every new one
    ("card:humidifier", "features"): [{"type": "humidifier-toggle"}],
    # hui-alarm-panel-card.ts: the buttons instead of the ones the entity supports
    ("card:alarm-panel", "states"): ["arm_away", "arm_night"],
    # hui-sensor-card.ts: the line graph's limits (the base reads about 1017 hPa; FIELD_CONTEXT draws the graph)
    ("card:sensor", "limits"): {"min": 1000, "max": 1030},
    # hui-divider-row.ts: a style map
    ("row:divider", "style"): {"height": "2px", "margin": "8px 0"},
    # layout-card.ts: entity rows instead of `cards` (each becomes an entity card)
    ("card:custom:layout-card", "entities"): [{"entity": "light.bedroom_accent"}, {"entity": "light.reading_lamp"}],
    # hui-area-card.ts: the binary sensor classes shown as alerts, the sensor classes shown as readings, and the
    # entities neither counts (FIELD_ENTITIES puts an entity of the class in the area)
    ("card:area", "alert_classes"): ["motion"],
    ("card:area", "sensor_classes"): ["temperature"],
    ("card:area", "exclude_entities"): ["binary_sensor.binary_sensor_motion"],
    # hui-logbook-card.ts: a target instead of `entities` (FIELD_WITH drops them), and the states it lists
    ("card:logbook", "target"): {"entity_id": "light.bedroom_accent"},
    ("card:logbook", "state_filter"): ["on"],
    # hui-todo-list-card.ts: only the items due by the end of today (the base's items are due from 3 days ago to in 12)
    ("card:todo-list", "due_date_period"): {"calendar": {"period": "day"}},
    ("card:shopping-list", "due_date_period"): {"calendar": {"period": "day"}},
    # hui-entity-filter-card.ts: a state condition instead of `state_filter` (HA refuses both at once: FIELD_WITH)
    ("card:entity-filter", "conditions"): [{"condition": "state", "state": "on"}],
    # auto-entities main.ts: the card shown when nothing matches (FIELD_CONTEXT makes the filter match nothing), and
    # entities listed before the filter's
    ("card:custom:auto-entities", "else"): {"type": "markdown", "content": "No open blinds"},
    ("card:custom:auto-entities", "entities"): ["cover.office_blind"],
    # Forecast features default to 7 days, so sweep days_to_show with 3 to prove the option changes the chart (#4073).
    ("feature:temperature-forecast", "days_to_show"): 3,
    ("feature:precipitation-forecast", "days_to_show"): 3,
}

# A field no sample value draws anything for in the harness, with why: its value arms have no case.
NO_SAMPLE = {
    # style-processor.js:407: `!default` leaves out a `default` module only when the user's module YAML (or the modules
    # sensor) has one, and the harness serves neither, so ["!default"] draws exactly what the base draws
    ("card:custom:bubble-card", "modules"): "`!default` only drops a user's own `default` module (style-processor.js), "
                                            "and the harness has no module YAML: nothing to leave out",
    # mod-card.ts:78: report_size only changes getCardSize() (masonry column balancing), not how the card itself draws
    ("card:custom:mod-card", "report_size"): "`report_size` only affects getCardSize() for masonry column balancing, "
                                             "so a lone card in a sections view draws identically to the base",
}

# A value for one key of an object field, for an arm that sets it ({"keep": {"margin": "$set"}}). The key joins the
# field's value in the base config, so the rest of it (auto-entities' `include`) still draws.
SUB_SAMPLES = {
    # stack-in-card.ts: each flag of `keep`
    ("card:custom:stack-in-card", "keep", "background"): True,
    ("card:custom:stack-in-card", "keep", "border_radius"): True,
    ("card:custom:stack-in-card", "keep", "box_shadow"): True,
    ("card:custom:stack-in-card", "keep", "margin"): True,
    ("card:custom:stack-in-card", "keep", "outer_padding"): True,
    # auto-entities main.ts: an exclude filter over the base's include, and a page of the sorted list
    ("card:custom:auto-entities", "filter", "exclude"): [{"entity_id": "cover.patio"}],
    ("card:custom:auto-entities", "sort", "count"): 2,
    ("card:custom:auto-entities", "sort", "first"): 1,
    # hui-logbook-card.ts: the same target as FIELD_SAMPLES' (one case for both arms)
    ("card:logbook", "target", "entity_id"): "light.bedroom_accent",
    # auto-entities main.ts: entity ids from a template (rendered by HA; a result that is a string is split on commas)
    ("card:custom:auto-entities", "filter", "template"): "{{ 'cover.office_blind' }}",
    # layout-card's layouts (base-column-layout.ts for masonry, grid.ts): the base is a grid, so the keys only the
    # column layouts read start from a masonry layout instead (FIELD_WITH)
    ("card:custom:layout-card", "layout", "card_margin"): "16px 4px",
    ("card:custom:layout-card", "layout", "column_widths"): "1fr 2fr",
    ("card:custom:layout-card", "layout", "height"): "100px",
    ("card:custom:layout-card", "layout", "margin"): "0px 16px 0px 16px",
    ("card:custom:layout-card", "layout", "max_cols"): 1,
    ("card:custom:layout-card", "layout", "max_width"): 400,
    ("card:custom:layout-card", "layout", "mediaquery"): {"(min-width: 0px)": {"grid-template-columns": "1fr 1fr 1fr"}},
    ("card:custom:layout-card", "layout", "min_height"): 2,
    ("card:custom:layout-card", "layout", "padding"): "16px 0px 16px 0px",
    ("card:custom:layout-card", "layout", "reflow"): True,
    ("card:custom:layout-card", "layout", "rtl"): True,
    ("card:custom:layout-card", "layout", "width"): 200,
    # the picture cards: an image given as a media selection ({media_content_id}) rather than a path; use album.png so
    # the rendered image differs from each card's favicon base and proves the object form is loaded (#3353)
    ("card:picture", "image", "media_content_id"): "/local/vitro-harness-fixtures/images/album.png",
    ("card:picture-entity", "image", "media_content_id"): "/local/vitro-harness-fixtures/images/album.png",
    ("card:picture-glance", "image", "media_content_id"): "/local/vitro-harness-fixtures/images/album.png",
    ("card:picture-elements", "image", "media_content_id"): "/local/vitro-harness-fixtures/images/album.png",
    ("card:picture-elements", "dark_mode_image", "media_content_id"): "/local/vitro-harness-fixtures/images/album.png",
}

# Two tiles with a colored `box-shadow` of their own.
SHADOWED_TILES = [{"type": "tile", "entity": e, "card_mod": {"style": "ha-card { box-shadow: 0 0 6px 2px rgba(255,120,0,0.6); }"}}
                  for e in (E("light", "on-dimmed"), E("switch", "on"))]

# Other fields an arm's path needs besides its own, by (target, field, key) (key None for the whole field): `"unset"`
# drops one. A field of its own here is the base its key joins instead of the base config's value.
MASONRY = {"layout_type": "masonry", "layout": {}}
# Two masonry columns: the base's card is about 500 px wide, and masonry makes floor(width / layout.width) columns
# (300 px each unless set), so with the default it has one, and the keys that place cards in columns change nothing.
# Masonry also fills a column until its cards weigh min_height (5 unless set) and drops the columns left empty, so the
# base's four tiles (1 each) need min_height 2 to reach the second column: with width 200 alone it draws one column
# (2026-12-02, the capture host). min_height's own arm starts from the width alone and is what draws the two.
MASONRY_2 = {"layout_type": "masonry", "layout": {"width": 200, "min_height": 2}}
MASONRY_W200 = {"layout_type": "masonry", "layout": {"width": 200}}
FIELD_WITH = {
    # base-column-layout.ts and masonry.ts read these; grid.ts doesn't
    **{("card:custom:layout-card", "layout", k): MASONRY for k in ("card_margin", "max_width", "reflow", "width")},
    # ...and these only change a layout of more than one column (max_cols caps the count, min_height fills a column
    # before the next, rtl orders them, column_widths sizes them): two, so each compares with the width case
    **{("card:custom:layout-card", "layout", k): MASONRY_2 for k in ("column_widths", "max_cols", "rtl")},
    ("card:custom:layout-card", "layout", "min_height"): MASONRY_W200,
    # hui-logbook-card.ts: `entities` comes before `target` (validateTarget)
    ("card:logbook", "target", None): {"entities": "unset"},
    ("card:logbook", "target", "entity_id"): {"entities": "unset"},
    ("card:entity-filter", "conditions", None): {"state_filter": "unset"},
    # stack-in-card.ts _updateStyle: a kept box-shadow is the cards' own, and HA's default theme has none
    ("card:custom:stack-in-card", "keep", "box_shadow"): {"cards": SHADOWED_TILES},
    # hui-area-card.ts: exclude_entities is read only for the alert and sensor classes asked for, so it leaves out the
    # area's motion sensor (FIELD_ENTITIES) from the motion alert the alert_classes case draws
    ("card:area", "exclude_entities", None): {"alert_classes": ["motion"]},
}

# The keys of `layout` that only layout-card's column layouts read (base-column-layout.ts, masonry.ts): their defaults, which
# take no sample value and so nothing from FIELD_WITH, would draw the base, a grid.
COLUMN_LAYOUT_KEYS = tuple(k for (t, f, k), w in FIELD_WITH.items() if (t, f) == ("card:custom:layout-card", "layout"))

BUBBLE_SLIDER = {"button_type": "slider", "show_state": True}

# Other fields every arm of a field is drawn with, by (target, field), where the field changes the drawing only in their
# presence: its arm left out, drawn with them too, is then the case its other arms compare with (unchanged_drawings).
FIELD_CONTEXT = {
    # entity-chip.ts only displays the configured name when computeInfoDisplay selects it (#2389).
    ("chip:entity", "name"): {"content_info": "name"},
    ("chip:light", "name"): {"content_info": "name"},
    ("chip:alarm-control-panel", "name"): {"content_info": "name"},
    # state-content.js legacyStateContent: show_attribute shows `attribute`, and nothing without one
    ("card:custom:bubble-card", "show_attribute"): {"attribute": "brightness"},
    # text-scrolling.js: the same name must overflow even on the widest device card to exercise both layouts.
    ("card:custom:bubble-card", "scrolling_effect"): {
        "name": f"Ceiling Light Over The Desk In The {matrix.LONG_ROOM} Between The Bookshelves And The East Window",
    },
    # icon.js getImage: force_icon draws the icon instead of the entity's picture, and the base light has none
    ("card:custom:bubble-card", "force_icon"): {"entity": E("person", "picture")},
    # components/slider: only a slider reads these, on a light that has a color and a white, or on a cover
    **{("card:custom:bubble-card", f): dict(BUBBLE_SLIDER, entity=E("light", "on-color")) for f in (
        "allow_light_slider_to_0", "hue_force_saturation", "invert_slider_value", "light_slider_type", "light_transition_time", "max_value",
        "min_value", "slider_fill_orientation", "slider_value_position", "step", "tap_to_slide")},
    ("card:custom:bubble-card", "cover_slider_type"): dict(BUBBLE_SLIDER, entity=E("cover", "open-position")),
    # hui-sensor-card.ts: limits are read only for `graph: line`
    ("card:sensor", "limits"): {"graph": "line"},
    # hui-image.ts: the state keys are the card's `entity`'s state (FIELD_SAMPLES)
    ("card:picture-glance", "state_image"): {"entity": F_SWITCH},
    ("card:picture-glance", "state_filter"): {"entity": F_SWITCH},
    ("card:picture-elements", "state_image"): {"entity": F_SWITCH},
    ("card:picture-elements", "state_filter"): {"entity": F_SWITCH},
    # auto-entities main.ts render: `else` is drawn only when the filter matches nothing (the base's covers are open)
    ("card:custom:auto-entities", "else"): {"filter": {"include": [{"entity_id": "cover.office_blind", "state": "closed"}]}},
    # hui-attribute-row / hui-simple-entity-row / hui-toggle-entity-row: `time_format` only formats a date-valued
    # attribute, a TIMESTAMP_STATE_DOMAINS entity (common/const.ts), or a row's secondary_info timestamp
    ("row:attribute", "time_format"): {"entity": E("media_player", "playing"), "attribute": "media_position_updated_at"},
    ("row:simple-entity", "time_format"): {"entity": "button.restart"},
    ("row:toggle-entity", "time_format"): {"secondary_info": "last_changed"},
    # hours_to_show is read only when forecast_type is hourly (#4073).
    ("feature:temperature-forecast", "hours_to_show"): {"forecast_type": "hourly"},
    ("feature:precipitation-forecast", "hours_to_show"): {"forecast_type": "hourly"},
}

# Custom fixture states for fields that need a TIMESTAMP_STATE_DOMAINS entity not in matrix.DOMAINS.
FIELD_STATES = {
    ("row:simple-entity", "time_format"): (
        "button.restart",
        {"state": "@-1h", "last_changed": "-1h", "attributes": {"friendly_name": "Restart"}},
        {"ei": "button.restart", "pl": "demo"},
    ),
}

# Entities an arm's path needs in the fixture, by (target, field): [(domain, variant)] and the area they're in. (An
# entity of the state matrix that a value or FIELD_CONTEXT names joins the fixture by itself.)
FIELD_ENTITIES = {
    ("card:area", "alert_classes"): ([("binary_sensor", "motion")], "kitchen"),
    ("card:area", "sensor_classes"): ([("sensor", "temperature")], "kitchen"),
    ("card:area", "exclude_entities"): ([("binary_sensor", "motion")], "kitchen"),
}

# The state matrix's entities by id: one a value names (exactly, as a whole string) joins the case's fixture.
MATRIX_ENTITIES = {E(d, v): (d, v) for d, spec in matrix.DOMAINS.items() for v in spec["states"]}


def named_entities(value):
    """The state matrix entities [value] names: each string in it, at any depth, that is one's id."""
    if isinstance(value, str):
        return [MATRIX_ENTITIES[value]] if value in MATRIX_ENTITIES else []
    if isinstance(value, dict):
        value = list(value.values())
    if isinstance(value, list):
        return [p for v in value for p in named_entities(v)]
    return []

# Fields that only change what a tap does, where the name doesn't say so (BEHAVIOR). Leaving one out is the base's.
BEHAVIOR_FIELDS = {
    ("chip:quickbar", "mode"),  # quickbar-chip.ts chooses the shortcut only on a tap.
    # Bubble Card: the tap, hold and double-tap actions of the button (base-card/create.js addActions)
    ("card:custom:bubble-card", "button_action"),
}

# A chip that draws, next to a chip that draws nothing (a chip of an entity with no entity), so the chips card has
# something to compare: the case checks that the empty chip leaves no trace.
CHIP_NEIGHBOR = {"type": "action"}


def sample(field, kind, base_value, target=None):
    if base_value is not None:
        return base_value
    if (target, field) in FIELD_SAMPLES:
        return copy.deepcopy(FIELD_SAMPLES[(target, field)])
    if field in SAMPLES:
        return SAMPLES[field]
    for k in kind.split("|"):
        if KIND_SAMPLES.get(k) is not None:
            return KIND_SAMPLES[k]
    return None


def resolve(value, field, kind, base_value, target=None):
    """An arm's value as a config value, or (None, why) when there is none to write."""
    if value == "$unset":
        return "unset", None
    if value == "$set":
        v = sample(field, kind, base_value, target)
        return (v, None) if v is not None else (None, "no sample value for this kind of field")
    if isinstance(value, dict):
        out, merge = {}, False
        for k, v in value.items():
            if v == "$set":
                if isinstance(base_value, dict) and k in base_value:
                    v = base_value[k]
                elif (target, field, k) in SUB_SAMPLES:
                    v = copy.deepcopy(SUB_SAMPLES[(target, field, k)])
                else:
                    return None, "no sample value for a sub-field"
                merge = True
            out[k] = v
        if merge and isinstance(base_value, dict):
            out = dict(copy.deepcopy(base_value), **out)
        return out, None
    return value, None


def slug(v):
    if v == "unset":
        return "unset"
    if v == "":
        return "empty"
    if v is None:
        return "null"
    if v == []:
        return "empty-list"
    if v is True:
        return "true"
    if v is False:
        return "false"
    s = re.sub(r"[^a-z0-9]+", "-", json.dumps(v, ensure_ascii=False).lower()).strip("-")
    return s[:40] or "value"


def target_slug(target):
    kind, name = target.split(":", 1)
    name = name.replace("custom:", "").replace("mushroom-", "mushroom-").removesuffix("-card")
    name = name.replace("(entity:sensor)", "entity-sensor").replace("(entity)", "entity")
    return name if kind == "card" else f"{kind}-{name}"


BEHAVIOR = re.compile(r"(^|_)(tap|hold|double_tap)_action$")

# The null axis (#1866): a YAML key left empty (`name:`) reaches a card as JSON null, which no branch in the source
# names, and which a card can read three ways: as left out (`config.x ? …`), as set (`config.x !== undefined`), or, on
# Android's org.json, as the text "null" (`optString`). So each string field Vitro claims gets one more arm, `null`
# (`s-<target>-<field>-null`), and HA's drawing of it is the spec. The targets it runs on, by glob: the families whose
# references have been captured so far. Widen it a family at a time (each new case needs its HA reference).
NULL_AXIS = (
    "card:tile", "card:entity", "card:button", "card:heading", "row:*",
    "card:custom:mushroom-*", "chip:*", "feature:*",
    "card:clock", "card:date", "card:area", "card:markdown",
    "card:custom:mini-media-player",
    "card:light", "card:thermostat", "card:humidifier", "card:alarm-panel", "card:media-control",
    "card:weather-forecast", "card:gauge", "card:sensor", "card:plant-status", "card:entity-button",
    "card:alert", "card:empty-state", "card:home-summary", "card:shortcut",
    "card:picture", "card:picture-elements", "card:picture-entity", "card:picture-glance",
    "card:shopping-list",
    "card:entities", "card:glance", "card:toggle-group", "card:grid", "card:history-graph", "card:logbook",
    "card:calendar", "card:todo-list", "card:statistic", "card:statistics-graph",
    "card:iframe", "card:custom:auto-entities", "card:custom:layout-card", "card:custom:stack-in-card",
    "card:energy-*", "card:power-*", "card:water-*",
)
NULL_ARM = {"value": None, "from": ["#1866: a YAML key left empty reaches the card as JSON null"]}


def null_arm(target, field, spec, claimed):
    """Whether [field] of [target] gets the null axis's arm: a string field Vitro claims, on a target NULL_AXIS names."""
    return ("string" in spec["kind"].split("|") and field in claimed and not BEHAVIOR.search(field)
            and any(fnmatch.fnmatchcase(target, g) for g in NULL_AXIS))

# Cases without a usable HA reference, including the deliberate difference in docs/vitro-differences.md (#3369).
UNCAPTURED = {
    "s-bubble-card_type-pop-up": "a Bubble Card pop-up draws nothing until it opens",
    **{f"s-layout-layout_type-{arm}": "HA 2026.11 and later draw it blank, and Vitro draws HA 2026.10's masonry columns (#3369)"
       for arm in ("unset", "null")},
}


def uncaptured_id(target, field, value):
    return re.sub(r"-+", "-", f"{PREFIX}{target_slug(target)}-{field}-{slug(value)}")


def join_fixture(fx, expect, pairs, area=None):
    """[fx] and [expect] with the entities of [(domain, variant)] joined, in [area] when given."""
    eids, sfx = matrix.fixture(pairs)
    if area:
        for reg in sfx["entities"]:
            reg["ai"] = area
    cfx = copy.deepcopy(fx)
    cfx.setdefault("states", {}).update(sfx["states"])
    for k in ("entities", "devices"):
        cfx[k] = cfx.get(k, []) + [x for x in sfx.get(k, []) if x not in cfx.get(k, [])]
    return cfx, dict(expect or {}, **{e: sfx["states"][e]["state"] for e in eids})


def read_by_other_bubble_card(target, card, spec):
    """The Bubble Card types that alone read a field ("pop-up"), or None when the base's own type or shared code reads it
    too. `custom:bubble-card` is one element for all of them, each `card_type` with its files in src/cards/<type>, so such
    a field changes nothing on the base. The open pop-up is drawn by the device run's `bubble-pop-up-*` cases."""
    if target != "card:custom:bubble-card":
        return None
    types = {m.group(1) if (m := re.match(r"src/cards/([\w-]+)/", r)) else None for r in spec.get("reads") or [None]}
    return None if None in types or card.get("card_type") in types else " and ".join(sorted(types))


def draws_nothing(target, card):
    """A config HA (and Vitro) draws as nothing at all, so the capture has no card to crop: a chips card with no
    chips, a mod-card without `card:` (empty transparent `<ha-card modcard>`), or a chip whose one chip is a spacer or
    an entity, weather, light or alarm chip with no entity (Mushroom renders no chip). Found by the capture of 2026-11-28."""
    if target == "card:custom:mushroom-chips-card":
        return not card.get("chips")
    if target == "card:custom:mod-card":
        return not card.get("card")
    if not target.startswith("chip:"):
        return False
    return all(chip_draws_nothing(chip) for chip in card["chips"])


def chip_draws_nothing(chip):
    return chip.get("type") == "spacer" or (
        chip.get("type") in ("entity", "weather", "light", "alarm-control-panel") and not chip.get("entity"))


def plan(native=None):
    """Every case and every arm: (cases {id: case}, arms [{target, field, arm, claimed, case|skip}])."""
    with open(BRANCHES, encoding="utf-8") as fh:
        branches = json.load(fh)
    native = load_native_options() if native is None else native
    base = bases()
    cases, arms = {}, []
    by_config, base_case, controls = {}, {}, []

    def add(target, title, card, fx, expect, covers):
        key = json.dumps(card, sort_keys=True)
        if key in by_config:
            cid = by_config[key]
            cases[cid]["branches"].extend(covers)
            return cid
        cid = f"{PREFIX}{target_slug(target)}-{covers[0]['field']}-{covers[0]['arm']}" if covers[0]["field"] else f"{PREFIX}{target_slug(target)}-base"
        cid = re.sub(r"-+", "-", cid)
        if cid in UNCAPTURED:
            return None
        n = 2
        while cid in cases:
            cid = f"{cid.rstrip('0123456789-')}-{n}"
            n += 1
        case = {"title": title, "generated": MARK, "frames": ["s1"], "branches": list(covers)}
        if expect:
            case["expect"] = expect
        case["card"] = card
        # On a cold load HA's lazy upgrade clears the list picked by the first render (#2431).
        # Visit the explicit list first. Keep the state it will pick in the measured case's replay.
        if target == "card:shopping-list" and card.get("entity") is None:
            explicit = base[target][0]
            entity = explicit["entity"]
            case["warmup_card"] = explicit
            case["expect"] = {entity: fx["states"][entity]["state"]}
        patch = ORACLE_PATCHES.get(cid) or ORACLE_TARGETS.get(target)
        case["fixture"] = {"oracle_patch": patch, **fx} if patch else fx
        cases[cid] = case
        by_config[key] = cid
        return cid

    for target, t in sorted(branches["targets"].items()):
        claimed = claimed_keys(target, native)
        if target not in base:
            if t.get("fields"):
                # `section`: the extractor reads a view's grid section (hui-grid-section.ts), while a `type: section`
                # card is HA's error card; its arms have no config of their own to try
                why = "a `type: section` card is HA's error card: no config draws these arms" if target == "card:section" else "no minimal config for this target"
                for f, spec in t["fields"].items():
                    for a in spec["arms"]:
                        arms.append({"target": target, "field": f, "arm": a["value"], "claimed": f in claimed, "skip": why})
            continue
        card0, fx, expect = base[target]
        fields = t.get("fields", {})
        card = minimal(target, card0, fields)
        if draws_nothing(target, card):
            for f, spec in sorted(fields.items()):
                for a in spec["arms"]:
                    arms.append({"target": target, "field": f, "arm": a["value"], "claimed": f in claimed, "skip": "HA draws nothing for its minimal config: no card to compare"})
            continue
        base_case[target] = add(target, f"{target}: minimal config (branch sweep)", card, fx, expect, [{"field": None, "arm": "base"}])
        if target in SAME_CODE:
            for f, spec in sorted(fields.items()):
                for a in spec["arms"]:
                    arms.append({"target": target, "field": f, "arm": a["value"], "claimed": f in claimed, "skip": f"covered by {SAME_CODE[target]}'s: one class in HA and one in Vitro"})
            continue
        for f, spec in sorted(fields.items()):
            values = list(spec["arms"])
            # Mushroom defaults content_info with ??, but its enum omits the empty string that hides the label.
            if (target, f) == ("chip:entity", "content_info") and not any(a["value"] == "" for a in values):
                values.append({"value": "", "from": ["#2389: entity-chip.ts computeInfoDisplay"]})
            if null_arm(target, f, spec, claimed):
                values.append(NULL_ARM)
            for a in values:
                rec = {"target": target, "field": f, "arm": a["value"], "claimed": f in claimed}
                if BEHAVIOR.search(f) or spec["kind"] == "action" or ((target, f) in BEHAVIOR_FIELDS and a["value"] != "$unset"):
                    rec["skip"] = "behavior: changes what a tap does, not the drawing"
                    arms.append(rec)
                    continue
                other = read_by_other_bubble_card(target, card, spec)
                if other:
                    rec["skip"] = f"only Bubble's {other} reads it, and the base is a {card['card_type']}: it would draw the base"
                    arms.append(rec)
                    continue
                obj = inner(target, card)
                literals = [x["value"] for x in spec["arms"] if isinstance(x["value"], str) and x["value"] and not x["value"].startswith("$")]
                if a["value"] == "$set" and literals and inner(target, card0).get(f) is None:
                    # "any value" of a field with an enum: its values are the arms, a made-up one would be invalid
                    rec["skip"] = "covered by the field's own values"
                    arms.append(rec)
                    continue
                # FIELD_WITH and FIELD_ENTITIES hold for the arms that take a sample value, not the field's literals;
                # FIELD_CONTEXT for every arm
                sampled = a["value"] == "$set" or (isinstance(a["value"], dict) and "$set" in a["value"].values())
                if not sampled and (target, f) == ("card:custom:layout-card", "layout") and isinstance(a["value"], dict) and a["value"].keys() <= set(COLUMN_LAYOUT_KEYS):
                    rec["skip"] = "only the column layouts read it, and the base is a grid: it would draw the base"
                    arms.append(rec)
                    continue
                if sampled and (target, f) in NO_SAMPLE:
                    rec["skip"] = NO_SAMPLE[(target, f)]
                    arms.append(rec)
                    continue
                key = next(iter(a["value"])) if isinstance(a["value"], dict) and len(a["value"]) == 1 else None
                with_ = dict(FIELD_CONTEXT.get((target, f), {}), **(FIELD_WITH.get((target, f, key), {}) if sampled else {}))
                base_value = with_[f] if f in with_ else inner(target, card0).get(f)
                value, why = resolve(a["value"], f, spec["kind"], base_value, target)
                if why:
                    rec["skip"] = why
                    arms.append(rec)
                    continue
                # An arm whose value comes from the tables above claims to draw what its control doesn't: the same
                # config with the field as the minimal config has it (and FIELD_WITH's, FIELD_CONTEXT's fields kept).
                tabled = sampled and ((target, f) in FIELD_SAMPLES or (target, f) in FIELD_ENTITIES or bool(with_) or (
                    isinstance(a["value"], dict) and any((target, f, k) in SUB_SAMPLES for k, v in a["value"].items() if v == "$set")))
                c = copy.deepcopy(card)
                o = inner(target, c)
                also = []
                for k, v in with_.items():
                    if k == f:
                        continue
                    if v == "unset":
                        o.pop(k, None)
                    else:
                        o[k] = copy.deepcopy(v)
                    also.append(f"with {k} {'left out' if v == 'unset' else '= ' + json.dumps(v, ensure_ascii=False)}")
                if value == "unset":
                    o.pop(f, None)
                else:
                    o[f] = value
                if target.startswith("chip:") and chip_draws_nothing(o) and draws_nothing(target, c):
                    c["chips"].append(copy.deepcopy(CHIP_NEIGHBOR))
                    also.append(f"next to a chip that draws ({json.dumps(CHIP_NEIGHBOR)})")
                if draws_nothing(target, c):
                    rec["skip"] = "HA draws nothing for it: no card to compare"
                    arms.append(rec)
                    continue
                cfx, cexpect = fx, expect
                pairs, area = FIELD_ENTITIES.get((target, f), ([], None)) if sampled else ([], None)
                if pairs:
                    cfx, cexpect = join_fixture(fx, expect, pairs, area)
                # a matrix entity the value or the context names joins the fixture, as any entity a case names (the
                # sample switch as `entity`, or in a heading's badge), compared as a whole string: a longer id that
                # starts with it is another entity
                named = [p for p in dict.fromkeys(named_entities([value] + list(with_.values()))) if E(*p) not in cfx.get("states", {})]
                if named:
                    cfx, cexpect = join_fixture(cfx, cexpect, named)
                if (target, f) in FIELD_STATES:
                    eid, st, reg = FIELD_STATES[(target, f)]
                    cfx = copy.deepcopy(cfx)
                    cfx.setdefault("states", {})[eid] = copy.deepcopy(st)
                    cfx.setdefault("display", {}).setdefault("entities", []).append(copy.deepcopy(reg))
                    if not str(st["state"]).startswith("@"):
                        cexpect = dict(cexpect, **{eid: st["state"]})
                # Mushroom's default name comes from the device and entity registry. The matrix light's
                # friendly_name is identical, so leave it out to distinguish the two paths (#2389).
                if target == "chip:entity" and o.get("content_info") == "name" and o.get("name") is None:
                    cfx = copy.deepcopy(cfx)
                    cfx["states"][o["entity"]]["attributes"].pop("friendly_name", None)
                # an arm on one key of an object is named by that key, not by the base's keys it joined
                label = {k: value[k] for k in a["value"]} if isinstance(a["value"], dict) and isinstance(value, dict) else value
                title = f"{target}: {f} = {'left out' if value == 'unset' else json.dumps(value, ensure_ascii=False)}"
                if also:
                    title += ", " + ", ".join(also)
                cid = add(target, f"{title} (branch sweep)", c, cfx, cexpect, [{"field": f, "arm": slug(label)}])
                if cid is None:
                    rec["skip"] = "no case: " + UNCAPTURED[uncaptured_id(target, f, label)]
                else:
                    rec["case"] = cid
                    if tabled:
                        ctrl = copy.deepcopy(c)
                        oc = inner(target, ctrl)
                        if f in with_:
                            oc[f] = copy.deepcopy(with_[f])
                        elif f in obj:
                            oc[f] = copy.deepcopy(obj[f])
                        else:
                            oc.pop(f, None)
                        controls.append((rec, target, json.dumps(ctrl, sort_keys=True)))
                arms.append(rec)
                del obj
    # Each tabled arm's control: the case of its control config, or the target's base when no case has that config.
    for rec, target, key in controls:
        rec["control"] = by_config.get(key, base_case.get(target))
    for c in cases.values():
        seen = []
        for b in c["branches"]:
            if b not in seen:
                seen.append(b)
        c["branches"] = seen
    return cases, arms


def dump(case):
    return json.dumps(case, indent=1, ensure_ascii=False) + "\n"


def on_disk():
    out = {}
    for f in sorted(os.listdir(CORPUS)):
        if f.startswith(PREFIX) and f.endswith(".json"):
            with open(os.path.join(CORPUS, f), encoding="utf-8") as fh:
                text = fh.read()
            try:
                if json.loads(text).get("generated") == MARK:
                    out[f[:-5]] = text
            except ValueError:
                pass
    return out


def same_inputs(old, new):
    """Whether a committed case draws from the same inputs as a new one: its route can be kept."""
    keys = ("card", "view_config", "fixture", "dark", "theme", "theme_vars")
    return all(old.get(k) == new.get(k) for k in keys)


def with_routes(cases, routes):
    """Each case's `route`: from the route dump when given, else the committed case's, else native."""
    have = on_disk()
    for cid, c in cases.items():
        r = None
        if routes is not None and cid in routes:
            r = routes[cid]
        elif cid in have and same_inputs(json.loads(have[cid]), c):
            # the committed route holds only for the same config and fixture: a changed one needs --routes again
            r = json.loads(have[cid]).get("route")
        if r and r != "native":
            # `route` goes before the card, as hand-written cases put it. An island case is drawn for real
            # (`islands: true`: the pinned cards are Lovelace resources and Chromium draws the island page).
            items = list(c.items())
            i = [k for k, _ in items].index("card")
            extra = [("route", r)] + ([("islands", True)] if r == "island" else [])
            c.clear()
            c.update(items[:i] + extra + items[i:])
    return cases


# ---- arms that draw nothing new

# Cases whose drawing is meant to be their control's, by id, with why: unchanged_drawings leaves them out.
SAME_DRAWING = {}


def png_pixels(path):
    """(width, height, bytes per pixel, rows) of an 8-bit, non-interlaced PNG (what the capture writes), unfiltered."""
    with open(path, "rb") as fh:
        data = fh.read()
    i, idat, head = 8, [], None
    while i < len(data):
        n = int.from_bytes(data[i:i + 4], "big")
        kind, chunk = data[i + 4:i + 8], data[i + 8:i + 8 + n]
        if kind == b"IHDR":
            head = chunk
        elif kind == b"IDAT":
            idat.append(chunk)
        i += 12 + n
    w, h = int.from_bytes(head[0:4], "big"), int.from_bytes(head[4:8], "big")
    depth, color, interlace = head[8], head[9], head[12]
    if depth != 8 or interlace:
        raise ValueError(f"{path}: only 8-bit, non-interlaced PNGs")
    bpp = {0: 1, 2: 3, 4: 2, 6: 4}[color]
    raw, stride, rows, prev = zlib.decompress(b"".join(idat)), w * bpp, [], bytearray(w * bpp)
    for y in range(h):
        o = y * (stride + 1)
        f, line = raw[o], bytearray(raw[o + 1:o + 1 + stride])
        if f == 1:
            for x in range(bpp, stride):
                line[x] = (line[x] + line[x - bpp]) & 255
        elif f == 2:
            line = bytearray((a + b) & 255 for a, b in zip(line, prev))
        elif f == 3:
            for x in range(stride):
                line[x] = (line[x] + (((line[x - bpp] if x >= bpp else 0) + prev[x]) >> 1)) & 255
        elif f == 4:
            for x in range(stride):
                a, b, c = (line[x - bpp], prev[x], prev[x - bpp]) if x >= bpp else (0, prev[x], 0)
                pa, pb, pc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                line[x] = (line[x] + (a if pa <= pb and pa <= pc else b if pb <= pc else c)) & 255
        rows.append(bytes(line))
        prev = line
    return w, h, bpp, rows


def same_drawing(refs, case_a, case_b):
    """Whether two references draw the same thing: the same crop and slots, the same texts (string, size, weight, color
    and whether it's cut), and the same pixels outside the text boxes. The boxes are left out because hosts measure text a little
    differently (2026-12-02: "Kitchen Pendant" at 13px/600 was 93 px wide in a WSL capture, 96.28 px on the capture
    host), so two references from different hosts compare by what they draw rather than by their fonts."""
    def meta(cid):
        with open(os.path.join(refs, cid + ".json"), encoding="utf-8") as fh:
            return json.load(fh)
    ja, jb = meta(case_a), meta(case_b)
    if (ja["clip"]["width"], ja["clip"]["height"]) != (jb["clip"]["width"], jb["clip"]["height"]):
        return False
    if [(s["w"], s["h"], s.get("type")) for s in ja.get("slots", [])] != [(s["w"], s["h"], s.get("type")) for s in jb.get("slots", [])]:
        return False
    # Whether a text is cut counts too: a name that wraps and one cut on its line differ only inside their boxes.
    texts = lambda j: [(t.get("slot"), t.get("text"), t.get("size"), t.get("weight"), t.get("color"), bool(t.get("clipped")))  # noqa: E731
                       for t in j.get("texts", [])]
    if texts(ja) != texts(jb):
        return False
    wa, ha, ba, ra = png_pixels(os.path.join(refs, case_a + ".png"))
    wb, hb, bb, rb = png_pixels(os.path.join(refs, case_b + ".png"))
    if (wa, ha, ba) != (wb, hb, bb):
        return False
    boxes = []
    for j in (ja, jb):
        d = j.get("viewport", {}).get("density", 1)
        for t in j.get("texts", []):
            s = j["slots"][t["slot"]]
            x, y = s["x"] - j["clip"]["x"] + t["x"], s["y"] - j["clip"]["y"] + t["y"]
            boxes.append((int((x - 3) * d), int((y - 3) * d), int((x + t["w"] + 3) * d) + 1, int((y + t["h"] + 3) * d) + 1))
    for y in range(ha):
        if ra[y] == rb[y]:
            continue
        for x in range(wa):
            if ra[y][x * ba:(x + 1) * ba] != rb[y][x * ba:(x + 1) * ba] and not any(
                    x0 <= x < x1 and y0 <= y < y1 for x0, y0, x1, y1 in boxes):
                return False
    return True


def unchanged_drawings(cases, arms, refs=None):
    """[(case, control)] for each native case an arm from the sample tables (FIELD_SAMPLES, SUB_SAMPLES, FIELD_WITH,
    FIELD_CONTEXT, FIELD_ENTITIES) made, whose reference draws what its control's does: the arm claims a path it
    doesn't take, and its case passes whatever Vitro does with the field. Cases without both references are left out
    (test_every_case_vitro_draws_has_its_references asks for them)."""
    refs = refs or os.path.join(PARITY, "refs", "s1")
    out = []
    for cid, ctrl in sorted({(a["case"], a["control"]) for a in arms if a.get("control") and a.get("case")}):
        if cid == ctrl or cid in SAME_DRAWING or any(cases[c].get("route", "native") != "native" for c in (cid, ctrl)):
            continue
        if not all(os.path.isfile(os.path.join(refs, c + ext)) for c in (cid, ctrl) for ext in (".png", ".json")):
            continue
        if same_drawing(refs, cid, ctrl):
            out.append((cid, ctrl))
    return out


# ---- coverage

def report_files(paths):
    """The report.json files [paths] name: a report.json itself, or every one under a folder (CI's shard artifacts,
    downloaded side by side). A path that doesn't exist names none."""
    out = []
    for p in [paths] if isinstance(paths, str) else (paths or []):
        if os.path.isfile(p):
            out.append(p)
        elif os.path.isdir(p):
            out += sorted(glob.glob(os.path.join(p, "**", "report.json"), recursive=True))
    return out


def coverage(report_path, out_md=None, out_json=None):
    """Per target: arms found in the source, arms with a case, and arms whose case passes (from harness reports: one
    report.json, or several, as CI's vitro-parity-generated shards write, each case in one of them)."""
    _, arms = plan()
    status = {}
    for path in report_files(report_path):
        with open(path, encoding="utf-8") as fh:
            for r in json.load(fh)["results"]:
                if r.get("frame") == "s1":
                    # A case in two reports (two runs' outputs mixed) counts as a match only when both say so.
                    if status.get(r["case"], "match") == "match":
                        status[r["case"]] = r["status"]
    cases = {cid: json.loads(t) for cid, t in on_disk().items()}
    rows = {}
    for a in arms:
        t = rows.setdefault(a["target"], {"found": 0, "visual": 0, "case": 0, "pass": 0, "away": 0, "open": 0, "fail": 0})
        t.setdefault("null", 0)
        t.setdefault("nullMatch", 0)
        if a["arm"] is None:
            # the null axis's arms (#1866) are the sweep's own, not the source's: counted apart, so "Arms found" stays
            # what branches.json has
            t["null"] += 1
            cid = a.get("case")
            if cid and status.get(cid) == "match" and cases.get(cid, {}).get("route", "native") == "native":
                t["nullMatch"] += 1
            continue
        t["found"] += 1
        if a.get("skip", "").startswith(("behavior", "covered")):
            continue
        t["visual"] += 1
        cid = a.get("case")
        if not cid:
            continue
        t["case"] += 1
        route = cases.get(cid, {}).get("route", "native")
        st = status.get(cid)
        if route != "native":
            t["away"] += 1
        if st == "match" and route == "native":
            t["pass"] += 1
        elif st == "open":
            t["open"] += 1
        elif st in ("regression", "drift", "error", "no_reference"):
            t["fail"] += 1
    total = {k: sum(r[k] for r in rows.values()) for k in ("found", "visual", "case", "pass", "away", "open", "fail", "null", "nullMatch")}
    lines = ["# Vitro branch coverage", "",
             "Arms of every branch on a config field the upstream render path reads (branches.json), per target. "
             "*Drawn arms* leave out the ones that only change what a tap does. *Passes*: the case's route is native and it "
             "matches HA. *Handed off*: the arm's config goes to an island or HA's frontend (nothing of Vitro's to compare). "
             "*Null arms*: the sweep's own null axis (a string option left empty, #1866), not in the source's counts; "
             "*null matches*: those whose native case matches HA.", "",
             "| Target | Arms found | Drawn arms | With a case | Passes | Handed off | Open | Failing | Pass % of drawn | Null arms | Null matches |",
             "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|"]
    for t in sorted(rows):
        r = rows[t]
        pct = f"{100 * r['pass'] / r['visual']:.0f}%" if r["visual"] else "-"
        lines.append(f"| {t} | {r['found']} | {r['visual']} | {r['case']} | {r['pass']} | {r['away']} | {r['open']} | {r['fail']} | {pct} | {r['null']} | {r['nullMatch']} |")
    pct = f"{100 * total['pass'] / total['visual']:.0f}%" if total["visual"] else "-"
    lines.append(f"| **all** | {total['found']} | {total['visual']} | {total['case']} | {total['pass']} | {total['away']} | {total['open']} | {total['fail']} | {pct} | {total['null']} | {total['nullMatch']} |")
    md = "\n".join(lines) + "\n"
    if out_md:
        with open(out_md, "w", encoding="utf-8") as fh:
            fh.write(md)
    if out_json:
        with open(out_json, "w", encoding="utf-8") as fh:
            json.dump({"targets": rows, "total": total}, fh, indent=1)
    return md


# ---- main

def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("command", nargs="?", choices=["coverage", "unchanged"])
    ap.add_argument("--check", action="store_true", help="fail when the committed cases differ from the generated ones")
    ap.add_argument("--list", nargs="?", const="*", metavar="GLOB", help="print the case ids (matching GLOB)")
    ap.add_argument("--routes", metavar="FILE", help="the harness's route dump (ParityRoutesDumpTest) to stamp routes from")
    ap.add_argument("--report", nargs="+", help="coverage: the harness's report.json, or folders of them (CI's shards)")
    ap.add_argument("--md", help="coverage: write the table here")
    ap.add_argument("--json", help="coverage: write the numbers here")
    a = ap.parse_args(argv)
    if a.command == "coverage":
        print(coverage(a.report, a.md, a.json), end="")
        return 0
    cases, arms = plan()
    routes = None
    if a.routes:
        with open(a.routes, encoding="utf-8") as fh:
            routes = {k: v["route"] for k, v in json.load(fh).items()}
    with_routes(cases, routes)
    if a.command == "unchanged":
        same = unchanged_drawings(cases, arms)
        for cid, ctrl in same:
            print(f"{cid} draws what {ctrl} draws")
        return 1 if same else 0
    if a.list:
        print("\n".join(c for c in cases if fnmatch.fnmatch(c, a.list)))
        return 0
    have = on_disk()
    taken = sorted(cid for cid in cases if cid not in have and os.path.exists(os.path.join(CORPUS, cid + ".json")))
    if taken:
        print(f"sweep.py: generated id(s) name hand-written cases, which it won't overwrite: {', '.join(taken)}", file=sys.stderr)
        return 1
    stale = sorted(set(have) - set(cases))
    changed = sorted(cid for cid, c in cases.items() if have.get(cid) != dump(c))
    if a.check:
        if stale or changed:
            print(f"sweep.py: {len(changed)} case(s) differ, {len(stale)} stale: run python3 tools/vitro-parity/sweep.py "
                  f"(then refresh their refs). {', '.join((changed + stale)[:12])}", file=sys.stderr)
            return 1
        print(f"sweep.py: {len(cases)} generated cases match")
        return 0
    for cid in stale:
        os.remove(os.path.join(CORPUS, cid + ".json"))
    for cid in changed:
        # newline: the corpus is LF on every host (text mode would write CRLF on Windows)
        with open(os.path.join(CORPUS, cid + ".json"), "w", encoding="utf-8", newline="\n") as fh:
            fh.write(dump(cases[cid]))
    skipped = sum(1 for x in arms if x.get("skip"))
    print(f"sweep.py: {len(cases)} cases for {len(arms)} arms ({skipped} without a case), {len(changed)} written, {len(stale)} removed")
    if stale:
        print(f"sweep.py: retired {', '.join(stale)}: remove their entries from open.json and baseline.json (and their refs)")
    return 0


if __name__ == "__main__":
    sys.exit(main())

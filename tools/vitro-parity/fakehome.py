"""The parity harness's home for Clarity's fake Home Assistant (MIT): a fixture-driven HA for Vitro's parity corpus
(#793), so every reference is HA's real, pinned frontend drawing fixed, made-up states, with nobody's real HA behind it.

It is a home module for tools/perf/fakeha.py (`serve(home=fakehome)`, like tools/showcase/home.py). Clarity's own
home is untouched. capture.mjs runs it (`capture.mjs capture`, the committed corpus's default) and drives it over
HTTP on 127.0.0.1:

  POST /vitro-parity/home   {"now", "config", "themes", "user", "fixtures_dir", "dashboard"}: the shared inputs
                            (the corpus's home.json), the harness dashboard (one view per case) and where the
                            corpus's fixtures/ folder is (served at /local/vitro-harness-fixtures/). Answers {"now", "release", "ha"}:
                            the HA release this fake serves (#2882)
  POST /vitro-parity/transition {"states": {entity_id: state | null}}: a transition case's change, pushed to the page
  POST /vitro-parity/case   {"id", "fixture", "resources"?, "themes"?}: the case whose fixture the home serves from now
                            on (its states, registries, history, statistics, to-do items, logbook, forecast, calendar
                            events), its own theme (`themes`: {name: variables}, lib/batches.mjs caseTheme), one of HA's
                            themes beside the shared ones until the next case (#3438), and its own stylesheets (device.mjs: a screen's `resources`, `type: css` files under
                            /local/vitro-harness-fixtures/), listed after the cards' as Lovelace resources until the
                            next case; the host capture adds them to its page itself and sends none
  POST /vitro-parity/held   {"now"}: the instant (ms) the device run holds the current screen's clocks at, or null
                            (device.mjs, as each engine's screen begins); GET /api/vitro-parity/held answers it to
                            the parity extension, which holds HA's page's `Date` there before its first script (Vitro
                            writes the same instant into its island pages itself, from VitroClock). A new case clears it

What it answers, all from that fixture and the pinned data next to this file:
  - states (subscribe_entities, get_states), the entity, device and area registries, users (config/auth/list);
  - history/stream (or its error: an entity's history `{"error": {"code", "message"}}`), history/history_during_period and
    REST /api/history/period, recorder statistics and their metadata, todo/item/subscribe, logbook/event_stream,
    weather/subscribe_forecast, calendar/event/subscribe;
  - render_template, with jinja2 and the HA helpers the corpus uses (states, is_state, state_attr, ...);
  - HA core's entity texts and icons (hacore-<version>.json, from the homeassistant wheel: hacore.py), in the language
    the page asks for, and the signed-in user's frontend profile (frontend/get_user_data, subscribe_user_data);
  - the community cards as Lovelace resources at /hacsfiles/ (cards.json, pinned by SHA-256: cards.py), and the
    current case's own stylesheets after them;
  - a camera's one still (its fixture picture) as its snapshot, its MJPEG stream and its HLS stream, so a live camera
    holds still on both engines (camera_still; the HLS video is committed under fixtures/videos/: still_video.py).

Times in a fixture are relative to the home's fixed "now" (home.json), so a capture never depends on the day it
runs: a number is seconds from now (`-3600`), a string "@<spec>" (in an attribute or a state) is resolved to an ISO
time ("@-2h", "@+30m", "@-1d"), a local date ("@D+1"), or a local date and time ("@D+1 14:30"). See
tools/vitro-parity/README.md.
"""
import ast
import datetime
import hashlib
import json
import math
import os
from pathlib import Path
import re
import sys
import zoneinfo

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "perf"))
import dashboards as _clarity  # noqa: E402
import cards as _cards  # noqa: E402
import frontend_pin as _frontend  # noqa: E402  (the harness's frontend pin, not Clarity's)
import oracle_patches  # noqa: E402
import svg_still as _svg_still  # noqa: E402

DASHBOARD = "vitro-harness"
# The HA core release whose frontend the harness serves (frontend_pin.py, GW_VITRO_PARITY_HA): what the fake reports
# and whose texts and icons it answers with (hacore-<version>.json).
HA_VERSION = _frontend.HA_VERSION
FRONTEND_VERSION = _frontend.served_version()
frontend_root = _frontend.root
ORACLES = oracle_patches.load(Path(HERE) / "oracle-patches")
FIXTURE_PREFIX = "/local/vitro-harness-fixtures/"
with open(os.path.join(HERE, f"hacore-{HA_VERSION}.json")) as _f:
    HACORE = json.load(_f)
CARDS = _cards.load()

# The home's shared inputs (POST /vitro-parity/home) and the current case (POST /vitro-parity/case).
HOME = {"now": 1794500880.0, "config": {}, "themes": {"themes": {}, "default_theme": "default", "default_dark_theme": None},
        "user": {"id": "parity-user", "name": "Parity"}, "fixtures_dir": None, "dashboard": {"views": []}}
CASE = {"id": None, "fixture": {}, "resources": [], "themes": {}}
FAKE_BRANDS_TOKEN = "fixture"  # nosec B105 - Test-only marker shared with the fake brands proxy, not a credential.
# The instant (ms) the device run holds the current screen's clocks at (POST /vitro-parity/held), or None.
HELD = {"now": None}
NOW = HOME["now"]


def __getattr__(name):
    """What this home doesn't set is Clarity's (context ids, manifest, the camera bits it never uses)."""
    return getattr(_clarity, name)


def tz():
    return zoneinfo.ZoneInfo(HOME["config"].get("time_zone") or "UTC")


# ---- times

_UNITS = {"s": 1, "m": 60, "h": 3600, "d": 86400, "w": 604800}


def offset(spec):
    """Seconds from now for "-2h", "+1d12h", "-90s", "0"."""
    s = spec.strip()
    if re.fullmatch(r"[+-]?\d+(\.\d+)?", s):
        return float(s)
    m = re.fullmatch(r"([+-]?)((?:\d+(?:\.\d+)?[smhdw])+)", s)
    if not m:
        raise ValueError(f"not a time offset: {spec!r}")
    total = sum(float(n) * _UNITS[u] for n, u in re.findall(r"(\d+(?:\.\d+)?)([smhdw])", m.group(2)))
    return total if m.group(1) == "+" else -total


def at(spec):
    """An epoch second: a number (seconds from now) or an offset string."""
    if spec is None:
        return None
    if isinstance(spec, (int, float)):
        return NOW + spec
    return NOW + offset(str(spec))


def iso(t):
    return datetime.datetime.fromtimestamp(t, datetime.timezone.utc).isoformat()


def resolve_state(v):
    """A fixture state: an "@" time ("@+3h", a timestamp sensor's) resolved as [resolve] does; any other text, one that
    merely starts with "@" ("@standby") included, stays as written."""
    if isinstance(v, str) and v.startswith("@"):
        try:
            return resolve(v)
        except ValueError:
            return v
    return v


def resolve(v):
    """A fixture value with its "@" times resolved: "@-2h" -> ISO UTC, "@D+1" -> local date, "@D+1 14:30" -> local ISO."""
    if isinstance(v, dict):
        return {k: resolve(x) for k, x in v.items()}
    if isinstance(v, list):
        return [resolve(x) for x in v]
    if isinstance(v, str) and v.startswith("@"):
        spec = v[1:]
        m = re.fullmatch(r"D([+-]\d+)(?: (\d\d):(\d\d)(?::(\d\d))?)?", spec)
        if m:
            day = datetime.datetime.fromtimestamp(NOW, tz()).date() + datetime.timedelta(days=int(m.group(1)))
            if m.group(2) is None:
                return day.isoformat()
            return datetime.datetime(day.year, day.month, day.day, int(m.group(2)), int(m.group(3)), int(m.group(4) or 0),
                                     tzinfo=tz()).isoformat()
        return iso(at(spec))
    return v


def parse_time(x):
    """An ISO time from the frontend (or epoch seconds) as epoch seconds."""
    if x is None:
        return None
    if isinstance(x, (int, float)):
        return float(x)
    return datetime.datetime.fromisoformat(str(x).replace("Z", "+00:00")).timestamp()


# ---- the shared inputs and the current case

def set_home(doc):
    global NOW
    HOME.update(doc)
    t = doc.get("now")
    if isinstance(t, str):
        dt = datetime.datetime.fromisoformat(t)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=tz())
        HOME["now"] = dt.timestamp()
    NOW = float(HOME["now"])


def fixture():
    return CASE["fixture"]


def case_resources(items):
    """A case's own stylesheets and scripts as HA's `lovelace/resources` lists them (`{id, type, url}`): only `type: css`
    files and `type: module` ones (`.js`, #3350) under FIXTURE_PREFIX, with no query and no step out of it (lib/fixtures.mjs checks the corpus the same way)."""
    out = []
    for i, r in enumerate(items or []):
        url = r.get("url") if isinstance(r, dict) else None
        rest = url[len(FIXTURE_PREFIX):] if isinstance(url, str) and url.startswith(FIXTURE_PREFIX) else ""
        if not isinstance(r, dict) or r.get("type") not in ("css", "module") or (r["type"] == "module") != rest.endswith(".js") or not rest or any(c in url for c in "?#%\\") or any(p in ("", ".", "..") for p in rest.split("/")):
            raise ValueError(f"a case resource is a type: css file or a type: module .js file under {FIXTURE_PREFIX}, not {r!r}")
        out.append({"id": f"vitro-parity-case-{i}", "type": r["type"], "url": url})
    return out


def set_case(case_id, fx, hub, *, chunks=None):
    CASE["oracle_chunks"] = chunks or {}
    CASE["id"], CASE["fixture"] = case_id, fx or {}
    fresh = states()
    with hub.lock:
        hub.states.clear()
        hub.states.update(fresh)


def states():
    """The fixture's states. An entity with a history series takes its state, last change and last update (and, for a
    series with attributes of its own, its attributes) from that series, so its state, history and statistics are one
    timeline (the corpus test checks the fixture says the same)."""
    out = {}
    for eid, st in (fixture().get("states") or {}).items():
        changed = at(st.get("last_changed", -3600))
        # A timestamp sensor's state may be an "@" time too ("@+3h"), resolved as attributes are.
        state, attrs = str(resolve_state(st["state"])), resolve(st.get("attributes") or {})
        updated = at(st["last_updated"]) if "last_updated" in st else changed
        s = _series(eid)
        if s:
            state, changed, updated = s.value(NOW), s.last_change(NOW), s.last_update(NOW)
            own = s.attributes(NOW)
            if own is not None:
                attrs = dict(attrs, **own)
        out[eid] = {"entity_id": eid, "state": state, "attributes": attrs, "last_changed": changed, "last_updated": updated,
                    "context_id": "01JPAR1TY" + hashlib.sha1(eid.encode()).hexdigest()[:17].upper()}
    return out


def transition(changes, hub):
    """A transition case's change (its `transition.states`): each entity id to its new state as a fixture writes
    one, or None to remove it. Applied to the served states and pushed to matching subscribe_entities subscribers as HA
    does: a changed or added entity in full (`a`), a removed one by id (`r`); then each open subscribe_condition is
    checked again and told when its answer changed."""
    import fakeha
    added, removed = {}, []
    with hub.lock:
        for eid, st in changes.items():
            if st is None:
                if hub.states.pop(eid, None) is not None:
                    removed.append(eid)
                continue
            changed = at(st.get("last_changed", -60))
            updated = at(st["last_updated"]) if "last_updated" in st else changed
            hub.states[eid] = {"entity_id": eid, "state": str(resolve_state(st["state"])), "attributes": resolve(st.get("attributes") or {}),
                               "last_changed": changed, "last_updated": updated,
                               "context_id": "01JTRANS" + hashlib.sha1(eid.encode()).hexdigest()[:18].upper()}
            added[eid] = fakeha.compressed(hub.states[eid])
        conns = list(hub.conns)
        after = {e: dict(s) for e, s in hub.states.items()}
        for c in conns:
            for mid, wanted in c.entity_subs.items():
                additions = fakeha.selected_entities(added, wanted)
                removals = [eid for eid in removed if not wanted or eid in wanted]
                event = {}
                if additions:
                    event["a"] = additions
                if removals:
                    event["r"] = removals
                if event:
                    try:
                        c.event(mid, event)
                    except OSError:
                        pass
    # Core re-checks every subscribed condition on the change (handle_subscribe_condition), after the state event.
    recheck_conditions(conns, after)
    return {"added": sorted(added), "removed": removed}


def state_objects(sts):
    return _clarity.state_objects(sts)


# ---- HA's config, panels and services

def _domains():
    return sorted({k for k, v in HACORE["translations"].items() if "entity_component" in v})


def config():
    c = HOME["config"]
    components = fixture().get("components")
    if components is None:
        platforms = {e.get("pl") for e in fixture().get("entities") or [] if e.get("pl")}
        components = sorted(set(_domains()) | platforms | {
            "frontend", "lovelace", "history", "recorder", "logbook", "http", "api", "websocket_api", "config", "auth", "stream",
        })
    return dict(_clarity.config(), version=HA_VERSION, location_name=c.get("location_name", "Home"),
                time_zone=c.get("time_zone", "UTC"), unit_system=c.get("unit_system", _clarity.config()["unit_system"]),
                language=c.get("language", "en"), country=c.get("country", "US"), currency=c.get("currency", "USD"),
                latitude=c.get("latitude", 40.0), longitude=c.get("longitude", -100.0),
                components=components)


_SERVICES = {
    "light": ["turn_on", "turn_off", "toggle"], "switch": ["turn_on", "turn_off", "toggle"],
    "fan": ["turn_on", "turn_off", "toggle", "set_percentage", "oscillate", "set_direction", "set_preset_mode"],
    "cover": ["open_cover", "close_cover", "stop_cover", "toggle", "set_cover_position", "open_cover_tilt", "close_cover_tilt"],
    "climate": ["turn_on", "turn_off", "set_temperature", "set_hvac_mode", "set_fan_mode", "set_preset_mode", "set_humidity"],
    "humidifier": ["turn_on", "turn_off", "toggle", "set_humidity", "set_mode"],
    "water_heater": ["turn_on", "turn_off", "set_temperature", "set_operation_mode", "set_away_mode"],
    "lock": ["lock", "unlock", "open"], "media_player": ["turn_on", "turn_off", "media_play", "media_pause",
                                                       "media_play_pause", "media_next_track", "media_previous_track",
                                                       "volume_set", "volume_mute", "select_source"],
    "alarm_control_panel": ["alarm_arm_home", "alarm_arm_away", "alarm_arm_night", "alarm_arm_vacation",
                            "alarm_arm_custom_bypass", "alarm_disarm", "alarm_trigger"],
    "vacuum": ["start", "pause", "stop", "return_to_base", "locate", "clean_spot", "set_fan_speed"],
    "input_boolean": ["turn_on", "turn_off", "toggle"], "input_number": ["set_value", "increment", "decrement"],
    "input_select": ["select_option", "select_next", "select_previous"], "select": ["select_option"],
    "number": ["set_value"], "button": ["press"], "input_button": ["press"], "scene": ["turn_on"],
    "script": ["turn_on", "turn_off", "toggle"], "automation": ["turn_on", "turn_off", "toggle", "trigger"],
    "todo": ["add_item", "update_item", "remove_item"],
    "timer_list": ["create_timer", "pause_timer", "unpause_timer", "cancel_timer", "remove_timer", "finish_timer", "add_time", "subtract_time"],
    "valve": ["open_valve", "close_valve", "set_valve_position"],
    "siren": ["turn_on", "turn_off", "toggle"], "remote": ["turn_on", "turn_off", "toggle"],
    "lawn_mower": ["start_mowing", "pause", "dock"], "update": ["install", "skip"], "weather": ["get_forecasts"],
    "calendar": ["get_events", "create_event"], "homeassistant": ["turn_on", "turn_off", "toggle"],
}


def services():
    s = {"name": "", "description": "", "fields": {}, "target": {"entity": [{}]}}
    result = {d: {n: s for n in ns} for d, ns in _SERVICES.items()}
    for entity_id in fixture().get("states") or {}:
        if entity_id.startswith("script."):
            result["script"].setdefault(entity_id.split(".", 1)[1], {"name": "", "description": "", "fields": {}})
    return result


def in_sidebar():
    """Whether the harness's dashboard is a sidebar row: a case's `"show_in_sidebar": true` (#2999), so the sidebar has
    the current panel selected as a real one always does. Else it's hidden, and no row is selected."""
    return fixture().get("show_in_sidebar") is True


def panels():
    out = _clarity.panels()
    if fixture().get("legacy_overview") is False:
        out["lovelace"].pop("config", None)
    del out[_clarity.DASHBOARD]
    out[DASHBOARD] = {"component_name": "lovelace", "icon": "mdi:view-dashboard", "title": "Vitro harness",
                      "config": {"mode": "storage"}, "url_path": DASHBOARD, "require_admin": False,
                      "show_in_sidebar": in_sidebar(), "config_panel_domain": None}
    # HA core's built-in History panel (`frontend.async_register_built_in_panel(hass, "history", "history",
    # "mdi:chart-box")`): the harness's panel cases open it (`"panel": "/history?…"`, #1736).
    out["history"] = {"component_name": "history", "icon": "mdi:chart-box", "title": "history", "config": None,
                      "url_path": "history", "require_admin": False, "config_panel_domain": None}
    out["logbook"] = {"component_name": "logbook", "icon": "mdi:format-list-bulleted", "title": "logbook", "config": None,
                      "url_path": "logbook", "require_admin": False, "config_panel_domain": None}
    # HA's energy dashboard, in a home that has its energy set up (`energy-distribution`'s `link_dashboard` asks for it).
    if fixture().get("energy_prefs") is not None:
        out["energy"] = {"component_name": "energy", "icon": "mdi:lightning-bolt", "title": "energy", "config": None,
                         "url_path": "energy", "require_admin": False, "config_panel_domain": None}
    extra_panels = {
        "calendar": {"component_name": "calendar", "icon": "mdi:calendar", "title": "calendar", "config": None,
                     "url_path": "calendar", "require_admin": False, "config_panel_domain": None},
        "todo": {"component_name": "todo", "icon": "mdi:clipboard-list", "title": "todo", "config": None,
                 "url_path": "todo", "require_admin": False, "config_panel_domain": None},
        "media-browser": {"component_name": "media-browser", "icon": "mdi:play-box-multiple", "title": "media_browser",
                          "config": None, "url_path": "media-browser", "require_admin": False, "config_panel_domain": None},
        "light": {"component_name": "light", "icon": "mdi:lamps", "title": "light", "config": None,
                  "url_path": "light", "require_admin": False, "config_panel_domain": None},
        "climate": {"component_name": "climate", "icon": "mdi:home-thermometer", "title": "climate", "config": None,
                    "url_path": "climate", "require_admin": False, "config_panel_domain": None},
        "maintenance": {"component_name": "maintenance", "icon": "mdi:wrench", "title": "maintenance", "config": None,
                        "url_path": "maintenance", "require_admin": False, "config_panel_domain": None},
        "security": {"component_name": "security", "icon": "mdi:security", "title": "security", "config": None,
                     "url_path": "security", "require_admin": False, "config_panel_domain": None},
    }
    for name in fixture().get("panels") or ():
        if name in extra_panels:
            out[name] = dict(extra_panels[name])
    return out


def dashboards_list():
    return [{"id": DASHBOARD, "url_path": DASHBOARD, "title": "Vitro harness", "icon": "mdi:view-dashboard",
             "show_in_sidebar": in_sidebar(), "require_admin": False, "mode": "storage"}]


def lovelace(url_path):
    if url_path == DASHBOARD:
        return CASE.get("dashboard") or HOME["dashboard"]
    return {"views": [{"title": "Home", "cards": []}]}


def user():
    """auth/current_user: the home's signed-in user, the owner and an administrator, unless the case's fixture says
    `"admin": false`: then a user who isn't (HA's error and warning cards show such a user less)."""
    u = HOME["user"]
    admin = fixture().get("admin", True) is not False
    return {"id": u["id"], "name": u["name"], "is_owner": admin, "is_admin": admin,
            "credentials": [{"auth_provider_type": "homeassistant", "auth_provider_id": None}], "mfa_modules": []}


# ---- registries

_DEVICE = {"area_id": None, "configuration_url": None, "config_entries": [], "config_entries_subentries": {},
           "connections": [], "created_at": 0, "disabled_by": None, "entry_type": None, "hw_version": None,
           "identifiers": [], "labels": [], "manufacturer": None, "model": None, "model_id": None, "modified_at": 0,
           "name_by_user": None, "primary_config_entry": None, "serial_number": None, "sw_version": None,
           "via_device_id": None}
_AREA = {"aliases": [], "floor_id": None, "humidity_entity_id": None, "icon": None, "labels": [], "picture": None,
         "temperature_entity_id": None, "created_at": 0, "modified_at": 0}


def registry():
    # `op` (an entry's options) is the full entry's alone: `list_for_display` never lists options.
    entities = [{k: v for k, v in e.items() if k != "op"} for e in fixture().get("entities") or []]
    return {"entity_categories": {"0": "config", "1": "diagnostic"}, "entities": entities}


def registry_full():
    """config/entity_registry/list (an admin's page asks for it: the calendar card does): each display entry in the
    full shape, made up from the short one (`ei`, `pl`, `di`, `ai`, `en`, `ic`, `tk`, `hn`, `ec`, and `op`: the entry's
    `options`, by domain, as a cover's favorite positions are kept)."""
    out = []
    for e in fixture().get("entities") or []:
        eid = e["ei"]
        out.append({"area_id": e.get("ai"), "categories": {}, "config_entry_id": None, "config_subentry_id": None,
                    "created_at": 0, "device_id": e.get("di"), "disabled_by": None,
                    "entity_category": {0: "config", 1: "diagnostic"}.get(e.get("ec")), "entity_id": eid,
                    "has_entity_name": bool(e.get("hn")), "hidden_by": None, "icon": e.get("ic"),
                    "id": "reg-" + eid.replace(".", "-"), "labels": [], "modified_at": 0, "name": None,
                    "options": e.get("op") or {}, "original_name": e.get("en"), "platform": e.get("pl"),
                    "translation_key": e.get("tk"), "unique_id": eid.removeprefix("script.")})
    return out


def registry_extended():
    """The entries as `config/entity_registry/get` and `get_entries` answer them (core's RegistryEntry.extended_dict), by
    entity: registry_full()'s, which is also all that `list` has (as_partial_dict), and what only these two add. An
    integration registers its entity's device class, so `original_device_class` is the fixture entry's own, else the
    state's `device_class`; `device_class` is one the user set, which only a fixture entry can name."""
    given = {e["ei"]: e for e in fixture().get("entities") or []}
    states = fixture().get("states") or {}

    def original(eid):
        if "original_device_class" in given[eid]:
            return given[eid]["original_device_class"]
        return ((states.get(eid) or {}).get("attributes") or {}).get("device_class")

    return {e["entity_id"]: dict(e, aliases=[], capabilities=None, device_class=given[e["entity_id"]].get("device_class"),
                                 original_device_class=original(e["entity_id"]), original_icon=None) for e in registry_full()}


def devices():
    return [dict(_DEVICE, **d) for d in fixture().get("devices") or []]


def areas():
    return [dict(_AREA, **a) for a in fixture().get("areas") or []]


_LABEL = {"color": None, "created_at": 0, "description": None, "icon": None, "modified_at": 0}


def labels():
    """config/label_registry/list: the fixture's labels (`label_id`, `name`, and any of the entry's other fields)."""
    return [dict(_LABEL, **lb) for lb in fixture().get("labels") or []]


def users():
    """config/auth/list: the home's user and the fixture's (a logbook entry's `context_user_id` names one)."""
    me = user()
    out = [dict(me, system_generated=False, group_ids=["system-admin" if me["is_admin"] else "system-users"],
                username="parity", is_active=True, local_only=False)]
    for u in fixture().get("users") or []:
        out.append(dict({"is_owner": False, "is_admin": False, "system_generated": False, "group_ids": ["system-users"],
                         "credentials": [], "username": None, "is_active": True, "local_only": False}, **u))
    return out


# ---- HA core's texts and icons (hacore-<version>.json)

def _flatten(prefix, tree, out):
    if isinstance(tree, dict):
        for k, v in tree.items():
            _flatten(f"{prefix}.{k}", v, out)
    else:
        out[prefix] = tree


def translations(category, integrations=None):
    """frontend/get_translations, flattened as HA's helpers/translation.py sends it."""
    comps = integrations if integrations else config()["components"]
    out = {}
    for comp in comps:
        data = HACORE["translations"].get(comp, {})
        if category == "title":
            if "title" in data:
                out[f"component.{comp}.title"] = data["title"]
        elif category in data:
            _flatten(f"component.{comp}.{category}", data[category], out)
    return out


def translations_for(category, integrations=None, language="en"):
    """frontend/get_translations in [language], as HA core's helpers/translation.py answers: the language's texts over
    English's, key by key (English fills every key the language lacks). The languages are hacore.py's LANGUAGES."""
    out = translations(category, integrations)
    if language == "en":
        return out
    comps = integrations if integrations else config()["components"]
    own = {}
    for comp in comps:
        data = HACORE.get("localized", {}).get(language, {}).get(comp, {})
        if category == "title":
            if "title" in data:
                own[f"component.{comp}.title"] = data["title"]
        elif category in data:
            _flatten(f"component.{comp}.{category}", data[category], own)
    out.update({k: v for k, v in own.items() if k in out or category == "title"})
    return out


def user_data(key):
    """frontend/get_user_data and subscribe_user_data: the case's `user_data` (`{"language": {"language": "de",
    "number_format": "decimal_comma", ...}}`), else the home's, else none (a user who never set a profile)."""
    for src in (fixture().get("user_data"), HOME.get("user_data")):
        if isinstance(src, dict) and key in src:
            return src[key]
    return None


def icons(category, integrations=None):
    """frontend/get_icons: {component: icons.json[category]}."""
    comps = integrations if integrations else config()["components"]
    return {c: HACORE["icons"][c][category] for c in comps if category in HACORE["icons"].get(c, {})}


# ---- history and statistics

def _hash01(*parts):
    return int(hashlib.sha256(":".join(map(str, parts)).encode()).hexdigest()[:8], 16) / 0xFFFFFFFF


class Series:
    """One entity's past: `wave` (a smooth value sampled every `step`, rounded to `quantum` if given, written with
    `decimals`), or `points` / `steps` ([[t, state], ...] or [[t, state, attributes], ...]: states that hold until the
    next). Times are fixture times (seconds from now, or "-2h")."""

    def __init__(self, eid, spec):
        self.eid, self.spec = eid, spec
        if "wave" in spec:
            w = spec["wave"]
            self.lo, self.hi = float(w["min"]), float(w["max"])
            self.period = offset("+" + w.get("period", "12h")) if isinstance(w.get("period", "12h"), str) else float(w["period"])
            self.step = offset("+" + w.get("step", "10m")) if isinstance(w.get("step", "10m"), str) else float(w["step"])
            self.phase, self.noise, self.decimals = float(w.get("phase", 0)), float(w.get("noise", 0)), int(w.get("decimals", 1))
            self.quantum = float(w["quantum"]) if w.get("quantum") else None
            self.changes, self.attrs = None, {}
        else:
            pts = spec.get("points") or spec.get("steps") or []
            # Points at one instant: the last one in the fixture holds, state and attributes, as the recorder keeps
            # it. Collapsed here once, so the state, the history and the statistics all read the same timeline.
            last = {}
            for p in pts:
                last[at(p[0])] = p
            # A point's state may be an "@" time too, served resolved as the live state is.
            self.changes = sorted((t, str(resolve_state(p[1]))) for t, p in last.items())
            self.attrs = {t: resolve(p[2]) for t, p in last.items() if len(p) > 2}

    def attributes(self, t):
        """The attributes the last point at or before t gave, or None."""
        best = None
        for pt in sorted(self.attrs):
            if pt <= t:
                best = self.attrs[pt]
        return best

    def value(self, t):
        if self.changes is not None:
            cur = None
            for ct, s in self.changes:
                if ct <= t:
                    cur = s
            return cur
        # A sampled sensor: the value read at the start of each step holds until the next.
        t = math.floor(t / self.step) * self.step
        mid, amp = (self.lo + self.hi) / 2, (self.hi - self.lo) / 2
        v = mid + amp * 0.85 * math.sin(2 * math.pi * (t - NOW) / self.period + self.phase)
        v += amp * 0.15 * (2 * _hash01(self.eid, int(t // self.step)) - 1) + self.noise * (2 * _hash01("n", self.eid, int(t)) - 1)
        if self.quantum:
            v = round(v / self.quantum) * self.quantum
        return f"{round(v, self.decimals):.{self.decimals}f}" if self.decimals > 0 else str(int(round(v)))

    def last_change(self, t):
        """When the state at t began: the last point (or step) at or before t whose state differs from the one before."""
        if self.changes is not None:
            lc, prev = None, object()
            for ct, s in self.changes:
                if ct > t:
                    break
                if s != prev:
                    lc, prev = ct, s
            return lc if lc is not None else t
        v, k = self.value(t), math.floor(t / self.step) * self.step
        for _ in range(int(30 * 86400 / self.step)):
            if self.value(k - self.step) != v:
                return k
            k -= self.step
        return k

    def last_update(self, t):
        """The last point at or before t (an attribute update counts), or the last change for a sampled series."""
        if self.changes is not None:
            return max((ct for ct, _ in self.changes if ct <= t), default=self.last_change(t))
        return self.last_change(t)

    def changes_between(self, t0, t1):
        """[(t, state)]: the state at t0 (at t0), then each change after it up to t1 (a point with attributes of its own
        is a change too, as HA records an attribute change of a climate entity)."""
        if self.changes is not None:
            first = self.value(t0)
            out = [(t0, first)] if first is not None else []
            out += [(t, s) for t, s in self.changes if t0 < t <= t1 and (s != self.value(t - 1e-6) or t in self.attrs)]
            return out
        out, last = [], None
        t = t0
        while t <= t1:
            v = self.value(t)
            if v != last:
                out.append((t, v))
                last = v
            t = (math.floor(t / self.step) + 1) * self.step
        return out


def _series(eid):
    spec = (fixture().get("history") or {}).get(eid)
    # An entity whose history the recorder refuses (`{"error": ...}`) has no series: its state is the fixture's own.
    return Series(eid, spec) if spec and not spec.get("error") else None


_ATTR_DOMAINS = {"climate", "humidifier", "water_heater"}     # HA's history keeps every state's attributes for these


def history(entity_ids, start, end, no_attributes=True, minimal=True):
    """{entity_id: [{"s", "a"?, "lu"}]}: HA's compressed history from `start` to `end` (default now): the state at the
    start, each change after it, and the current state at its last change."""
    t0 = parse_time(start) if start else NOW - 86400
    t1 = min(parse_time(end), NOW) if end else NOW
    out = {}
    sts = states()
    for eid in entity_ids or []:
        cur = sts.get(eid)
        s = _series(eid)
        # One timeline: the live state comes from the series too (states()), so the series is the history as it is.
        # Without a series, the history is the current state from its last change (or the window's start).
        if s:
            # `"kept": "-3d"`: the recorder has purged the states before that, and only the statistics go back further.
            since = max(t0, at(s.spec["kept"])) if s.spec.get("kept") else t0
            pts = s.changes_between(since, t1) if since <= t1 else []
        elif cur and cur["last_changed"] <= t1:
            pts = [(max(cur["last_changed"], t0), cur["state"])]
        else:
            pts = []
        if not pts:
            continue
        rows = []
        dom = eid.split(".")[0]
        for i, (t, v) in enumerate(pts):
            row = {"s": v}
            if not no_attributes and (i == 0 or dom in _ATTR_DOMAINS or not minimal):
                own = s.attributes(t) if s and s.changes is not None else None
                row["a"] = dict(own) if own is not None else (dict(cur["attributes"]) if cur else {})
            row["lu"] = round(t, 6)
            rows.append(row)
        out[eid] = rows
    return out


def _state_class(eid):
    """The entity's state class for statistics: the fixture's `statistics` override, else its attribute."""
    st = states().get(eid)
    override = (fixture().get("statistics") or {}).get(eid) or {}
    return override.get("state_class", ((st or {}).get("attributes") or {}).get("state_class"))


def _change(values, increasing):
    """How much a counter rose across [values] (the previous close, then each value held), as HA's recorder sums it.
    A total_increasing value below 0.9 of the one before is a meter reset (`reset_detected`): the new cycle starts
    from 0, so the value after the reset counts in full. A smaller drop, or any drop of a `total`, counts as it is.
    A negative total_increasing reading is skipped (`warn_negative`, then the recorder moves on to the next one)."""
    if increasing:
        values = [v for v in values if v >= 0]
    change = 0.0
    for prev, cur in zip(values, values[1:]):
        change += cur if increasing and cur < 0.9 * prev else cur - prev
    return change


def _accepted_before(s, t, increasing):
    """The reading the recorder holds at [t]: the series' value then, or for a total_increasing meter whose value then
    is negative (skipped, `warn_negative`), the last non-negative reading before it. None when there is none."""
    v = s.value(t)
    if v is None or not _num(v):
        return None
    if not increasing or float(v) >= 0:
        return float(v)
    if s.changes is not None:
        for ct, cv in reversed(s.changes):
            if ct < t and cv is not None and _num(cv) and float(cv) >= 0:
                return float(cv)
        return None
    back = t - s.step
    for _ in range(10_000):
        bv = s.value(back)
        if bv is not None and _num(bv) and float(bv) >= 0:
            return float(bv)
        back -= s.step
    return None


def _meta(eid):
    st = states().get(eid)
    override = (fixture().get("statistics") or {}).get(eid) or {}
    if not st and not override:
        return None
    a = (st or {}).get("attributes", {})
    sc = _state_class(eid)
    if sc not in ("measurement", "total", "total_increasing"):
        return None
    unit = a.get("unit_of_measurement")
    unit_class = {"temperature": "temperature", "pressure": "pressure", "energy": "energy", "power": "power",
                  "gas": "volume", "water": "volume",
                  "humidity": None, "carbon_dioxide": None}.get(a.get("device_class"))
    has_mean = sc == "measurement"
    return {"statistic_id": eid, "display_unit_of_measurement": unit, "has_mean": has_mean, "mean_type": 1 if has_mean else 0,
            "has_sum": not has_mean, "name": None, "source": "recorder", "statistics_unit_of_measurement": unit,
            "unit_class": unit_class}


def statistics_metadata(ids):
    return [m for m in (_meta(e) for e in ids or []) if m]


def _held(s, b, e):
    """[(t, value, seconds held)]: every numeric value series [s] holds in the bucket [b, e), as HA's recorder
    compiles one: the value at b, then each change before e (a change at e itself starts the next bucket). A value
    that isn't a number (`unavailable`) holds its own time, which counts for none. (Points at one instant are one
    point already: Series keeps the last.)"""
    pts = s.changes_between(b, e - 1e-6)
    spans = [(t, v, (pts[i + 1][0] if i + 1 < len(pts) else e) - t) for i, (t, v) in enumerate(pts)]
    return [(t, float(v), w) for t, v, w in spans if v is not None and _num(v)]


def _month(t, n):
    """The start, in the home's time zone, of the month [n] after the one t is in."""
    d = datetime.datetime.fromtimestamp(t, tz())
    m = d.year * 12 + d.month - 1 + n
    return datetime.datetime(m // 12, m % 12 + 1, 1, tzinfo=tz()).timestamp()


def statistics(ids, start, end, period, types):
    """recorder/statistics_during_period: hourly (or 5-minute, daily, ...) buckets, or calendar months, of each entity's series."""
    step = {"5minute": 300, "hour": 3600, "day": 86400, "week": 604800}.get(period or "hour", 3600)
    t0 = parse_time(start) if start else NOW - 86400
    t1 = min(parse_time(end), NOW) if end else NOW
    by_month = period == "month"
    types = set(types or ["change", "state", "sum", "min", "max", "mean"])
    out = {}
    for eid in ids or []:
        m, s = _meta(eid), _series(eid)
        if not m or not s:
            continue
        rows, b = [], _month(t0, 0) if by_month else math.floor(t0 / step) * step
        total = 0.0
        # The month that's on has its statistics so far; a shorter bucket comes once it's over.
        while (b < t1) if by_month else (b + step <= t1 + 1e-6):
            e = _month(b, 1) if by_month else b + step
            held = _held(s, b, min(e, t1))
            if held:
                samples = [v for _, v, _ in held]
                row = {"start": int(b * 1000), "end": int(e * 1000)}
                if m["has_mean"]:
                    # HA's mean is weighted by how long each value held; min and max are over every value held.
                    mean = sum(v * w for _, v, w in held) / sum(w for _, _, w in held)
                    for k, v in (("mean", mean), ("min", min(samples)), ("max", max(samples))):
                        if k in types:
                            row[k] = round(v, 6)
                else:
                    # HA's change runs from the previous hour's close (a step right at b belongs to this bucket),
                    # through every value held, a meter reset included.
                    # A meter's skipped negative reading carries the last accepted one over the hour.
                    increasing = _state_class(eid) == "total_increasing"
                    before = _accepted_before(s, b - 1e-6, increasing)
                    opening = before if before is not None else samples[0]
                    change = _change([opening] + samples, increasing)
                    total += change
                    taken = [v for v in [opening] + samples if v >= 0] if increasing else samples
                    state = taken[-1] if taken else samples[-1]
                    for k, v in (("change", change), ("state", state), ("sum", total)):
                        if k in types:
                            row[k] = round(v, 6)
                rows.append(row)
            b = e
        if rows:
            out[eid] = rows
    return out


def solar_forecast():
    """energy/solar_forecast: the fixture's `solar_forecast`, each entry's watt-hours by time (from now, "-2h" or "+90m")."""
    out = {}
    for entry, forecast in (fixture().get("solar_forecast") or {}).items():
        hours = {datetime.datetime.fromtimestamp(NOW + (1 if t[0] == "+" else -1) * int(t[1:-1]) * _UNITS[t[-1]], tz()).isoformat(): wh
                 for t, wh in forecast["wh_hours"].items()}
        out[entry] = {"wh_hours": hours}
    return out


def fossil_consumption(m):
    """energy/fossil_energy_consumption (HA core's energy/websocket_api.py): the energy the meters took in each period
    of the range, times the share of fossil fuel then (the CO2 signal's mean, in percent), by the period's start."""
    args = (m.get("start_time"), m.get("end_time"), m.get("period") or "hour")
    share = statistics([m.get("co2_statistic_id")], *args, ["mean"]).get(m.get("co2_statistic_id")) or []
    share = {r["start"]: r["mean"] for r in share}
    out = {}
    for rows in statistics(m.get("energy_statistic_ids"), *args, ["change"]).values():
        for r in rows:
            if r["start"] in share:
                key = datetime.datetime.fromtimestamp(r["start"] / 1000, datetime.timezone.utc).isoformat()
                out[key] = round(out.get(key, 0.0) + r["change"] * share[r["start"]] / 100, 6)
    return out


def statistic_during_period(m):
    """recorder/statistic_during_period: one entity's max, mean and min (a measurement) or change (a total) over a
    `calendar` (hour, day, week, month, year, with `offset`), `fixed_period` or `rolling_window` window. Read from the
    entity's series at HA's short-term granularity (5 minutes) across the window's own bounds, as HA joins its
    short-term statistics at a partial hour: a total's change is its newest less its oldest sum across the window
    (a meter's resets counted as _change does). Null for a value the window holds no data for."""
    eid = m.get("statistic_id")
    now = datetime.datetime.fromtimestamp(NOW, tz())
    end = NOW
    if m.get("fixed_period"):
        fp = m["fixed_period"]
        start = parse_time(fp.get("start_time")) if fp.get("start_time") else None
        end = parse_time(fp.get("end_time")) if fp.get("end_time") else NOW
    elif m.get("rolling_window"):
        rw = m["rolling_window"]
        def dur(d):
            d = d or {}
            return d.get("days", 0) * 86400 + d.get("hours", 0) * 3600 + d.get("minutes", 0) * 60 + d.get("seconds", 0)
        end = NOW + dur(rw.get("offset"))
        start = end - dur(rw.get("duration"))
    elif m.get("calendar"):
        cal = m["calendar"]
        unit, off = cal.get("period", "day"), int(cal.get("offset", 0) or 0)
        day0 = now.replace(hour=0, minute=0, second=0, microsecond=0)
        if unit == "hour":
            s0 = now.replace(minute=0, second=0, microsecond=0) + datetime.timedelta(hours=off)
            e0 = s0 + datetime.timedelta(hours=1)
        elif unit == "day":
            s0 = day0 + datetime.timedelta(days=off)
            e0 = s0 + datetime.timedelta(days=1)
        elif unit == "week":
            first = ["mon", "tue", "wed", "thu", "fri", "sat", "sun"].index(cal.get("first_weekday", "mon"))
            s0 = day0 - datetime.timedelta(days=(day0.weekday() - first) % 7) + datetime.timedelta(weeks=off)
            e0 = s0 + datetime.timedelta(weeks=1)
        elif unit == "month":
            y, mo = now.year, now.month + off
            y, mo = y + (mo - 1) // 12, (mo - 1) % 12 + 1
            s0 = day0.replace(year=y, month=mo, day=1)
            e0 = s0.replace(year=y + (mo // 12), month=mo % 12 + 1)
        else:
            s0 = day0.replace(year=now.year + off, month=1, day=1)
            e0 = s0.replace(year=s0.year + 1)
        start, end = s0.timestamp(), e0.timestamp()
    else:
        start = None
    meta, series = _meta(eid) or {}, _series(eid)
    t0, t1 = (start if start is not None else NOW - 365 * 86400), min(end, NOW)
    # (t, value or None): the window's start, every change of the series inside it (a step series' own points, a
    # wave's steps), and its end. A value that isn't a number (unavailable) is None: a boundary, held for no mean.
    points = []
    if series and t1 > t0:
        if series.changes is not None:
            times = [t0] + [t for t, _ in series.changes if t0 < t < t1] + [t1]
        else:
            times = [t0]
            t = (math.floor(t0 / series.step) + 1) * series.step
            while t < t1:
                times.append(t)
                t += series.step
            times.append(t1)
        for t in times:
            v = series.value(t)
            points.append((t, float(v) if v is not None and _num(v) else None))
    out = {}
    if meta.get("has_mean"):
        # HA's mean is time-weighted: each value counts for as long as it's held; the end point holds for no time.
        held = [(v, points[i + 1][0] - t) for i, (t, v) in enumerate(points[:-1]) if points[i + 1][0] > t and v is not None]
        span = sum(d for _, d in held)
        out["max"] = round(max(v for v, _ in held), 6) if held else None
        out["mean"] = round(sum(v * d for v, d in held) / span, 6) if held else None
        out["min"] = round(min(v for v, _ in held), 6) if held else None
    elif meta:
        # The recorder's sum over the window: a meter's reset, dip and negative readings as statistics() reads them.
        increasing = _state_class(eid) == "total_increasing"
        readings = [v for _, v in points if v is not None and (v >= 0 or not increasing)]
        # The window opens from the reading the recorder held then, a skipped negative one's predecessor included.
        if increasing and points and points[0][1] is not None and points[0][1] < 0:
            held = _accepted_before(series, points[0][0], True)
            if held is not None:
                readings.insert(0, held)
        out["change"] = round(_change(readings, increasing), 6) if readings else None
    types = m.get("types")
    return {k: v for k, v in out.items() if not types or k in types}


def _num(v):
    try:
        float(v)
        return True
    except (TypeError, ValueError):
        return False


# ---- templates (render_template): jinja2 with the HA helpers the corpus uses

class _TemplateState:
    def __init__(self, st):
        self._st = st
        self.entity_id, self.state, self.attributes = st["entity_id"], st["state"], st["attributes"]
        self.domain, self.object_id = self.entity_id.split(".", 1)
        self.name = st["attributes"].get("friendly_name", self.object_id)
        self.last_changed = datetime.datetime.fromtimestamp(st["last_changed"], tz())
        self.last_updated = datetime.datetime.fromtimestamp(st["last_updated"], tz())

    def __str__(self):
        return f"<template TemplateState({self.entity_id}={self.state})>"


def _template_attr(name):
    """Whether `states.<name>` / `states.<domain>.<name>` may be an entity: never a dunder or private name, nor the
    flags jinja's sandbox reads on a callable (it would take an entity object for a yes)."""
    if name.startswith("_") or name in ("unsafe_callable", "alters_data"):
        raise AttributeError(name)


class _Domain:
    def __init__(self, sts, domain):
        self._sts, self._domain = sts, domain

    def __getattr__(self, name):
        _template_attr(name)
        st = self._sts.get(f"{self._domain}.{name}")
        return _TemplateState(st) if st else None

    def __iter__(self):
        return iter(sorted((_TemplateState(s) for e, s in self._sts.items() if e.startswith(self._domain + ".")),
                           key=lambda x: x.entity_id))


class _States:
    def __init__(self, sts):
        self._sts = sts

    def __call__(self, entity_id, rounded=False, with_unit=False):
        st = self._sts.get(entity_id)
        return st["state"] if st else "unknown"

    def __getattr__(self, domain):
        _template_attr(domain)
        return _Domain(self._sts, domain)

    def __iter__(self):
        return iter(sorted((_TemplateState(s) for s in self._sts.values()), key=lambda x: x.entity_id))


# helpers/template/__init__.py, _IS_NUMERIC: "047" and "1e3" aren't numbers.
_NUMERIC = re.compile(r"^[+-]?(?!0\d)\d*(?:\.\d*)?$", re.ASCII)


def _parse_result(text):
    """A template's trimmed answer as HA's render_template gives it (helpers/template/__init__.py, _parse_result): a number,
    a boolean, None, a list or a dict that is written as one in Python, else the text."""
    try:
        result = ast.literal_eval(text)
    except (ValueError, TypeError, SyntaxError, MemoryError, RecursionError):
        return text
    if isinstance(result, (str, complex)):
        return text
    if isinstance(result, (int, float)) and not isinstance(result, bool) and not _NUMERIC.match(text):
        return text
    return list(result) if isinstance(result, set) else result


def render_template(template, variables=None, *, strict=False):
    """HA's Template.async_render: the template and its answer trimmed, the answer parsed ([_parse_result])."""
    import jinja2
    template = template.strip()
    if not any(mark in template for mark in ("{%", "{{", "{#")):
        return template
    sts = states()
    from jinja2.sandbox import SandboxedEnvironment
    # Sandboxed: anything that reaches the fake's port can send a template, and a plain environment would run Python.
    undefined = jinja2.StrictUndefined if strict else jinja2.ChainableUndefined
    env = SandboxedEnvironment(undefined=undefined, extensions=["jinja2.ext.loopcontrols"])
    attr = lambda e, a: (sts.get(e) or {}).get("attributes", {}).get(a)  # noqa: E731
    now = lambda: datetime.datetime.fromtimestamp(NOW, tz())  # noqa: E731
    helpers = {
        "states": _States(sts), "is_state": lambda e, s: (sts.get(e) or {}).get("state") in (s if isinstance(s, list) else [s]),
        "state_attr": attr, "is_state_attr": lambda e, a, v: attr(e, a) == v,
        "has_value": lambda e: (sts.get(e) or {}).get("state") not in (None, "unknown", "unavailable"),
        "now": now, "utcnow": lambda: datetime.datetime.fromtimestamp(NOW, datetime.timezone.utc),
        "as_timestamp": lambda v, default=None: v.timestamp() if hasattr(v, "timestamp") else (parse_time(v) if v else default),
        "iif": lambda c, t=True, f=False, n=None: n if c is None and n is not None else (t if c else f),
    }
    env.globals.update(helpers)
    env.filters.update({"as_timestamp": helpers["as_timestamp"], "iif": helpers["iif"], "is_state": helpers["is_state"],
                        "state_attr": helpers["state_attr"], "bitwise_and": lambda v, b: int(v) & int(b)})
    return _parse_result(env.from_string(template).render(**(variables or {})).strip())


# ---- websocket commands

def _sub(c, m, *events):
    c.result(m["id"])
    for ev in events:
        c.event(m["id"], ev)


def _render_template(c, m):
    try:
        out = render_template(m["template"], m.get("variables"), strict=m.get("strict", False))
    except Exception as e:     # noqa: BLE001 - HA takes whatever a template raises for a TemplateError
        # HA accepts the subscription of a template that fails, whatever the failure (websocket_api/commands.py,
        # handle_render_template), and tells what it was only to who asked for `report_errors`.
        if m.get("report_errors"):
            return _sub(c, m, {"error": f"{type(e).__name__}: {e}", "level": "ERROR"})
        # Else no event comes. A page can't tell that from a slow result; `no_event`, which it ignores, tells the
        # capture's recorder (lib/wsdata.mjs).
        return c.send({"id": m["id"], "type": "result", "success": True, "result": None, "no_event": True})
    _sub(c, m, {"result": out, "listeners": {"all": False, "domains": [], "entities": sorted(states()), "time": False}})


def _history_stream(c, m):
    # An entity's history `{"error": {"code", "message"}}`: the recorder refuses a subscription that names it, as HA
    # answers when it isn't running, so a graph header or footer draws its ha-alert (#1781). Kept per entity, so a
    # screen of cases with merged fixtures refuses only that entity's graph.
    hist = fixture().get("history") or {}
    err = next((hist[e]["error"] for e in m.get("entity_ids") or [] if isinstance(hist.get(e), dict) and hist[e].get("error")), None)
    if err:
        return c.result(m["id"], None, success=False,
                        error={"code": err.get("code", "unknown_error"), "message": err.get("message", "")})
    t0 = parse_time(m.get("start_time"))
    t1 = min(parse_time(m["end_time"]), NOW) if m.get("end_time") else NOW
    _sub(c, m, {"states": history(m.get("entity_ids"), m.get("start_time"), m.get("end_time"),
                                  m.get("no_attributes", False), m.get("minimal_response", False)),
                "start_time": t0, "end_time": t1})


def _history_period(c, m):
    c.result(m["id"], history(m.get("entity_ids"), m.get("start_time"), m.get("end_time"),
                              m.get("no_attributes", False), m.get("minimal_response", False)))


def _logbook(c, m):
    t0 = parse_time(m.get("start_time")) or NOW - 86400
    t1 = parse_time(m.get("end_time")) or NOW
    want = set(m.get("entity_ids") or [])
    events = []
    for e in fixture().get("logbook") or []:
        when = at(e["when"])
        # HA sends an entry without an entity (a finished backup) only to who follows the whole home. Here a card gets it
        # too, so a case can open its detail (`dialog`: "logbook-detail").
        if t0 <= when <= min(t1, NOW) and (not want or e.get("entity_id") in want | {None}):
            events.append(dict(resolve({k: v for k, v in e.items() if k != "when"}), when=when))
    events.sort(key=lambda e: e["when"])
    _sub(c, m, {"events": events, "start_time": t0, "end_time": NOW, "partial": True},
         {"events": [], "start_time": t0, "end_time": NOW})


def _logbook_events(c, m):
    """logbook/get_events, what an opened entry's detail reads: the fixture's entries of a time, by entity or by context."""
    t0 = parse_time(m.get("start_time")) or NOW - 86400
    t1 = parse_time(m.get("end_time")) or NOW
    want, context = m.get("entity_ids"), m.get("context_id")
    events = []
    for e in fixture().get("logbook") or []:
        when = at(e["when"])
        if t0 <= when <= t1 and (not want or e.get("entity_id") in want) and (not context or e.get("context_id") == context):
            events.append(dict(resolve({k: v for k, v in e.items() if k != "when"}), when=when))
    c.result(m["id"], sorted(events, key=lambda e: e["when"]))


def _todo(c, m):
    items = ((fixture().get("todo") or {}).get(m.get("entity_id")))
    if items is None:
        return c.result(m["id"], None, success=False, error={"code": "not_found", "message": "Entity not found"})
    _sub(c, m, {"items": resolve(items)})


def _timer_list(c, m):
    """timer_list/item/subscribe: the case's `timer_list` timers of the entity, as HA's first message has them."""
    timers = ((fixture().get("timer_list") or {}).get(m.get("entity_id")))
    if timers is None:
        return c.result(m["id"], None, success=False, error={"code": "not_found", "message": "Entity not found"})
    _sub(c, m, {"type": "timers", "timers": resolve(timers)})


def _browse_media(c, m):
    """media_player/browse_media: the case's `media` folders of the player, by content id ("" is the root). A folder
    given as a string is what Home Assistant answers when the player can't open it."""
    folder = ((fixture().get("media") or {}).get(m.get("entity_id")) or {}).get(m.get("media_content_id") or "")
    if not isinstance(folder, dict):
        return c.result(m["id"], None, success=False, error={"code": "unknown_error" if folder else "entity_not_found",
                                                             "message": folder or "Entity not found"})
    c.result(m["id"], folder)


def _forecast(c, m):
    fc = ((fixture().get("forecast") or {}).get(m.get("entity_id")) or {}).get(m.get("forecast_type"))
    if fc is None:
        return c.result(m["id"], None, success=False, error={"code": "invalid_format", "message": "Forecast type not supported"})
    _sub(c, m, {"type": m.get("forecast_type"), "forecast": resolve(fc)})


def _calendar(c, m):
    evs = (fixture().get("calendar") or {}).get(m.get("entity_id"))
    if evs is None:
        return c.result(m["id"], None, success=False, error={"code": "not_found", "message": "Calendar not found"})
    t0, t1 = parse_time(m.get("start")), parse_time(m.get("end"))
    out = []
    for e in resolve(evs):
        s, en = e["start"], e["end"]
        # An all-day event's dates are local days; a timed one's are ISO times.
        ts = parse_time(s if "T" in s else datetime.datetime.fromisoformat(s).replace(tzinfo=tz()).isoformat())
        te = parse_time(en if "T" in en else datetime.datetime.fromisoformat(en).replace(tzinfo=tz()).isoformat())
        if te > t0 and ts < t1:
            out.append(dict({"description": None, "location": None, "all_day": "T" not in s}, **e))
    _sub(c, m, {"events": out})


class _MissingEntity(ValueError):
    """A condition Core can't evaluate. Negating it mustn't make it true."""


def _condition_group(kind, items, check):
    """As helpers/condition/conditions.py: a decisive sibling wins, otherwise propagate the error."""
    missing = []
    matched = False
    for item in items:
        try:
            result = check(item)
        except _MissingEntity as error:
            missing.append(str(error))
            continue
        if kind == "and" and result is False:
            return False
        if kind in ("or", "not") and result:
            return kind == "or"
        if kind == "any" and result:
            # Core's state match:any checks every entity for errors even after a match.
            matched = True
    if missing:
        raise _MissingEntity("\n".join(missing))
    return matched if kind == "any" else kind != "or"


def check_condition(cond, sts=None):
    """HA's condition check (helpers/condition): state, numeric_state, template, and, or, not. On the states given
    (the served ones, after a transition), else the fixture's."""
    sts = states() if sts is None else sts
    if isinstance(cond, list):
        cond = {"condition": "and", "conditions": cond}
    if cond.get("enabled") is False:
        return None  # Core's DisabledConditionChecker decides neither an AND nor an OR/NOT.
    kind = cond.get("condition")
    if kind in ("and", "or", "not"):
        return _condition_group(kind, cond.get("conditions") or [], lambda c: check_condition(c, sts))
    if kind == "template":
        return render_template(cond.get("value_template", "")) in (True, "True", "true")
    ids = cond.get("entity_id")
    ids = [ids] if isinstance(ids, str) else ids or []

    def one(eid):
        st = sts.get(eid)
        if st is None:
            raise _MissingEntity(f"{kind}: unknown entity {eid}")
        value = st["attributes"].get(cond["attribute"]) if cond.get("attribute") else st["state"]
        if kind == "state":
            want = cond.get("state")
            return str(value) in [str(w) for w in (want if isinstance(want, list) else [want])]
        if kind == "numeric_state":
            try:
                v = float(value)
            except (TypeError, ValueError):
                return False
            above, below = cond.get("above"), cond.get("below")
            return (above is None or v > float(above)) and (below is None or v < float(below))
        raise ValueError(f"condition {kind} isn't in the fake")
    match_any = kind == "state" and cond.get("match") == "any"
    return _condition_group("any" if match_any else "and", ids, one)


def _served(c):
    """The states the home serves now (the hub's, which a transition changes), else the fixture's (a test's Conn)."""
    hub = getattr(c, "hub", None)
    if hub is None:
        return states()
    with hub.lock:
        return {e: dict(s) for e, s in hub.states.items()}


def _evaluate_condition(cond, sts):
    try:
        return {"result": check_condition(cond, sts)}
    except Exception as e:  # noqa: BLE001 - HA sends a condition it can't check as an error event
        return {"error": str(e)}


def _subscribe_condition(c, m):
    """As core's handle_subscribe_condition (websocket_api/commands.py): the result, then the condition's first check
    on the served states as an event, and a new event each time a state change changes what it says. The frontend
    (since 2026.10) shows a conditional card or row as core last said, so a check sent once would never hide it."""
    if not hasattr(c, "condition_subs"):
        c.condition_subs = {}
    out = _evaluate_condition(m["condition"], _served(c))
    c.condition_subs[m["id"]] = {"condition": m["condition"], "last": out}
    _sub(c, m, out)


def recheck_conditions(conns, sts):
    """Every open subscribe_condition checked again on the states after a change, and an event for each one whose
    answer changed (core's evaluate_condition skips one that says the same)."""
    for c in conns:
        for mid, sub in list(getattr(c, "condition_subs", {}).items()):
            out = _evaluate_condition(sub["condition"], sts)
            if out == sub["last"]:
                continue
            sub["last"] = out
            try:
                c.event(mid, out)
            except OSError:
                pass


# fakeha's Hub.set_state (a service call that flips a light) calls this after its state event, as transition() does.
states_changed = recheck_conditions


def _unsubscribe(c, m):
    """unsubscribe_events: Clarity's (entities, events, WebRTC), and the home's condition subscriptions."""
    import fakeha
    getattr(c, "condition_subs", {}).pop(m.get("subscription"), None)
    fakeha.HANDLERS["unsubscribe_events"](c, m)


# Integrations' names as their manifests give them, for the ones the corpus uses; any other, its domain in title case.
_MANIFEST_NAMES = {"group": "Group", "esphome": "ESPHome", "template": "Template", "demo": "Demo", "mqtt": "MQTT",
                   "zha": "Zigbee Home Automation", "hue": "Philips Hue", "met": "Meteorologisk institutt (Met.no)"}


def _manifest(domain):
    """`manifest/list`'s entry for [domain]: what the History panel's integrations filter reads of it."""
    return {"domain": domain, "name": _MANIFEST_NAMES.get(domain, domain.replace("_", " ").title()),
            "integration_type": "hub"}


def _const(fn):
    return lambda c, m: c.result(m["id"], fn())


def themes():
    """frontend/get_themes: the shared themes (home.json), and the current case's own beside them (#3438)."""
    own = CASE.get("themes") or {}
    if not own:
        return HOME["themes"]
    return {**HOME["themes"], "themes": {**(HOME["themes"].get("themes") or {}), **own}}


HANDLERS = {
    "auth/current_user": _const(user),
    "config/auth/list": _const(users),
    "frontend/get_themes": _const(themes),
    "lovelace/resources": _const(lambda: _cards.resources(CARDS) + CASE["resources"]),
    "config/entity_registry/list_for_display": _const(registry),
    "config/entity_registry/list": _const(registry_full),
    # Some entries at once, by entity: none for an id the registry doesn't have (Vitro's calendar card reads its colors).
    # A vacuum's More Info finds its battery by their device classes.
    "config/entity_registry/get_entries": lambda c, m: (lambda all_: c.result(m["id"], {
        eid: all_.get(eid) for eid in m.get("entity_ids") or []}))(registry_extended()),
    # The more-info dialog and some cards ask for one entry; the fixture's, or HA's answer for an entity without one.
    "config/entity_registry/get": lambda c, m: (lambda hit: c.result(m["id"], hit) if hit else c.result(
        m["id"], None, success=False, error={"code": "not_found", "message": "Entity not found"}))(
        registry_extended().get(m.get("entity_id"))),
    # An admin's page reads HA's HTTP settings (a banner about a proxy); the fake has no proxy and no pending change.
    "http/config": _const(lambda: {"config": {}, "pending_config": None}),
    "config/device_registry/list": _const(devices),
    # The devices Home Assistant split into one per integration: the fixture's, by the old id ({"split_ids": [...]}).
    "config/device_registry/list_composite_splits": _const(lambda: fixture().get("composite_splits") or {}),
    "config/area_registry/list": _const(areas),
    "config/floor_registry/list": _const(lambda: fixture().get("floors") or []),
    "config/label_registry/list": _const(labels),
    "person/list": _const(lambda: {"storage": fixture().get("persons") or [], "config": []}),
    # HA's admin tiles (the Home dashboard's repairs and discovered-devices cards): the fixture's open repairs issues,
    # and its config flows in progress, sent as HA's first, whole-list event (`type: null`). None in a made-up home.
    "repairs/list_issues": _const(lambda: {"issues": fixture().get("repairs") or []}),
    "frontend/get_system_data": lambda c, m: c.result(m["id"], {"value": (fixture().get("system_data") or {}).get(m.get("key"))}),
    # HA's energy preferences: the fixture's `energy_prefs`, else what Home Assistant answers a home without them.
    "energy/get_prefs": lambda c, m: (c.result(m["id"], fixture()["energy_prefs"]) if fixture().get("energy_prefs") is not None
                                      else c.result(m["id"], None, success=False, error={"code": "not_found", "message": "No prefs"})),
    # The cost statistics Home Assistant made for priced sources: none in a made-up home without prices.
    "energy/info": _const(lambda: {"cost_sensors": {}, "solar_forecast_domains": []}),
    "energy/solar_forecast": lambda c, m: c.result(m["id"], solar_forecast()),
    "energy/fossil_energy_consumption": lambda c, m: c.result(m["id"], fossil_consumption(m)),
    "config_entries/flow/subscribe": lambda c, m: (c.result(m["id"]), c.event(m["id"], [
        {"type": None, "flow_id": f["flow_id"], "flow": f} for f in fixture().get("flows") or []])),
    # In the language the page asks for (the user's profile, user_data below), English filling the rest.
    "frontend/get_translations": lambda c, m: c.result(m["id"], {"resources": translations_for(
        m.get("category"), m.get("integration"), m.get("language") or "en")}),
    # The user's frontend profile (a case's `user_data`): HA's page reads `language` for its language and formats.
    "frontend/get_user_data": lambda c, m: c.result(m["id"], {"value": user_data(m.get("key"))}),
    "frontend/subscribe_user_data": lambda c, m: (c.result(m["id"]), c.event(m["id"], {"value": user_data(m.get("key"))})),
    "frontend/get_icons": lambda c, m: c.result(m["id"], {"resources": icons(m.get("category"), m.get("integration"))}),
    "render_template": _render_template,
    "subscribe_condition": _subscribe_condition,
    "unsubscribe_events": _unsubscribe,
    # The logbook asks which runs it has traces for: the case's `traces`, by context id; none by default.
    "trace/contexts": _const(lambda: fixture().get("traces") or {}),
    # Bubble Card asks for its optional companion integration's modules: not installed, so HA's unknown-command error.
    "bubble_card_tools/list_modules": lambda c, m: c.result(m["id"], None, success=False, error={
        "code": "unknown_command", "message": "Unknown command."}),
    # The History panel's sources pane (#1736): each entity's integration, the integrations' manifests (their names,
    # for the integrations filter), and the config entries (none in a made-up home), as HA answers them.
    "entity/source": _const(lambda: {e["ei"]: {"domain": e["pl"]} for e in fixture().get("entities") or [] if e.get("pl")}),
    "manifest/list": lambda c, m: c.result(m["id"], [_manifest(d) for d in sorted(
        set(m.get("integrations") or [e["pl"] for e in fixture().get("entities") or [] if e.get("pl")]))]),
    "config_entries/get": _const(lambda: fixture().get("config_entries", [])),
    "brands/access_token": _const(lambda: {"token": FAKE_BRANDS_TOKEN} if fixture().get("config_entries") else {}),
    "history/stream": _history_stream,
    "history/history_during_period": _history_period,
    "recorder/get_statistics_metadata": lambda c, m: c.result(m["id"], statistics_metadata(m.get("statistic_ids"))),
    "recorder/statistic_during_period": lambda c, m: c.result(m["id"], statistic_during_period(m)),
    "recorder/statistics_during_period": lambda c, m: c.result(m["id"], statistics(
        m.get("statistic_ids"), m.get("start_time"), m.get("end_time"), m.get("period"), m.get("types"))),
    "logbook/event_stream": _logbook,
    "logbook/get_events": _logbook_events,
    # An update entity's release notes (`update/release_notes`): the fixture's Markdown (or null), and from HA 2026.12
    # in its new shape with the entity's messages (none in the corpus).
    "update/release_notes": lambda c, m: c.result(m["id"], _release_notes(m)),
    "todo/item/subscribe": _todo,
    "timer_list/item/subscribe": _timer_list,
    "media_player/browse_media": _browse_media,
    # The sidebar's notification count: a case's `notifications` (notification_id -> HA's notification), sent as HA's
    # first event (`type: current`), else none (#2999).
    "persistent_notification/subscribe": lambda c, m: (c.result(m["id"]), c.event(m["id"], {
        "type": "current", "notifications": fixture().get("notifications") or {}})),
    "weather/subscribe_forecast": _forecast,
    "calendar/event/subscribe": _calendar,
}


def _release_notes(m):
    notes = (fixture().get("release_notes") or {}).get(m.get("entity_id"))
    if _frontend.release() == "2026.11":
        return notes
    return {"release_notes": notes, "messages": []}


# ---- HTTP: the harness's own routes, fixtures, community cards, REST history

def _rest_history(path, query):
    """GET /api/history/period/<start>?filter_entity_id=a,b&end_time=..&minimal_response&no_attributes
    &skip_initial_state: full state objects for each entity's first row (unless minimal), as HA's REST API answers
    (mini-graph-card and apexcharts-card ask this way). With skip_initial_state, the state an entity already had at the
    start isn't sent, only its changes after it (apexcharts-card asks so when it extends a cached history)."""
    start = urllib_unquote(path[len("/api/history/period/"):]) or None
    ids = [i for i in (query.get("filter_entity_id", [""])[0]).split(",") if i]
    minimal = "minimal_response" in query
    no_attr = "no_attributes" in query
    rows = history(ids, start, query.get("end_time", [None])[0], no_attr, minimal)
    t0 = round(parse_time(start) if start else NOW - 86400, 6)
    out = []
    for eid in ids:
        lst = []
        kept = rows.get(eid, [])
        if "skip_initial_state" in query and kept and kept[0]["lu"] == t0:
            kept = kept[1:]
        for i, r in enumerate(kept):
            t = iso(r["lu"])
            if i == 0 or not minimal:
                lst.append({"entity_id": eid, "state": r["s"], "attributes": r.get("a", {}), "last_changed": t, "last_updated": t})
            else:
                lst.append({"state": r["s"], "last_changed": t})
        out.append(lst)
    return out


def urllib_unquote(s):
    import urllib.parse
    return urllib.parse.unquote(s)


def fixture_file(rel):
    """The file at `rel` under the corpus's fixtures/ folder, or None: one outside it or missing is none."""
    if not HOME.get("fixtures_dir"):
        return None
    base = os.path.realpath(HOME["fixtures_dir"])
    full = os.path.realpath(os.path.join(base, rel))
    return full if full.startswith(base + os.sep) and os.path.isfile(full) else None


# A fixture picture past Vitro's in-memory image cap (ImageBody.MAX_IMAGE_BYTES, 12 MiB), which HA's img shows as
# any other (#1783): `<name>.oversized.png` is `<name>.png` made 13 MiB by a chunk of zeros decoders skip (`vtPd`, private
# and ancillary), before its IEND. Made on request, so the corpus doesn't carry it; ParityRender makes the same bytes.
OVERSIZED_SUFFIX = ".oversized.png"
OVERSIZED_BYTES = 13 << 20


def oversized_fixture(rel):
    """`rel`'s padded picture when it names `<name>.oversized.png` and `<name>.png` is a fixture, else None."""
    if not rel.endswith(OVERSIZED_SUFFIX):
        return None
    base = fixture_file(rel[:-len(OVERSIZED_SUFFIX)] + ".png")
    if not base:
        return None
    with open(base, "rb") as f:
        data = f.read()
    return pad_png(data, OVERSIZED_BYTES)


def pad_png(data, size):
    """`data` (a PNG ending in its IEND chunk) at `size` bytes: a `vtPd` chunk of zeros before the IEND."""
    import struct
    import zlib
    iend = len(data) - 12
    if data[iend + 4:iend + 8] != b"IEND":
        raise ValueError("not a PNG ending in IEND")
    pad = bytes(size - len(data) - 12)
    chunk = struct.pack(">I", len(pad)) + b"vtPd" + pad + struct.pack(">I", zlib.crc32(b"vtPd" + pad) & 0xFFFFFFFF)
    return data[:iend] + chunk + data[iend:]


# ---- cameras: one still each, on every path (#1275)
#
# A live camera's frame is never the same twice, so the device run could only call its card unsettled. Here a camera
# shows one still on every path HA's frontend and Vitro take: its snapshot (/api/camera_proxy), its MJPEG stream
# (/api/camera_proxy_stream: the same bytes, again and again) and its HLS stream (camera/stream: a video of that one
# picture, every frame the same). Both engines then draw one picture, and the card around it is what's compared. The
# harness has no WebRTC peer (no WEBRTC_CAMERAS), so a camera that offers it fails its offer on both sides.

# The still a camera without its own fixture picture shows (fixture_images.py draws it).
CAMERA_STILL = "images/camera.png"
# Seconds between the MJPEG stream's pictures, the first sent at once (#2862). GeckoView repaints each one, and at a
# non-integer scale an identical picture a few pixels differently, so a part landing between the device run's
# screenshots kept camera More Info cases from settling. Slower, never stopped: a gone client is noticed only on a write,
# and streams left open fill GeckoView's per-host connection limit. Under Vitro's MJPEG player's 15 s drop, with
# headroom (StillStreamCadence in test_fakehome reads both sides from source).
STILL_MJPEG_INTERVAL_S = 13
# Pictures the MJPEG stream opens with, at once (#2938): the host capture's Chromium (Playwright's HeadlessChrome 141)
# draws a multipart picture, and fires the <img>'s `load` that takes HA's camera out of "Connecting", only once the next
# part has come, so with one the host refs stayed black at "Connecting" for the interval. Both are the same bytes, and
# land as the stream opens, before any settle: the cadence after them is unchanged.
STILL_MJPEG_OPENING = 2
# The still's HLS loop, in seconds, when its video is missing (still_video.LOOP_S; a committed video says its own).
STILL_LOOP_S = 4


def camera_two_way_audio(cam):
    """fakeha's `camera/capabilities` hook: whether the case gives this camera two-way audio (its fixture's
    `camera_capabilities`, e.g. `{"camera.front_door": {"two_way_audio": true}}`, #2880), so HA's dialog and Vitro's
    sheet offer Talk. Without it a camera has none, as every camera case before."""
    return (fixture().get("camera_capabilities") or {}).get(cam, {}).get("two_way_audio") is True


def camera_still(cam):
    """(bytes, content type) of a camera's one still: the case's own picture for it (its entity_picture under
    fixtures/), else CAMERA_STILL. None without a fixtures folder (Clarity's still then)."""
    import mimetypes
    st = (CASE["fixture"].get("states") or {}).get(cam) or {}
    pic = str((st.get("attributes") or {}).get("entity_picture") or "").split("?")[0]
    full = (pic.startswith(FIXTURE_PREFIX) and fixture_file(pic[len(FIXTURE_PREFIX):])) or fixture_file(CAMERA_STILL)
    if not full:
        return None
    with open(full, "rb") as f:
        return f.read(), mimetypes.guess_type(full)[0] or "application/octet-stream"


def camera_mjpeg(cam):
    """fakeha's MJPEG hook: the camera's still as every picture of its stream, byte for byte the snapshot's, the first
    STILL_MJPEG_OPENING of them at once. None for a camera the case doesn't have, which fakeha answers 404 as HA does
    (and without a fixtures folder)."""
    if cam not in (CASE["fixture"].get("states") or {}):
        return None
    still = camera_still(cam)
    return still and (still[1], [still[0]], 1 / STILL_MJPEG_INTERVAL_S, STILL_MJPEG_OPENING)


def still_video(data, codec="h264"):
    """(folder, source.json) of the committed HLS loop of one still (its bytes) in [codec], made by still_video.py
    under the fixtures' videos/ folder: the one whose source.json names the picture's SHA-256 and that codec (an
    H.264 video's says none). The fake never encodes, so the device job needs no ffmpeg. Raises camera.Unavailable
    for a still with no committed video in that codec."""
    import camera
    key = hashlib.sha256(data).hexdigest()
    base = HOME.get("fixtures_dir") and os.path.join(HOME["fixtures_dir"], "videos")
    for name in sorted(os.listdir(base)) if base and os.path.isdir(base) else []:
        try:
            with open(os.path.join(base, name, "source.json")) as f:
                source = json.load(f)
        except (OSError, ValueError):
            continue
        if source.get("sha256") == key and source.get("codec", "h264") == codec:
            return os.path.join(base, name), source
    raise camera.Unavailable(f"no committed {codec} video of this camera still (sha256 {key[:12]}): add it to "
                             "still_video.py's STILLS and run it")


def stream_codec():
    """The codec the home asks the camera stills' HLS in (`stream_codec` in its post): vp9 for the host capture, whose
    browser plays no H.264 (#2943); h264 for everyone else, the device included. One variant either way: HA's
    ha-hls-player sends a one-variant master straight to its media playlist, so the device's path is as before."""
    return "vp9" if HOME.get("stream_codec") == "vp9" else "h264"


# The HLS CODECS of an H.264 still video and of camera.py's streams: main at level 3.1 (an H.264 source.json names none).
H264_CODECS = "avc1.4d401f"


def camera_codecs(cam):
    """fakeha's master-playlist hook: the HLS CODECS of the video [cam] plays (camera_video), as its source.json says;
    H.264 for camera.py's own streams and a still with no committed video."""
    import camera
    still = camera_still(cam)
    if not still:
        return H264_CODECS
    try:
        return still_video(still[0], stream_codec())[1].get("codecs", H264_CODECS)
    except camera.Unavailable:
        return H264_CODECS


def camera_video(cam, profile):
    """fakeha's HLS hook: (segments in the loop, its folder(), its size "WxH" for the master playlist) of the committed
    video of the camera's still. Without a still (no fixtures folder), camera.py's own stream at the profile's size."""
    import camera
    still = camera_still(cam)
    if not still:
        return camera.segments(profile), lambda: os.path.join(camera.root(), profile), None
    try:
        folder, source = still_video(still[0], stream_codec())
    except camera.Unavailable as e:
        def missing(e=e):
            raise e
        return STILL_LOOP_S // camera.SEGMENT_S, missing, None
    return source["loop_s"] // camera.SEGMENT_S, lambda: folder, source["size"]


def http_get(path, query):
    """(status, body, content type) for a route this home serves, or None for fakeha's own."""
    import mimetypes
    # fakeha normally caches these URLs for a year. Either build can follow the other at the same URL.
    if any(p["version"] == FRONTEND_VERSION and path in p["chunks"] for p in ORACLES.values()):
        body = CASE.get("oracle_chunks", {}).get(path)
        if body is None:
            body = (Path(frontend_root()) / path[1:]).read_bytes()
        return 200, body, "application/javascript", "no-store"
    if path.startswith("/hacsfiles/"):
        parts = path[len("/hacsfiles/"):].split("/", 1)
        if len(parts) != 2 or ".." in parts[1].split("/"):
            return 404, b"", "text/plain"
        try:
            p = _cards.path(parts[0], parts[1], CARDS)
        except Exception as e:  # noqa: BLE001 - a bad download is a 502, said out loud
            return 502, str(e).encode(), "text/plain"
        if not p:
            return 404, b"", "text/plain"
        with open(p, "rb") as f:
            body = f.read()
        if parts[0] == "clock-weather-card" and p.endswith(".svg"):
            body = _svg_still.still(body)  # icons that never stop, standing at one moment
        ctype = "application/javascript" if p.endswith(".js") else (mimetypes.guess_type(p)[0] or "application/octet-stream")
        return 200, body, ctype
    if path.startswith("/api/brands/"):
        icons = {"/api/brands/integration/daylight/icon.png": "images/brand.png",
                 "/api/brands/integration/daylight/dark_icon.png": "images/brand-dark.png"}
        full = fixture_file(icons[path]) if path in icons and query.get("token") == [FAKE_BRANDS_TOKEN] else None
        if not full:
            return 404, b"", "text/plain"
        with open(full, "rb") as f:
            return 200, f.read(), "image/png"
    if path.startswith("/api/camera_proxy/"):
        # A camera's snapshot (HA's poster for a live camera, Vitro's still and its snapshot polling): the camera's
        # one still (camera_still). Without a fixtures folder, Clarity's.
        still = camera_still(urllib_unquote(path[len("/api/camera_proxy/"):]))
        if still:
            return 200, still[0], still[1]
    if path.startswith("/api/image_proxy/"):
        # An image entity's own picture (HA's computeImageUrl): its fixture picture, as a camera's still is found.
        still = camera_still(urllib_unquote(path[len("/api/image_proxy/"):]))
        if still:
            return 200, still[0], still[1]
    if path.startswith(FIXTURE_PREFIX) and HOME.get("fixtures_dir"):
        rel = path[len(FIXTURE_PREFIX):]
        full = fixture_file(rel)
        big = None if full else oversized_fixture(rel)
        if big is not None:
            return 200, big, "image/png"
        if not full:
            return 404, b"", "text/plain"
        with open(full, "rb") as f:
            return 200, f.read(), mimetypes.guess_type(full)[0] or "application/octet-stream"
    if path.startswith("/api/history/period/"):
        return 200, json.dumps(_rest_history(path, query)).encode(), "application/json"
    if path == "/api/vitro-parity/held":
        return 200, json.dumps({"now": HELD["now"]} if HELD["now"] else {}).encode(), "application/json"
    if path == "/vitro-parity/state":
        return 200, json.dumps({"case": CASE["id"], "now": NOW, "unknown": sorted(_hub().unknown)}).encode(), "application/json"
    return None


def _hub():
    import fakeha
    return fakeha.Handler.hub


def http_post(path, body):
    if path == "/vitro-parity/home":
        set_home(json.loads(body))
        # Which HA release this fake serves (frontend_pin.py, fixed when it starts): the device run checks it (#2882).
        return 200, json.dumps({"now": NOW, "release": _frontend.release(), "ha": HA_VERSION}).encode(), "application/json"
    if path == "/vitro-parity/case":
        doc = json.loads(body)
        try:
            stamp, chunks = oracle_patches.prepare(ORACLES, doc.get("fixture") or {}, FRONTEND_VERSION, frontend_root)
        except (OSError, ValueError) as e:
            return 400, f"Cannot prepare parity oracle: {e}".encode(), "text/plain"
        HELD["now"] = None
        CASE["resources"] = case_resources(doc.get("resources"))
        CASE["dashboard"] = doc.get("dashboard")
        CASE["themes"] = doc.get("themes") or {}
        set_case(doc["id"], doc.get("fixture"), _hub(), chunks=chunks)
        return 200, json.dumps({"case": CASE["id"], "states": len(_hub().states), **stamp}).encode(), "application/json"
    if path == "/vitro-parity/transition":
        return 200, json.dumps(transition(json.loads(body)["states"], _hub())).encode(), "application/json"
    if path == "/vitro-parity/held":
        now = json.loads(body).get("now")
        HELD["now"] = int(now) if isinstance(now, (int, float)) and not isinstance(now, bool) and now > 0 else None
        return 200, json.dumps({"now": HELD["now"]}).encode(), "application/json"
    return None


# ---- keeping the corpus's fixtures on one timeline

def sync_fixtures(corpus_dir, check=False):
    """Writes into each case's fixture the state, last change and last update (and a series' own attributes) that its
    entities' history series give at the home's now, as states() serves them, so the JSON says what HA draws. With
    check, changes nothing and returns the cases whose fixtures disagree."""
    with open(os.path.join(corpus_dir, "home.json")) as f:
        set_home(json.load(f))
    out = []
    folder = os.path.join(corpus_dir, "corpus")
    for name in sorted(os.listdir(folder)):
        if not name.endswith(".json"):
            continue
        path = os.path.join(folder, name)
        with open(path) as f:
            doc = json.load(f)
        fx = doc.get("fixture") or {}
        CASE.update(id=name[:-5], fixture=fx)
        changed = False
        for eid in fx.get("history") or {}:
            st = (fx.get("states") or {}).get(eid)
            s = _series(eid)
            if st is None or s is None:
                continue
            want = {"state": s.value(NOW), "last_changed": round(s.last_change(NOW) - NOW)}
            if s.last_update(NOW) != s.last_change(NOW):
                want["last_updated"] = round(s.last_update(NOW) - NOW)
            own = s.attributes(NOW)
            if own is not None:
                want["attributes"] = dict(st.get("attributes") or {}, **own)
            for k, v in want.items():
                if st.get(k) != v:
                    st[k] = v
                    changed = True
            if "last_updated" in st and "last_updated" not in want:
                del st["last_updated"]
                changed = True
        if changed:
            out.append(name[:-5])
            if not check:
                with open(path, "w") as f:
                    json.dump(doc, f, indent=1, ensure_ascii=False)
                    f.write("\n")
    return out


if __name__ == "__main__":
    # python3 tools/vitro-parity/fakehome.py sync [--check]: the fixtures' states from their own history series.
    if len(sys.argv) > 1 and sys.argv[1] == "sync":
        corpus = os.path.join(HERE, "..", "..", "engines", "engine-vitro", "src", "test", "parity")
        changed = sync_fixtures(corpus, check="--check" in sys.argv)
        print(("out of step: " if "--check" in sys.argv else "updated: ") + (", ".join(changed) or "none"))
        sys.exit(1 if changed and "--check" in sys.argv else 0)

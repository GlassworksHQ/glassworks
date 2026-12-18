#!/usr/bin/env python3
"""HA core's entity texts (English, and the LANGUAGES below) and icons for the parity harness's fake Home Assistant (MIT; the data itself is
HA core's, Apache-2.0).

The frontend doesn't carry the words a card shows for a state ("Heat/Cool", "Armed away") or the icon of a state:
Home Assistant's backend sends them (`frontend/get_translations`, `frontend/get_icons`) from each integration's
compiled `translations/en.json` and `icons.json`. This script takes them from the `homeassistant` wheel on PyPI,
pinned by version and SHA-256 (the release that ships the frontend build the harness pins, frontend_pin.py), and writes
the part the fake answers with to hacore-<version>.json next to it, which is committed. Rerun it for a newer HA.

It also reads, from the same wheel's Python source (parsed, never imported or run), which attributes HA keeps in the
state of an entity that isn't available (`unavailable`: the shared ones every entity writes, and each domain's
capability attributes), so the transition cases' unavailable states hold what HA's do (transitions.py). Parsing HA's
source takes Python 3.12 or newer, and 3.14 for the pinned cores, 2026.11.3 and 2026.12.2 (their `except A, B:`). Only regenerating needs
it: CI and the tests read the committed JSON (test_unavailable.py's wheel check, which runs only with the wheel cached,
fails on an older Python and says to use 3.14).

Touches: downloads the wheel once into the cache Clarity uses (GW_PERF_CACHE, default ~/.cache/glassworks-perf/dl),
reads it as a zip (nothing in it is run, its source is only parsed), and writes tools/vitro-parity/hacore-<version>.json.

  python3 tools/vitro-parity/hacore.py                              # the default release's (Python 3.12+)
  GW_VITRO_PARITY_HA=2026.11 python3.14 tools/vitro-parity/hacore.py   # an older release's (both need Python 3.14)
"""
import ast
import hashlib
import json
import os
import shutil
import sys
import urllib.request
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import frontend_pin  # noqa: E402

# The homeassistant wheels of the harness's releases (frontend_pin.RELEASES): version -> (SHA-256, PyPI URL).
WHEELS = {
    "2026.12.2": ("ba1da4daddd82935861078a7dfd118e8e9565b0e0a38bc670c9aa559870ef6e6",
                  "https://files.pythonhosted.org/packages/d6/81/64b96a81f15c64595a240c7daf5eab7cb960e575a5217adabdb0a4f7d4b2/"),
    "2026.12.0b2": ("bfad648f673ef53cb51e79e0a14fe4e9a86ba232b0e5b69bc3604ef431890ae6",
                    "https://files.pythonhosted.org/packages/c3/99/08d483a1bb5467fa23af8d8c5eda9644ed1dfd1285057830a7c1afcec9d9/"),
    "2026.11.3": ("1812e29d14ae255441427abdbbb14941e753689f7add6c967f9d6075fd97348d",
                  "https://files.pythonhosted.org/packages/28/03/f6b655bae36492b3c2cfc17145d559309081c68ec21c578bc78e4cb027f3/"),
}
# The selected release's core (GW_VITRO_PARITY_HA, as frontend_pin.py reads it).
VERSION = frontend_pin.HA_VERSION
WHEEL = f"homeassistant-{VERSION}-py3-none-any.whl"
SHA256 = WHEELS[VERSION][0]
URL = WHEELS[VERSION][1] + WHEEL
LICENSE = "Apache-2.0"
HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, f"hacore-{VERSION}.json")
CACHE = os.environ.get("GW_PERF_CACHE") or os.path.join(os.path.expanduser("~"), ".cache", "glassworks-perf")

# Translation categories the frontend asks for while it draws a dashboard (entity_component: the domains' state
# words; entity: an integration's own names for its entities, by translation key), and `title` (integration names).
CATEGORIES = ("entity_component", "entity", "title")
# The languages the corpus's cases may set as the user's (a fixture's `user_data.language.language`), besides
# English: their texts come from each integration's translations/<language>.json, in the same categories.
LANGUAGES = ("de", "fr")
# Integrations whose own entity texts (category `entity`) and icons the fixtures may use as a platform. The entity
# domains' texts (entity_component) are always all in.
PLATFORMS = ("demo", "template", "sun", "met", "person", "local_calendar", "local_todo", "shopping_list",
             "input_boolean", "input_number", "input_select", "input_text", "input_button", "input_datetime",
             "group", "switch_as_x", "zone", "mqtt", "esphome", "zha", "hue", "sonos", "cast")


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def wheel_path():
    os.makedirs(os.path.join(CACHE, "dl"), exist_ok=True)
    path = os.path.join(CACHE, "dl", WHEEL)
    if not os.path.exists(path):
        tmp = path + ".part"
        with urllib.request.urlopen(URL, timeout=600) as r, open(tmp, "wb") as f:
            shutil.copyfileobj(r, f)
        os.replace(tmp, path)
    got = sha256(path)
    if got != SHA256:
        raise SystemExit(f"{WHEEL}: SHA-256 {got}, expected {SHA256}; not used (delete it to fetch again)")
    return path


def extract(z):
    """{"translations": {component: {category: tree}}, "icons": {component: {category: tree}}}: every entity domain's
    entity_component texts and icons, and the PLATFORMS' own entity texts and icons."""
    translations, icons = {}, {}
    localized = {lang: {} for lang in LANGUAGES}
    for name in sorted(z.namelist()):
        parts = name.split("/")
        if len(parts) < 4 or parts[0] != "homeassistant" or parts[1] != "components":
            continue
        comp = parts[2]
        if parts[3:] == ["translations", "en.json"]:
            d = json.loads(z.read(name))
            keep = {c: d[c] for c in CATEGORIES if c in d and (c != "entity" or comp in PLATFORMS)}
            if "entity_component" in d or comp in PLATFORMS:
                translations[comp] = keep
        elif len(parts) == 5 and parts[3] == "translations" and parts[4][:-5] in LANGUAGES and parts[4].endswith(".json"):
            d = json.loads(z.read(name))
            keep = {c: d[c] for c in CATEGORIES if c in d and (c != "entity" or comp in PLATFORMS)}
            if keep:
                localized[parts[4][:-5]][comp] = keep
        elif parts[3:] == ["icons.json"]:
            d = json.loads(z.read(name))
            keep = {c: d[c] for c in ("entity_component", "entity") if c in d and (c != "entity" or comp in PLATFORMS)}
            if keep:
                icons[comp] = keep
    # Icons only for components that have texts here too (an entity domain or a listed platform).
    icons = {k: v for k, v in icons.items() if k in translations}
    localized = {lang: {k: v for k, v in comps.items() if k in translations} for lang, comps in localized.items()}
    return {"translations": translations, "icons": icons, "localized": localized}


def _module_strings(tree):
    """{NAME: "value"} for a module's `NAME = "value"` and {Class: {MEMBER: "value"}} for its string enums."""
    consts, enums = {}, {}
    for node in tree.body:
        if isinstance(node, ast.Assign) and isinstance(node.value, ast.Constant) and isinstance(node.value.value, str):
            for t in node.targets:
                if isinstance(t, ast.Name):
                    consts[t.id] = node.value.value
        elif isinstance(node, ast.AnnAssign) and isinstance(node.target, ast.Name) and \
                isinstance(node.value, ast.Constant) and isinstance(node.value.value, str):
            consts[node.target.id] = node.value.value
        elif isinstance(node, ast.ClassDef):
            members = {}
            for b in node.body:
                if isinstance(b, ast.Assign) and isinstance(b.value, ast.Constant) and isinstance(b.value.value, str):
                    members.update({t.id: b.value.value for t in b.targets if isinstance(t, ast.Name)})
            if members:
                enums[node.name] = members
    return consts, enums


def _keys(nodes, resolve):
    """The attribute names a body writes: dict literal keys and `d[KEY] = …` targets, resolved to strings."""
    out = set()
    for top in nodes:
        for n in ast.walk(top):
            exprs = []
            if isinstance(n, ast.Dict):
                exprs = [k for k in n.keys if k is not None]
            elif isinstance(n, ast.Subscript) and isinstance(n.ctx, ast.Store):
                exprs = [n.slice]
            for e in exprs:
                out.add(resolve(e))
    return out


def unavailable_attributes(z):
    """What HA core keeps in the state of an entity that isn't available, read from the wheel's source (nothing run):

    - `shared`: what Entity.__async_calculate_state (helpers/entity.py) writes whatever `available` is: the capability
      attributes, then unit_of_measurement, assumed_state, attribution, device_class, entity_picture, icon,
      friendly_name, supported_features (state_attributes and extra_state_attributes only while available);
    - `restored`: what the entity registry writes for an entity that isn't loaded (write_unavailable_state: its stored
      capabilities, `restored: true`, device_class, icon, friendly_name, supported_features, unit_of_measurement);
    - `domains`: each entity domain's capability attributes, the keys its `capability_attributes` property or
      `_attr_capability_attributes` can return (a key a domain writes only under a supported feature is listed too).
    """
    files = {n: z.read(n).decode("utf-8") for n in z.namelist()
             if n.endswith(".py") and (n in ("homeassistant/const.py", "homeassistant/helpers/entity.py",
                                             "homeassistant/helpers/entity_registry.py")
                                       or (n.startswith("homeassistant/components/") and n.count("/") == 3))}
    core_consts, core_enums = _module_strings(ast.parse(files["homeassistant/const.py"]))

    def resolver(consts, enums, where):
        def resolve(e):
            if isinstance(e, ast.Constant) and isinstance(e.value, str):
                return e.value
            if isinstance(e, ast.Name) and e.id in consts:
                return consts[e.id]
            if isinstance(e, ast.Attribute) and isinstance(e.value, ast.Name) and e.attr in enums.get(e.value.id, {}):
                return enums[e.value.id][e.attr]
            raise SystemExit(f"hacore.py: {where}: can't resolve the attribute key {ast.unparse(e)}")
        return resolve

    def function(tree, name):
        return [n for n in ast.walk(tree) if isinstance(n, ast.FunctionDef) and n.name == name]

    helpers = ast.parse(files["homeassistant/helpers/entity.py"])
    h_consts, h_enums = _module_strings(helpers)
    resolve = resolver({**core_consts, **h_consts}, {**core_enums, **h_enums}, "helpers/entity.py")
    calc = function(helpers, "_Entity__async_calculate_state") or function(helpers, "__async_calculate_state")
    if len(calc) != 1:
        raise SystemExit("hacore.py: helpers/entity.py: no single __async_calculate_state")
    shared = _keys(calc, resolve)
    reg = ast.parse(files["homeassistant/helpers/entity_registry.py"])
    r_consts, r_enums = _module_strings(reg)
    restored = _keys(function(reg, "write_unavailable_state"),
                     resolver({**core_consts, **r_consts}, {**core_enums, **r_enums}, "helpers/entity_registry.py"))
    if not shared or not restored:
        raise SystemExit("hacore.py: found no shared or restored attributes")

    domains = {}
    comps = sorted({n.split("/")[2] for n in files if n.startswith("homeassistant/components/")})
    for comp in comps:
        mine = {n: t for n, t in files.items() if n.startswith(f"homeassistant/components/{comp}/")}
        trees = {n: ast.parse(t) for n, t in mine.items()}
        consts, enums = dict(core_consts), dict(core_enums)
        for t in trees.values():
            c, e = _module_strings(t)
            consts.update(c)
            enums.update(e)
        keys = set()
        # Only the domain's own entity base class: entity.py, else __init__.py (an integration's platform files, such
        # as template/light.py, override a domain's and are left out).
        for base in ("entity.py", "__init__.py"):
            tree = trees.get(f"homeassistant/components/{comp}/{base}")
            if tree is None:
                continue
            resolve = resolver(consts, enums, f"components/{comp}/{base}")
            keys |= _keys(function(tree, "capability_attributes"), resolve)
            for n in ast.walk(tree):
                if isinstance(n, (ast.Assign, ast.AnnAssign)) and isinstance(n.value, ast.Dict):
                    targets = n.targets if isinstance(n, ast.Assign) else [n.target]
                    if any((isinstance(t, ast.Name) and t.id == "_attr_capability_attributes") or
                           (isinstance(t, ast.Attribute) and t.attr == "_attr_capability_attributes") for t in targets):
                        keys |= _keys([n.value], resolve)
            if keys:
                break
        if keys:
            domains[comp] = sorted(keys)
    return {"shared": sorted(shared), "restored": sorted(restored), "domains": domains}


def main():
    if sys.version_info < (3, 12):
        raise SystemExit("hacore.py: HA core's source needs Python 3.12 or newer to parse")
    with zipfile.ZipFile(wheel_path()) as z:
        data = extract(z)
        try:
            data["unavailable"] = unavailable_attributes(z)
        except SyntaxError as e:
            raise SystemExit(f"hacore.py: HA core {VERSION}'s source needs a newer Python than {sys.version.split()[0]} "
                             f"(3.14 for 2026.11.3 and 2026.12): {e}") from e
    doc = {"_comment": f"HA core {VERSION}'s entity texts and icons (homeassistant/components/*/translations/en.json, "
                       f"the LANGUAGES' <language>.json under 'localized', and icons.json, {LICENSE}), and under 'unavailable' the attributes an unavailable entity keeps (helpers/entity.py, each domain's capability_attributes), cut to what the parity harness's fake HA answers with. Written by "
                       "tools/vitro-parity/hacore.py from the PyPI wheel (SHA-256 pinned there); don't edit by hand.",
           "version": VERSION, "wheel_sha256": SHA256, **data}
    with open(OUT, "w") as f:
        json.dump(doc, f, indent=None, separators=(",", ":"), sort_keys=True, ensure_ascii=False)
        f.write("\n")
    print(f"{OUT}: {len(data['translations'])} components, {os.path.getsize(OUT) // 1024} KiB")


if __name__ == "__main__":
    sys.exit(main())

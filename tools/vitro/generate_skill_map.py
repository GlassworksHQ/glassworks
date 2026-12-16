"""Refresh the rule-backed sections of the Vitro dashboard skill."""
import argparse
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
OPTIONS = ROOT / "engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json"
MAP = ROOT / ".agents/skills/vitro-native-dashboard/references/card-migration-map.md"


def names(values):
    return ", ".join(f"`{name}`" for name in sorted(values))


def support(rules):
    defs = rules["defs"]

    def resolve(spec):
        if isinstance(spec, str) and spec.startswith("@"):
            return resolve(defs[spec[1:]])
        return spec

    def supported(entries):
        # A gap is an unconditional fallback, even when listed as a named case.
        result = {}
        for name, spec in entries.items():
            rule = resolve(spec)
            if not isinstance(rule, dict) or "gap" not in rule:
                result[name] = rule
        return result

    cards = supported(rules["cards"])
    view = rules["view"]["keys"]
    tile = resolve(rules["cards"]["tile"])["keys"]
    rows = defs["rowConfig"]
    chips = []
    for spec in defs["mushroomChip"]["anyOf"]:
        branch = resolve(spec)
        if "cases" in branch:
            chips.extend(supported(branch["cases"]))
        elif "gap" not in branch:
            chips.extend(branch["keys"]["type"]["values"])

    yield "## Tier 1 built-in cards"
    yield names(card for card in cards if not card.startswith("custom:"))
    yield "## Tier 2 custom cards with native option rules"
    yield names(card for card in cards if card.startswith("custom:"))
    yield f"**Mushroom chips** — {names(chips)}"
    yield "## Tile features"
    yield f"**Tile domains** — {names(tile['entity']['entity'])}"
    yield f"**`features_position`** — {names(tile['features_position']['values'])}"
    table = ["| Feature | Allowed `style` | Other options |", "| --- | --- | --- |"]
    for feature, case in sorted(supported(defs["tileFeature"]["cases"]).items()):
        keys = supported(case["keys"])
        styles = names(keys["style"]["values"]) if "style" in keys else "—"
        options = names(keys.keys() - {"type", "style"}) or "—"
        table.append(f"| `{feature}` | {styles} | {options} |")
    yield "\n".join(table)
    yield "## Entities rows and picture elements"
    yield f"**Plain row domains** — {names(defs['rowEntity']['entity'])}"
    yield f"**Explicit row types** — {names(supported(rows['cases']).keys() - {rows['default']})}"
    yield f"**Entities headers and footers** — {names(supported(defs['entitiesHeaderFooter']['cases']))}"
    yield f"**Picture elements** — {names(supported(defs['pictureElement']['cases']))}"
    yield "## Views and conditions"
    yield f"**View types** — {names(view['type']['values'])}"
    yield f"**`max_columns`** — {names(view['max_columns']['values'])}"
    yield f"**Section `column_span`** — {names(defs['section']['keys']['column_span']['values'])}"
    yield f"**Condition types** — {names(supported(defs['condition']['cases']))}"


def reasons(node, path=""):
    """Walk the definitions once, leaving @references at their defining paths."""
    if isinstance(node, dict):
        for key, value in node.items():
            if key in ("why", "gap"):
                reason = value.replace("|", r"\|")
                yield f"| `{path}.{key}` | {reason} |"
            else:
                yield from reasons(value, f"{path}.{key}" if path else key)
    elif isinstance(node, list):
        for i, child in enumerate(node):
            yield from reasons(child, f"{path}[{i}]")


def render(document, rules):
    sections = {
        "support": "\n\n".join(support(rules)),
        "reasons": "\n".join([
            "## Why a configuration can fall back", "",
            "Each path points to a rule in `native-options.json`. Look up shared rules under `defs`. "
            "A `gap` always falls back. A `why` explains what happens when a value fails its rule.", "",
            "| Rule | Reason |", "| --- | --- |", *reasons(rules),
        ]),
    }
    for section, content in sections.items():
        start = f"<!-- BEGIN native-options {section} -->"
        end = f"<!-- END native-options {section} -->"
        if document.count(start) != 1 or document.count(end) != 1 or document.index(end) < document.index(start):
            raise ValueError(f"Expected one pair of native-options {section} markers in {MAP}")
        document = document.split(start)[0] + f"{start}\n\n{content}\n\n{end}" + document.split(end)[1]
    return document


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="Fail on stale lists without writing")
    args = parser.parse_args(argv)
    current = MAP.read_text(encoding="utf-8")
    updated = render(current, json.loads(OPTIONS.read_text(encoding="utf-8")))
    if current != updated:
        if args.check:
            print(f"{MAP} is stale. Run python3 tools/vitro/generate_skill_map.py", file=sys.stderr)
            return 1
        MAP.write_bytes(updated.encode("utf-8"))
    return 0


if __name__ == "__main__":
    sys.exit(main())

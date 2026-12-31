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


def resolve(defs, spec):
    if isinstance(spec, str) and spec.startswith("@"):
        return resolve(defs, defs[spec[1:]])
    return spec


def scalar(value):
    # Quote strings that would otherwise read as booleans, null, numbers or a missing value.
    if isinstance(value, str) and value.lower() not in {"", "true", "false", "null"} and not value.isdecimal():
        return value
    return json.dumps(value, ensure_ascii=False)


def option(key, rule):
    if isinstance(rule, dict):
        if "gap" in rule:
            return f"`{key}` (falls back)"
        if rule.get("integer"):
            low, high = rule["range"]
            return f"`{key}` (whole numbers from {low:,} to {high:,})"
        if "values" in rule:
            values = " | ".join(map(scalar, rule["values"]))
            return f"`{key}: {values}`"
    return f"`{key}`"


def card_rows(defs, spec, selectors=()):
    """Keep conditional options with their selector. Combine aliases with identical options."""
    rule = resolve(defs, spec)
    if not isinstance(rule, dict):
        return
    if "keys" in rule:
        fields = [option(key, resolve(defs, value)) for key, value in sorted(rule["keys"].items())
                  if key not in selectors]
        yield " — " + (", ".join(fields) or "no additional keys")
    elif "cases" in rule:
        selector = rule["by"]
        groups = {}
        for value, branch in sorted(rule["cases"].items()):
            for row in card_rows(defs, branch, (*selectors, selector)):
                groups.setdefault(row, []).append(value)
        conjunction = " and " if selectors else " when "
        for row, values in groups.items():
            yield f"{conjunction}`{selector}: {' | '.join(values)}`{row}"


def options(rules):
    yield "## Options by card"
    yield ("The shared keys are " + names(rules["common"]) + ". A bare key can have other constraints. "
           "Run the auditor to check nested options and combinations. A value in quotes is a string.")
    for card, spec in sorted(rules["cards"].items()):
        for row in card_rows(rules["defs"], spec):
            yield f"- `{card}`{row}"


def support(rules):
    defs = rules["defs"]

    def supported(entries):
        # A gap is an unconditional fallback, even when listed as a named case.
        result = {}
        for name, spec in entries.items():
            rule = resolve(defs, spec)
            if not isinstance(rule, dict) or "gap" not in rule:
                result[name] = rule
        return result

    cards = supported(rules["cards"])
    view = rules["view"]["keys"]
    tile = cards["tile"]["keys"]
    rows = defs["rowConfig"]
    chips = []
    for spec in defs["mushroomChip"]["anyOf"]:
        branch = resolve(defs, spec)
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
    yield "**Plain row domains** — any domain"
    yield f"**Explicit row types** — {names(supported(rows['cases']).keys() - {rows['default']})}, and the type Home Assistant gives the entity's own domain (`climate-entity` on a climate)"
    yield f"**Entities headers and footers** — {names(supported(defs['entitiesHeaderFooter']['cases']))}"
    yield f"**Picture elements** — {names(supported(defs['pictureElement']['cases']))}"
    yield "## Views and conditions"
    yield f"**View types** — {names(view['type']['values'])}"
    yield option("max_columns", resolve(defs, view["max_columns"]))
    yield f"**Section {option('column_span', resolve(defs, defs['section']['keys']['column_span']))}**"
    yield f"**Condition types** — {names(supported(defs['condition']['cases']))}"


def reasons(node, path=""):
    """Walk the definitions once, leaving @references at their defining paths."""
    if isinstance(node, dict):
        for key, value in node.items():
            if key in ("why", "gap") and not path.endswith(".keys") and isinstance(value, str):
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
            *options(rules), "",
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

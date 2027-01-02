import { readFileSync } from "node:fs";
import { join } from "node:path";
import { Environment } from "minijinja-js";
import { describe, expect, it } from "vitest";
import {
  AUTO_GENERATED_DASHBOARD_ERROR,
  EXPORT_COMMAND,
  MATCHED_ROWS_NOTE,
  NAMED_ICON_NOTE,
  ORIGINAL_STATES_NOTE,
  SAMPLE_DASHBOARD,
  VITRO_COMPAT,
  type VitroAuditResult,
  auditDashboard,
  auditTemplate,
  isTemplate,
  parseYaml,
  stripCssComments,
  templateError,
  topLevelAtRules,
} from "./vitroCompat";
import { kotlin, kotlinCardModSheets, kotlinSet, kotlinSetMap, kotlinStringMap } from "./vitroSupportSource";
import { shadowKind } from "./vitroCssShadow";
import { clockDatePart, clockDateUndrawn, cardMarginUndrawn } from "./vitroClockDate";
import { renderTemplate } from "./vitroTemplate";
import { cssPaint } from "./vitroCssPaint";
import { cssCustomPropertyName, cssVarNames, findCssVarClose, findCssVarComma, hasCssVar } from "./vitroCss";
import { GRID_GAP_NOTE, GRID_QUERY_NOTE, confirmationNotes, gridNotes } from "./vitroNativeOptions";

const repo = join(import.meta.dirname, "../../..");
const python = readFileSync(join(repo, ".agents/skills/vitro-native-dashboard/scripts/audit_vitro_dashboard.py"), "utf8");
const published = JSON.parse(readFileSync(join(import.meta.dirname, "../../public/vitro-compat.json"), "utf8"));
const engineCompat = join(repo, "engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json");
const engineReads = join(repo, "engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/ha-reads.json");
const nativeOptionsCases = JSON.parse(
  readFileSync(join(repo, "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/native-options-cases.json"), "utf8"),
);

describe("mixed colors", () => {
  const mixes: { css: string; vitro?: boolean }[] = JSON.parse(
    readFileSync(join(repo, "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/css-color-mix-cases.json"), "utf8"),
  ).cases;
  const names = new Set<string>(published.nativeOptions.defs.cssNamedOpaque.values);

  it("rejects inherited JavaScript keys as color spaces", () => {
    for (const space of ["constructor", "__proto__"]) {
      expect(cssPaint(`color-mix(in ${space}, #fff, #000)`, "mix", names)).toBe(false);
    }
  });

  it("are read where the engine reads them", () => {
    expect(mixes.length).toBeGreaterThan(350);
    for (const { css, vitro = true } of mixes) expect(cssPaint(css, "mix", names), css).toBe(vitro);
  });

  it("take a theme's variable in a card's own CSS, not in its config", () => {
    const themed = "color-mix(in srgb, var(--a) 20%, transparent)";
    expect(cssPaint(themed, "color", names)).toBe(true);
    expect(cssPaint(themed, "mix", names)).toBe(false);
  });
});

describe("a box-shadow", () => {
  const { cases }: { cases: { css: string; kind: string }[] } = JSON.parse(
    readFileSync(join(repo, "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/box-shadow-cases.json"), "utf8"),
  );

  it("is read, left to a browser or dropped where the engine does", () => {
    expect(cases.length).toBeGreaterThan(60);
    for (const { css, kind } of cases) expect(shadowKind(css), css).toBe(kind);
  });
});

function pythonSet(name: string): string[] {
  const body = python.match(new RegExp(`^${name} = \\{([\\s\\S]*?)\\}`, "m"))?.[1];
  if (!body) throw new Error(`${name} not found in audit_vitro_dashboard.py`);
  return [...body.matchAll(/"([^"]+)"/g)].map((m) => m[1]);
}

describe("the published compatibility manifest", () => {
  it("requires the closing parenthesis of a Kotlin set initializer", () => {
    expect(kotlinSet("TEST", 'val TEST = setOf("x")')).toEqual(["x"]);
    expect(() => kotlinSet("TEST", 'val TEST = setOf("x"')).toThrow(/initializer/);
  });

  it("is what the checker uses", () => {
    expect(VITRO_COMPAT).toEqual(published);
    expect(published.version).toBe("0.0.3");
  });

  it("lists the card types the Vitro engine draws natively, verbatim", () => {
    expect(published.nativeCoreTypes).toEqual(kotlinSet("CORE_CARD_TYPES"));
    expect(published.nativeHacsTypes).toEqual(kotlinSet("HACS_CARD_TYPES"));
    expect(published.energyFollowers).toEqual(kotlinStringMap("ENERGY_FOLLOWERS"));
    expect(published.nativeCoreTypes).toHaveLength(82);
    expect(published.haOnlyCoreTypes).toEqual(kotlinSet("HA_ONLY_CARD_TYPES"));
    expect(published.haOnlyCoreTypes).toEqual([...pythonSet("HA_ONLY_CARD_TYPES")].sort());
    expect(published.nativeHacsTypes).toHaveLength(34);
  });

  it("says which native cards need a newer Home Assistant, as the engine and the skill's map do", () => {
    const newer = readFileSync(join(repo, "engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/compat/NewerCards.kt"), "utf8");
    const types = [...newer.match(/val newTypes = listOf\(([^)]*)\)/)![1].matchAll(/"([^"]+)"/g)].map((m) => m[1]);
    expect(types).toContain("gas-devices-graph");
    expect(published.coreTypesSince).toEqual({ "2027.1": types });
    for (const type of types) expect(published.nativeCoreTypes).toContain(type);
    const map = readFileSync(join(repo, ".agents/skills/vitro-native-dashboard/references/card-migration-map.md"), "utf8");
    const line = map.split("\n").find((l) => l.startsWith("- These energy cards need Home Assistant 2027.1"))!;
    expect([...line.matchAll(/`([^`]+)`/g)].map((m) => m[1])).toEqual(types);
  });

  // Every list CardCompat routes with, so a card the engine learns to draw (or a new option, sheet or property)
  // can't reach the panel without reaching the site's checker too.
  it("holds every list the engine routes a card with, verbatim", () => {
    // The strict compat rule: what each native card draws exactly as HA does, the engine's own file verbatim.
    expect(published.nativeOptions).toEqual(JSON.parse(readFileSync(engineCompat, "utf8")));
    // What HA reads from each built-in card, so a key HA ignores passes: the engine's generated file verbatim.
    expect(published.haReads).toEqual(JSON.parse(readFileSync(engineReads, "utf8")));
    expect(published.stackTypes).toEqual(kotlinSet("STACK_TYPES"));
    expect(published.cardModSheets).toEqual(kotlinCardModSheets());
    expect(published.cardModOtherKeys).toEqual(kotlinStringMap("CARD_MOD_OTHER_KEYS"));
    expect(published.mushroomCardParts).toEqual(kotlinSet("MUSHROOM_CARD_PARTS"));
    expect(published.mushroomTemplateParts).toEqual(kotlinSet("MUSHROOM_TEMPLATE_PARTS"));
    expect(published.mushroomTitleParts).toEqual(kotlinSet("MUSHROOM_TITLE_PARTS"));
    expect(published.cardModNotApplied).toEqual(kotlinStringMap("CARD_MOD_NOT_APPLIED"));
    expect(published.fontSizeTypes).toEqual(kotlinSet("FONT_SIZE_TYPES"));
    expect(published.cardProperties).toEqual(kotlinSet("CARD_PROPERTIES"));
    expect(published.textShadowTypes).toEqual(kotlinSet("TEXT_SHADOW_TYPES"));
    expect(published.cardFontProperties).toEqual(kotlinSet("CARD_FONT_PROPERTIES"));
    expect(published.cardSideBorderProperties).toEqual(kotlinSet("CARD_SIDE_BORDER_PROPERTIES"));
    expect(published.noSideBorderTypes).toEqual(kotlinSet("NO_SIDE_BORDER_TYPES"));
    expect(published.stackProperties).toEqual(kotlinSet("STACK_PROPERTIES"));
    expect(published.cardVariables).toEqual(kotlinSet("CARD_VARIABLES"));
    expect(published.cardVariableReaders).toEqual(kotlinSetMap("CARD_VARIABLE_READERS"));
    expect(published.cascadeProperties).toEqual(kotlinSet("CASCADE_PROPERTIES"));
    expect(published.clockDateUndrawn).toEqual(kotlinSetMap("CLOCK_DATE_UNDRAWN"));
    expect(published.markdownDisplay).toEqual(kotlinSet("MARKDOWN_DISPLAY"));
    expect(published.pseudoClasses).toEqual(kotlinSet("PSEUDO_CLASSES"));
    expect(published.benignPseudoClasses).toEqual(kotlinStringMap("BENIGN_PSEUDO_CLASSES"));
    expect(published.benignPseudoElements).toEqual(kotlinStringMap("BENIGN_PSEUDO_ELEMENTS"));
    expect(published.benignProperties).toEqual(kotlinStringMap("BENIGN_PROPERTIES"));
    expect(published.liveSurfaceClasses).toEqual(kotlinSetMap("LIVE_SURFACE_CLASSES"));
    expect(published.benignValues).toEqual(kotlinSetMap("BENIGN_VALUES"));
    expect(published.knownGaps).toEqual(kotlinStringMap("KNOWN_GAP_PROPERTIES"));
    expect(published.undrawnMarkdownTags).toEqual(kotlinStringMap("UNDRAWN_MARKDOWN_TAGS"));
  });

  it("matches the audit script's lists", () => {
    expect(new Set(published.nativeCoreTypes)).toEqual(new Set(pythonSet("NATIVE_CORE_TYPES")));
    expect(new Set(published.nativeHacsTypes)).toEqual(new Set(pythonSet("NATIVE_HACS_TYPES")));
    expect(new Set(published.containerTypes)).toEqual(new Set(pythonSet("CONTAINER_TYPES")));
    expect(new Set(Object.keys(published.undrawnMarkdownTags))).toEqual(new Set(pythonSet("UNDRAWN_MARKDOWN_TAGS")));
    // The audit script reads the engine's native-options.json itself.
    expect(python).toContain("engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json");
    expect(python).toContain("engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/ha-reads.json");
    expect(published.containerTypes).toHaveLength(9);
  });

  it("lists button-card's native subset and swipe-card's parameters as the engine does", () => {
    expect(published.buttonCard.layouts).toEqual(kotlinSet("BUTTON_CARD_LAYOUTS"));
    expect(published.buttonCard.actions).toEqual(kotlinSet("BUTTON_CARD_ACTIONS"));
    expect(published.buttonCard.styleParts).toEqual(kotlinSet("BUTTON_CARD_STYLE_PARTS"));
    expect(published.buttonCard.animations).toEqual(kotlinSet("BUTTON_CARD_ANIMATIONS"));
    expect(published.swipeCardParameters).toEqual(kotlinSet("SWIPE_CARD_PARAMETERS"));
    expect(new Set(published.buttonCard.unsupportedOptions)).toEqual(new Set(Object.keys(kotlinStringMap("BUTTON_CARD_UNSUPPORTED_OPTIONS"))));
    expect(new Set(published.buttonCard.unsupportedActionFields)).toEqual(new Set(Object.keys(kotlinStringMap("BUTTON_CARD_UNSUPPORTED_ACTION_FIELDS"))));
    expect(new Set(published.buttonCard.benignProperties)).toEqual(new Set(Object.keys(kotlinStringMap("BENIGN_PROPERTIES"))));
    const text = kotlinSet("BUTTON_CARD_TEXT");
    for (const [part, props] of Object.entries(published.buttonCard.styleProperties) as [string, string[]][]) {
      const body = kotlin.match(new RegExp(`"${part}" to (BUTTON_CARD_TEXT(?: \\+ setOf\\(([^)]*)\\))?|setOf\\(([\\s\\S]*?)\\),\\n)`));
      expect(body, part).toBeTruthy();
      const own = [...(body![2] ?? body![3] ?? "").matchAll(/"([^"]+)"/g)].map((m) => m[1]);
      expect(new Set(props), part).toEqual(new Set(body![1].startsWith("BUTTON_CARD_TEXT") ? [...text, ...own] : own));
    }
    expect(new Set(published.buttonCard.unsupportedOptions)).toEqual(new Set(pythonSet("BUTTON_CARD_UNSUPPORTED_OPTIONS")));
    expect(new Set(published.buttonCard.actions)).toEqual(new Set(pythonSet("BUTTON_CARD_ACTIONS")));
    expect(new Set(published.buttonCard.layouts)).toEqual(new Set(pythonSet("BUTTON_CARD_LAYOUTS")));
  });

  it("walks the same containers the engine flattens", () => {
    expect(published.containerTypes).toEqual(kotlinSet("CONTAINER_TYPES"));
    // The checker reads a container's `cards:` for all but `conditional` and `custom:mod-card`, whose child is `card:`.
    expect(kotlinSet("CARDS_FIELD_TYPES")).toEqual(published.containerTypes.filter((t: string) => t !== "conditional" && t !== "custom:mod-card"));
    expect(kotlin).toContain('"conditional", "custom:mod-card" -> listOfNotNull(raw.optJSONObject("card")');
    expect(kotlin).toContain("c.type in CONTAINER_TYPES");
  });
});

// The strict compat rule's shared cases: NativeOptionsTest routes the same configs in the engine, so the checker and
// the panel can't disagree about one, nor word its first reason differently.
describe("the strict compat rule, case for case with the engine", () => {
  const FRONTEND = "Home Assistant's frontend draws this view: ";
  type Case = { what: string; route: string; reason?: string; templates?: unknown; nativePopUp?: string };
  const routeOf = (input: unknown): [string, string | null] => {
    const r = auditDashboard(JSON.stringify(input));
    expect(r.ok, r.error).toBe(true);
    // HA's frontend takes the whole view, whatever else in it would go to an island (WebFallback decides first).
    const reasons = r.triggers.map((t) => t.reasons[0]);
    const frontend = reasons.find((x) => x.startsWith(FRONTEND));
    if (frontend !== undefined) return ["frontend", frontend.slice(FRONTEND.length)];
    return reasons.length > 0 ? ["island", reasons[0]] : ["native", null];
  };
  const check = (c: Case, input: unknown) => {
    const [route, reason] = routeOf(input);
    expect(route, `${c.what}: ${reason}`).toBe(c.route);
    if (c.reason !== undefined) expect(reason, c.what).toBe(c.reason);
    if (c.nativePopUp) expect(auditDashboard(JSON.stringify(input)).warnings, c.what).toEqual([]);
  };

  it("routes every card case as the engine does", () => {
    for (const c of nativeOptionsCases.cards as (Case & { card: unknown })[]) check(c, { button_card_templates: c.templates, views: [{ cards: [c.card] }] });
  });

  it("routes every view case as the engine does", () => {
    for (const c of nativeOptionsCases.views as (Case & { view: unknown })[]) check(c, { views: [c.view] });
  });
});

describe("auditDashboard and custom:button-card", () => {
  const audit = (cards: unknown[], extra: Record<string, unknown> = {}) => auditDashboard(JSON.stringify({ ...extra, views: [{ cards }] }));

  it("draws a button-card without JavaScript natively, and sends JavaScript templates to an island", () => {
    expect(audit([{ type: "custom:button-card", entity: "light.a", show_state: true, styles: { card: [{ height: "80px" }], name: [{ "font-size": "14px" }] } }]).totals)
      .toEqual({ tier1: 0, tier2: 1, tier3: 0 });
    const js = audit([{ type: "custom:button-card", entity: "light.a", name: "[[[ return 'x' ]]]" }]);
    expect(js.totals.tier3).toBe(1);
    expect(js.triggers[0].reasons.join()).toMatch(/JavaScript templates/);
    // Four brackets are an escape for text, not JavaScript.
    expect(audit([{ type: "custom:button-card", name: "[[[[x]]]]" }]).totals.tier3).toBe(0);
  });

  it("sends a timer's countdown to an island, as the engine does", () => {
    const timer = audit([{ type: "custom:button-card", entity: "timer.laundry", show_state: true }]);
    expect(timer.totals.tier3).toBe(1);
    expect(timer.triggers[0].reasons.join()).toMatch(/timer/);
    expect(audit([{ type: "custom:button-card", entity: "timer.laundry" }]).totals.tier3).toBe(0);
    // `show_state` as button-card reads it: the string "0" is on; false and 0 are off.
    expect(audit([{ type: "custom:button-card", entity: "timer.laundry", show_state: "0" }]).totals.tier3).toBe(1);
    expect(audit([{ type: "custom:button-card", entity: "timer.laundry", show_state: false }]).totals.tier3).toBe(0);
    expect(audit([{ type: "custom:button-card", entity: "timer.laundry", show_state: 0 }]).totals.tier3).toBe(0);
    expect(audit([{ type: "custom:button-card", entity: "timer.laundry", show_state: true, state_display: "Running" }]).totals.tier3).toBe(0);
    expect(audit([{ type: "custom:button-card", entity: "light.timer", show_state: true }]).totals.tier3).toBe(0);
  });

  it("merges the dashboard's button_card_templates before it checks", () => {
    const templates = { button_card_templates: { base: { styles: { card: [{ filter: "blur(2px)" }] } }, ok: { color_type: "card" } } };
    expect(audit([{ type: "custom:button-card", template: "ok" }], templates).totals.tier3).toBe(0);
    expect(audit([{ type: "custom:button-card", template: "base" }], templates).triggers[0].reasons.join()).toMatch(/filter/);
    const missing = audit([{ type: "custom:button-card", template: "missing" }], templates).triggers[0].reasons.join();
    expect(missing).toMatch(/button_card_templates/);
    expect(missing).not.toMatch(/button_card_templates_url/);
    for (const url of ["/local/templates.yaml", ["/local/a.yaml", "/local/b.yaml"]]) {
      const ext = { ...templates, button_card_templates_url: url };
      expect(audit([{ type: "custom:button-card", template: "ok" }], ext).totals.tier3).toBe(0);
      expect(audit([{ type: "custom:button-card", entity: "light.a" }], ext).totals.tier3).toBe(0);
      expect(audit([{ type: "custom:button-card", template: "from_url" }], ext).triggers[0].reasons.join()).toMatch(/button_card_templates_url/);
      const element = { type: "custom:button-card", template: "from_url", style: { left: "50%", top: "50%", width: "20%" } };
      for (const el of [element, { type: "conditional", conditions: [], elements: [element] }]) {
        expect(audit([{ type: "picture-elements", image: "/local/plan.png", elements: [el] }], ext).triggers[0].reasons.join())
          .toMatch(/: a `custom:button-card` on a picture-elements card \(change this and Vitro draws it: .*button_card_templates_url/);
      }
    }
    for (const emptyUrl of ["", [], [""]]) {
      const r = audit([{ type: "custom:button-card", template: "missing" }], { button_card_templates_url: emptyUrl }).triggers[0].reasons.join();
      expect(r).not.toMatch(/button_card_templates_url/);
    }
  });

  it("sends cards in custom_fields, HTML and styles it doesn't draw to an island", () => {
    expect(audit([{ type: "custom:button-card", custom_fields: { a: { card: { type: "tile" } } } }]).totals.tier3).toBe(1);
    expect(audit([{ type: "custom:button-card", name: "<b>x</b>" }]).totals.tier3).toBe(1);
    expect(audit([{ type: "custom:button-card", custom_fields: { a: "22°" } }]).totals.tier3).toBe(0);
    expect(audit([{ type: "custom:button-card", styles: { card: [{ border: "1px dashed red" }] } }]).totals.tier3).toBe(1);
    // A value the browser drops (a stray `;`) is dropped natively too.
    expect(audit([{ type: "custom:button-card", styles: { card: [{ padding: "0;" }] } }]).totals.tier3).toBe(0);
    // A quoted slash-star is text: it doesn't hide the dashed border after it.
    expect(audit([{ type: "custom:button-card", styles: { card: [{ border: "'/*' 1px dashed red '*/'" }] } }]).totals.tier3).toBe(1);
    // #5605 / #5592: unsupported flex properties, negative dimensions, max-*: auto, and unsupported fit-content route to island; valid height: fit-content and negative insets stay native.
    expect(audit([{ type: "custom:button-card", styles: { icon: [{ "flex-shrink": "0" }] } }]).totals.tier3).toBe(1);
    expect(audit([{ type: "custom:button-card", styles: { name: [{ height: "fit-content" }, { top: "-8px" }] } }]).totals.tier3).toBe(0);
    for (const style of [
      { width: "-20px" }, { height: "-10px" }, { "min-height": "-5px" }, { "max-height": "-5px" },
      { "max-width": "auto" }, { "max-height": "auto" }, { "min-height": "fit-content" }, { top: "fit-content" },
    ]) {
      expect(audit([{ type: "custom:button-card", styles: { name: [style] } }]).totals.tier3, JSON.stringify(style)).toBe(1);
    }
    // #5592: button-card spreads styles.tooltip and styles.spinner even without tooltip:/spinner:, throwing on non-lists.
    for (const card of [
      { type: "custom:button-card", styles: { tooltip: { color: "red" } } },
      { type: "custom:button-card", styles: { spinner: { color: "red" } } },
      { type: "custom:button-card", styles: { tooltip: 3 } },
      { type: "custom:button-card", state: [{ value: "on", styles: { spinner: { color: "red" } } }] },
    ]) {
      const r = audit([card]);
      expect(r.totals.tier3, JSON.stringify(card)).toBe(1);
      expect(r.triggers[0].reasons.join(" "), JSON.stringify(card)).toContain("button-card itself shows an error for this");
    }
    for (const card of [
      { type: "custom:button-card", styles: { tooltip: [{ color: "red" }] } },
      { type: "custom:button-card", styles: { spinner: [{ color: "red" }] } },
      { type: "custom:button-card", styles: { tooltip: "color: red" } },
      { type: "custom:button-card", styles: { spinner: false } },
    ]) {
      expect(audit([card]).totals.tier3, JSON.stringify(card)).toBe(0);
    }
  });

  it("sends a shortcut whose default only HA's frontend knows, and an iframe of HA's own pages, to HA's frontend", () => {
    const frontend = (card: Record<string, unknown>) => {
      const r = audit([card]);
      return r.triggers.length === 1 && r.triggers[0].reasons.join().startsWith("Home Assistant's frontend draws this view:");
    };
    // WebFallback.shortcutReason: a dashboard or view path is named by that page, an action by the service.
    expect(frontend({ type: "shortcut", tap_action: { action: "navigate", navigation_path: "/lovelace/kitchen" } })).toBe(true);
    expect(frontend({ type: "shortcut", label: "Kitchen", tap_action: { action: "navigate", navigation_path: "/lovelace/kitchen" } })).toBe(true);
    expect(frontend({ type: "shortcut", tap_action: { action: "perform-action", perform_action: "light.turn_on" } })).toBe(true);
    for (const key of ["tap_action", "hold_action", "double_tap_action"]) {
      expect(frontend({ type: "shortcut", [key]: { action: "assist" } })).toBe(false);
      expect(frontend({ type: "entities", entities: [{ type: "button", name: "Ask", [key]: { action: "assist" } }] })).toBe(false);
    }
    // Both given, or a default Vitro knows (an area, a settings page, a URL, none): native.
    expect(audit([{ type: "shortcut", label: "Kitchen", icon: "mdi:fridge", tap_action: { action: "navigate", navigation_path: "/lovelace/kitchen" } }]).totals.tier3).toBe(0);
    expect(audit([{ type: "shortcut", tap_action: { action: "navigate", navigation_path: "/config/areas/area/kitchen" } }]).totals.tier3).toBe(0);
    expect(audit([{ type: "shortcut", tap_action: { action: "navigate", navigation_path: "/config/automation" } }]).totals.tier3).toBe(0);
    expect(audit([{ type: "shortcut", tap_action: { action: "url", url_path: "https://example.com" } }]).totals.tier3).toBe(0);
    expect(audit([{ type: "shortcut" }]).totals.tier3).toBe(0);
    // WebFallback.sameOriginIframe: HA's own page refuses a frame on the island's origin.
    expect(frontend({ type: "iframe", url: "/history" })).toBe(true);
    expect(audit([{ type: "iframe", url: "https://example.com/" }]).triggers[0].reasons.join()).toMatch(/browser view of its own/);
  });

  it("routes the other fast paths", () => {
    expect(audit([{ type: "entity-button", entity: "light.a" }]).totals).toEqual({ tier1: 1, tier2: 0, tier3: 0 });
    // A type Home Assistant has no card for is its error card, a built-in one.
    expect(audit([{ type: "divider" }]).totals).toEqual({ tier1: 1, tier2: 0, tier3: 0 });
    expect(audit([{ type: "custom:mushroom-empty-card" }, { type: "custom:weather-card", entity: "weather.home" }]).totals.tier2).toBe(2);
    expect(audit([{ type: "custom:weather-card" }]).totals.tier3).toBe(1);
    const swipe = (parameters: unknown, cards: unknown[]) => audit([{ type: "custom:swipe-card", parameters, cards }]).totals;
    expect(swipe({ pagination: { type: "bullets" }, loop: true }, [{ type: "custom:button-card" }])).toEqual({ tier1: 0, tier2: 1, tier3: 0 });
    expect(swipe({ effect: "cube" }, [{ type: "custom:button-card" }]).tier3).toBe(1);
    expect(swipe({ pagination: { type: "progressbar" } }, [{ type: "custom:button-card" }]).tier3).toBe(1);
    expect(swipe({ slidesPerView: 0 }, [{ type: "custom:button-card" }]).tier3).toBe(1);
    const web = (parameters: unknown) => swipe(parameters, [{ type: "custom:button-card" }]).tier3;
    for (const spaceBetween of [10, "10%", " 2.5% "]) expect(web({ spaceBetween }), String(spaceBetween)).toBe(0);
    for (const spaceBetween of ["10", "10px", "%"]) expect(web({ spaceBetween }), spaceBetween).toBe(1);
    expect(web({ autoplay: { delay: "2000", enabled: false, disableOnInteraction: false, reverseDirection: true, stopOnLastSlide: true, waitForTransition: false } })).toBe(0);
    expect(web({ autoplay: { pauseOnMouseEnter: true } })).toBe(1);
    expect(web({ pagination: { hideOnClick: true } })).toBe(1);
    expect(web({ pagination: { hideOnClick: false } })).toBe(0);
    // A built-in card anywhere inside keeps it native: the island can't draw built-in cards.
    expect(swipe({ effect: "cube" }, [{ type: "tile" }])).toEqual({ tier1: 1, tier2: 0, tier3: 0 });
    expect(swipe({ effect: "cube" }, [{ type: "custom:swipe-card", cards: [{ type: "tile" }] }]).tier3).toBe(0);
  });
});

describe("auditDashboard with JSON", () => {
  it("passes a dashboard of native cards", () => {
    const r = auditDashboard(
      JSON.stringify({
        views: [{ title: "Home", cards: [{ type: "tile", entity: "light.a" }, { type: "custom:mushroom-chips-card" }] }],
      }),
    );
    expect(r.ok).toBe(true);
    expect(r.isFullyNative).toBe(true);
    expect(r.totals).toEqual({ tier1: 1, tier2: 1, tier3: 0 });
    expect(r.views[0]).toMatchObject({ name: "Home", type: "masonry", native: true });
  });

  it("counts only Webpage cards that open a page, including those generated by Auto-Entities", () => {
    for (const url of [undefined, null, "", "https://example.com/"]) {
      const frame = { type: "iframe", url };
      const generated = {
        type: "custom:auto-entities", card_param: "cards", card: { type: "grid" },
        filter: { include: [{ domain: "light", options: frame }] },
      };
      for (const card of [frame, generated]) {
        const r = auditDashboard(JSON.stringify({ views: [{ cards: [card] }] }));
        expect(r.totals.tier3, JSON.stringify(card)).toBe(url == null ? 0 : 1);
        if (url === "") expect(r.triggers[0].reasons[0]).toMatch(/^Home Assistant's frontend/);
        if (url) expect(r.triggers[0].reasons[0]).toMatch(/browser view of its own/);
      }
    }
  });

  it("counts an iframe card as a GeckoView page: its view stays native, but the frame is a browser page", () => {
    const r = auditDashboard(JSON.stringify({ views: [{ path: "a", cards: [{ type: "iframe", url: "https://example.com/" }] }] }));
    expect(r.isFullyNative).toBe(false);
    expect(r.totals.tier3).toBe(1);
    expect(r.triggers[0].reasons).toEqual(["its page runs in a browser view of its own (the view stays native)"]);
  });

  it("flags unknown cards with their path and reason, and reads a card with no type as entities, as the engine does", () => {
    const r = auditDashboard(
      JSON.stringify({ views: [{ path: "a", sections: [{ cards: [{ type: "tile" }, { type: "custom:apexcharts-card" }, { type: "map" }, {}] }] }] }),
    );
    expect(r.isFullyNative).toBe(false);
    expect(r.totals).toEqual({ tier1: 2, tier2: 0, tier3: 2 });
    expect(r.triggers).toEqual([
      { view: "a", path: "a/section[0]/card[1]", type: "custom:apexcharts-card", reasons: ["`custom:apexcharts-card` is a custom card with no native renderer"] },
      { view: "a", path: "a/section[0]/card[2]", type: "map", reasons: ["Home Assistant's frontend draws this view: the built-in `map` card"] },
    ]);
    expect(r.warnings).toEqual(["a/section[0]/card[3]: no `type`, so Vitro draws it as an entities card"]);
  });

  it("does not give a dashboard with no usable views a native score", () => {
    for (const views of [[], [null], ["oops", false]]) {
      expect(auditDashboard(JSON.stringify({ views }))).toMatchObject({ ok: false, isFullyNative: false });
    }
    expect(auditDashboard(JSON.stringify({ views: [null, { title: "Empty" }] })).views).toHaveLength(1);
  });

  it("reads the lovelace/config websocket response and storage files", () => {
    const views = [{ cards: [{ type: "gauge" }] }];
    expect(auditDashboard(JSON.stringify({ id: 3, type: "result", success: true, result: { views } })).totals.tier1).toBe(1);
    expect(auditDashboard(JSON.stringify({ data: { config: { views } } })).totals.tier1).toBe(1);
    expect(auditDashboard(JSON.stringify({ config: { views } })).totals.tier1).toBe(1);
  });

  it("recurses into containers and a conditional's single card", () => {
    const r = auditDashboard(
      JSON.stringify({
        views: [
          {
            cards: [
              {
                type: "vertical-stack",
                cards: [
                  { type: "horizontal-stack", cards: [{ type: "light" }, { type: "custom:x" }] },
                  { type: "conditional", card: { type: "custom:mushroom-entity-card", entity: "light.a" } },
                ],
              },
            ],
          },
        ],
      }),
    );
    expect(r.totals).toEqual({ tier1: 1, tier2: 1, tier3: 1 });
    expect(r.triggers[0].path).toBe("view_0/card[0].vertical-stack[0].horizontal-stack[1]");
  });

  it("rejects input that isn't a dashboard", () => {
    expect(auditDashboard("").ok).toBe(false);
    expect(auditDashboard("[1, 2]").error).toMatch(/views/);
    expect(auditDashboard('{"title": "x"}').error).toMatch(/views/);
    expect(auditDashboard("strategy:\n  type: original-states").error).toMatch(/auto-generated/);
    // A dashboard-level strategy takes precedence even when `views` is also present, as HA and the engine ignore `views`.
    const withViews = auditDashboard(JSON.stringify({ strategy: { type: "original-states" }, views: [{ cards: [{ type: "tile", entity: "light.a" }] }] }));
    expect(withViews.ok).toBe(false);
    expect(withViews.error).toMatch(/auto-generated/);
  });
});

describe("auditDashboard with YAML", () => {
  const yaml = `
# a raw configuration editor paste
title: Home # trailing comment
views:
  - title: Living room
    path: living   # the tab's URL
    type: sections
    sections:
      - type: grid
        cards:
          - type: heading
            heading: "Lights: main"
          - type: grid
            columns: 2
            cards:
              - type: tile
                entity: light.lamp
                features:
                  - type: light-brightness
                  - type: light-effect-list
              - type: conditional
                conditions:
                  - condition: state
                    entity: input_boolean.guests
                    state: "on"
                card:
                  type: markdown
                  content: |
                    # Not a comment inside a block
                    Guests are here.
  - title: Wall
    path: wall
    panel: true
    cards:
      - type: custom:apexcharts-card
        entity: light.lamp
        card_mod:
          style: |
            ha-card::before { content: ""; }
      - {type: tile, entity: light.b}
      - type: 'custom:mushroom-light-card'
`;

  it("audits sections, nested grids, conditionals, and a panel view with a custom card", () => {
    const r = auditDashboard(yaml);
    expect(r.ok).toBe(true);
    // A panel view builds only its first card, as the engine does.
    expect(r.views.map((v) => [v.name, v.type, v.tier1, v.tier2, v.tier3])).toEqual([
      ["living", "sections", 2, 0, 1],
      ["wall", "panel", 0, 0, 1],
    ]);
    expect(r.totals).toEqual({ tier1: 2, tier2: 0, tier3: 2 });
    expect(r.isFullyNative).toBe(false);
    expect(r.triggers).toMatchObject([
      { view: "living", path: "living/section[0]/card[1].grid[0]", type: "tile" },
      { view: "wall", path: "wall/card[0]", type: "custom:apexcharts-card" },
    ]);
  });

  it("sends a built-in card with a feature Vitro doesn't draw to HA's frontend, and notes the cards a panel view skips", () => {
    const r = auditDashboard(yaml);
    expect(r.triggers[0].reasons).toEqual([
      "Home Assistant's frontend draws this view: `tile` `features[1].type: light-effect-list` isn't drawn natively: a tile feature Vitro doesn't draw as HA does",
    ]);
    expect(r.warnings).toEqual(["wall: a panel view shows only its first card, so the other 2 aren't checked"]);
  });

  it("doesn't warn about plain card_mod styles or supported features", () => {
    const r = auditDashboard(
      "views:\n  - cards:\n      - type: tile\n        features: [{type: light-brightness}]\n        card_mod:\n          style: |\n            ha-card { opacity: .5; }\n",
    );
    expect(r.warnings).toEqual([]);
    expect(r.isFullyNative).toBe(true);
  });

  it("honors a stack host class and ignores its absent ha-card", () => {
    const style = ":host(.hero) { padding: 4px } :host(.hero)>ha-card { opacity: .2 }";
    const card = { type: "vertical-stack", cards: [], card_mod: { class: "hero", style } };
    const warnings = () => auditDashboard(JSON.stringify({ views: [{ cards: [card] }] })).warnings;
    expect(warnings()).toEqual([]);
    card.card_mod.style = ":host(.hero) { display: block; background: red; border: 1px solid blue }";
    expect(warnings()).toEqual([]);
    card.card_mod.style = ":host(.hero) { box-shadow: 0 1px 2px red }";
    expect(warnings().join()).toContain("box-shadow");
  });

  it("checks the geometry of the matching placement rule with highest specificity", () => {
    const style = ":host(.hero) ha-card { position: fixed; top: 10px; bottom: 10px } :host { position: static }";
    const check = (name: string) => auditDashboard(JSON.stringify({
      views: [{ cards: [{ type: "custom:button-card", card_mod: { class: name, style } }] }],
    })).triggers;
    expect(check("hero")[0]?.reasons.join()).toContain("stretch it between them");
    expect(check("plain")).toEqual([]);
  });

  it("recognizes a card-mod class on the host and keeps descendant checks", () => {
    const check = (selector: string) => auditDashboard(JSON.stringify({
      views: [{ cards: [{ type: "tile", card_mod: { class: ["hero", "warn"], style: selector + " { opacity: 0.5; }" } }] }],
    }));
    expect(check(":host(.hero.warn) ha-card").warnings).toEqual([]);
    expect(check(":host(.hero)>ha-card").warnings).toEqual([]);
    expect(check("ha-card.hero[foo]").warnings.join()).toContain("compound");
    expect(check("ha-card.active").warnings.join()).toContain("state or layout");
    expect(check(":host(.hero.warn) ha-card .label").warnings).not.toEqual([]);
  });

  it("keeps a card_mod that names Home Assistant's own variables", () => {
    // The same styles as CompatCheckerTest and test_audit_vitro_dashboard.py (#3984).
    for (const style of [
      "ha-card { --ha-tile-info-primary-font-size: var(--ha-font-size-l); }",
      "ha-card { --ha-heading-card-title-font-size: var(--ha-font-size-xl); }",
      "ha-card { padding: var(--ha-space-4); border-radius: var(--ha-border-radius-pill, 9px); }",
      "ha-card { --grid-card-gap: var(--stack-card-gap); --stack-card-gap: var(--grid-card-gap); }",
    ]) {
      for (const type of ["tile", "heading", "entities"]) {
        const report = auditDashboard(JSON.stringify({ views: [{ cards: [{ type, ...(type === "entities" ? { entities: ["light.a"] } : type === "tile" ? { entity: "light.a" } : { heading: "A" }), card_mod: { style } }] }] }));
        expect(report.triggers, `${type}: ${style}`).toEqual([]);
        // Only the card that reads a variable goes without the note about it.
        const reader = style.includes("--ha-tile-info-") ? "tile" : style.includes("--ha-heading-card-") ? "heading" : type;
        expect(report.warnings.length, `${type}: ${style}`).toBe(type === reader ? 0 : 1);
      }
    }
  });

  it("reads a card_mod style map's own entry as native, and warns on the rest", () => {
    const own = auditDashboard("views:\n  - cards:\n      - type: tile\n        card_mod:\n          style:\n            .: |\n              ha-card { opacity: .5; }\n");
    expect(own.warnings).toHaveLength(0);
    const deep = auditDashboard("views:\n  - cards:\n      - type: tile\n        card_mod:\n          style:\n            ha-tile-icon$: |\n              .icon { color: red; }\n");
    expect(deep.warnings).toHaveLength(1);
    const pseudo = auditDashboard("views:\n  - cards:\n      - type: tile\n        card_mod:\n          style:\n            .: |\n              ha-card::before { content: 'x'; }\n");
    expect(pseudo.warnings).toHaveLength(1);
    // The single-colon form is a pseudo-element too.
    const legacy = auditDashboard("views:\n  - cards:\n      - type: tile\n        card_mod:\n          style:\n            .: |\n              ha-card:before { content: 'x'; }\n");
    expect(legacy.warnings).toHaveLength(1);
    // A root key counts only on its own card type: ha-markdown$ on a tile isn't read.
    const wrongRoot = auditDashboard("views:\n  - cards:\n      - type: tile\n        card_mod:\n          style:\n            ha-markdown$: |\n              p { color: red; }\n");
    expect(wrongRoot.warnings).toHaveLength(1);
    const rightRoot = auditDashboard("views:\n  - cards:\n      - type: markdown\n        content: x\n        card_mod:\n          style:\n            ha-markdown$: |\n              p { color: red; }\n");
    expect(rightRoot.warnings).toHaveLength(0);
    // The card's own entry reaching inside the card (its header) isn't applied natively: still a warning.
    const inside = auditDashboard("views:\n  - cards:\n      - type: entities\n        entities: [light.a]\n        card_mod:\n          style:\n            .: |\n              ha-card .card-header { color: red; }\n");
    expect(inside.warnings).toHaveLength(1);
    const hover = auditDashboard("views:\n  - cards:\n      - type: tile\n        card_mod:\n          style:\n            .: |\n              ha-card:hover { opacity: .5; }\n");
    expect(hover.warnings).toHaveLength(0);
    // A root compound is the card itself; a descendant of one isn't.
    const style = (css: string) => auditDashboard(`views:\n  - cards:\n      - type: tile\n        card_mod:\n          style: |\n            ${css}\n`);
    expect(style("ha-card.compact { opacity: .5; }").warnings).toHaveLength(0);
    expect(style("ha-card[data-x] { opacity: .5; }").warnings).toHaveLength(0);
    expect(style("ha-card.compact .card-header { color: red; }").warnings).toHaveLength(1);
    // Jinja inside a declaration isn't read as a selector.
    expect(style("ha-card { opacity: {{ 0.5 }}; }").warnings).toHaveLength(0);
    // A structural pseudo-class isn't applied natively; an interaction state is fine.
    const map = (css: string) => auditDashboard(`views:\n  - cards:\n      - type: tile\n        card_mod:\n          style:\n            .: |\n              ${css}\n`);
    expect(map("ha-card:nth-child(1) { opacity: .5; }").warnings).toHaveLength(1);
    expect(map("ha-card.compact:focus-visible { opacity: .5; }").warnings).toHaveLength(0);
    // A media query Vitro reads is; another conditional at-rule isn't, even around the card's own rule.
    expect(map("@media (min-width: 1px) { ha-card { opacity: .5; } }").warnings).toHaveLength(0);
    expect(map("@media (width >= 600px) { ha-card { opacity: .5; } }").warnings).toHaveLength(0);
    expect(map("@media (400px <= width <= 800px) { ha-card { opacity: .5; } }").warnings).toHaveLength(0);
    expect(map("@media (max-width: 40em) { ha-card { opacity: .5; } }").warnings).toHaveLength(0);
    expect(map("@media (hover: none) { ha-card { opacity: .5; } }").warnings).toHaveLength(0);
    expect(map("@media (prefers-color-scheme: dark) { ha-card { opacity: .5; } }").warnings).toHaveLength(0);
    expect(map("@media (prefers-contrast: more) { ha-card { opacity: .5; } }").warnings).toHaveLength(1);
    expect(map("@media (400px < width > 200px) { ha-card { opacity: .5; } }").warnings).toHaveLength(1);
    expect(style("@supports (display: grid) { ha-card { opacity: .5; } }").warnings).toHaveLength(1);
    // An @ inside a quoted attribute value isn't an at-rule, in the engine's scan (CardCompat.topLevelAtRules) either.
    expect(map('ha-card[data-label="@media"] { opacity: .5; }').warnings).toHaveLength(0);
  });

  it("refuses a key: value pair inside a flow list instead of reading it as text", () => {
    const r = auditDashboard("views:\n  - cards: [type: custom:apexcharts-card]\n");
    expect(r.ok).toBe(false);
    expect(r.error).toMatch(/key: value pair/);
    // A quoted string with a colon stays a string; a map in braces is read.
    expect(auditDashboard('views:\n  - cards: [{type: "custom:apexcharts-card"}]\n').triggers).toHaveLength(1);
  });

  it("reads the sample, which has one custom card on purpose", () => {
    const r = auditDashboard(SAMPLE_DASHBOARD);
    expect(r.ok).toBe(true);
    expect(r.totals).toEqual({ tier1: 3, tier2: 1, tier3: 1 });
    expect(r.triggers).toHaveLength(1);
    expect(r.warnings).toEqual([]);
  });

  it("reports a YAML mistake with its line", () => {
    const r = auditDashboard("views:\n  - cards:\n\t- type: tile\n");
    expect(r.ok).toBe(false);
    expect(r.error).toMatch(/line 3/);
  });
});

describe("parseYaml", () => {
  it("reads scalars", () => {
    expect(parseYaml("a: 1\nb: -2.5\nc: true\nd: ~\ne: null\nf: 'it''s'\ng: \"a\\nb\"\nh: 12:30\ni: light.kitchen\nj:\n")).toEqual({
      a: 1,
      b: -2.5,
      c: true,
      d: null,
      e: null,
      f: "it's",
      g: "a\nb",
      h: "12:30",
      i: "light.kitchen",
      j: null,
    });
  });

  it("reads lists at the key's own indent, nested lists, and dash-only items", () => {
    expect(parseYaml("a:\n- 1\n- 2\nb:\n  -\n    x: 1\n  - - 3\n    - 4\n")).toEqual({ a: [1, 2], b: [{ x: 1 }, [3, 4]] });
  });

  it("reads maps inside list items with sibling keys", () => {
    expect(parseYaml("- a: 1\n  b:\n    c: 2\n- a: 3\n")).toEqual([{ a: 1, b: { c: 2 } }, { a: 3 }]);
  });

  it("reads flow collections, also across lines", () => {
    expect(parseYaml("a: [1, 'two', {b: 3}]\nc: {d: [x, y], e: }\nf: [\n  1,\n  2\n]\n")).toEqual({
      a: [1, "two", { b: 3 }],
      c: { d: ["x", "y"], e: null },
      f: [1, 2],
    });
  });

  it("reads block scalars with chomping", () => {
    expect(parseYaml("a: |\n  one\n  two\n\nb: |-\n  x\nc: >\n  folded\n  text\n\n  para\nd: end\n")).toEqual({
      a: "one\ntwo\n",
      b: "x",
      c: "folded text\npara\n",
      d: "end",
    });
  });

  it("preserves relative indentation and the actual line breaks at the end of a block", () => {
    expect(parseYaml("a: |2\n    x\n")).toEqual({ a: "  x\n" });
    expect(parseYaml("- a: |+2\n      x\n\n")).toEqual([{ a: "  x\n\n" }]);
    expect(parseYaml("a: |+\n  x\n")).toEqual({ a: "x\n" });
    expect(parseYaml("a: |+\n  x")).toEqual({ a: "x" });
    expect(parseYaml("a: >+\n\n")).toEqual({ a: "\n" });
    expect(parseYaml("a: |2-\n    x\n  y\nb: z\n")).toEqual({ a: "  x\ny", b: "z" });
    expect(() => parseYaml("a: |0\n  x\n")).toThrow();
  });

  it("keeps # inside quotes and URLs, and strips real comments", () => {
    expect(parseYaml("a: 'x # y'\nb: http://h/#frag\nc: v # gone\nd: \"q\" # gone\n")).toEqual({
      a: "x # y",
      b: "http://h/#frag",
      c: "v",
      d: "q",
    });
  });

  it("folds a plain scalar that continues on the next line, and quoted keys", () => {
    expect(parseYaml('"my key": a\nb: one\n  two\n')).toEqual({ "my key": "a", b: "one two" });
  });

  it("supports anchors, aliases and merge keys", () => {
    expect(parseYaml("base: &b\n  x: 1\n  y: 2\nuse:\n  <<: *b\n  y: 3\n")).toEqual({ base: { x: 1, y: 2 }, use: { x: 1, y: 3 } });
  });

  it("refuses an alias inside a flow collection rather than reading it as text", () => {
    expect(() => parseYaml("base: &b\n  type: custom:button-card\nviews:\n  - cards: [*b]\n")).toThrow(/alias \*b/);
    expect(() => parseYaml("k: &k type\nviews:\n  - cards: [{*k : custom:button-card}]\n")).toThrow(/alias \*k/);
    expect(() => parseYaml("k: &k type\nviews:\n  - cards: [*k : custom:button-card]\n")).toThrow(/alias \*k/);
    expect(() => parseYaml("k: &k custom:button-card\nviews:\n  - cards: [type: *k]\n")).toThrow(/alias/);
  });

    it("reads only the first document and ignores a leading marker", () => {
    expect(parseYaml("---\na: 1\n---\nb: 2\n")).toEqual({ a: 1 });
  });

  it("handles Windows line endings", () => {
    expect(parseYaml("a:\r\n  - 1\r\n  - 2\r\n")).toEqual({ a: [1, 2] });
  });

  it("refuses tabs and stray indentation", () => {
    expect(() => parseYaml("a:\n\t- 1\n")).toThrow(/tabs/);
    expect(() => parseYaml("a: 1\n  b: 2\n")).toThrow(/YAML line 2/);
  });
});

describe("a dashboard with template code in it", () => {
  // the audit script reads the same cases (test_audit_vitro_dashboard.py)
  interface Case { what: string; yaml: string; unchecked?: string[] }
  const { cases, fill, fail }: {
    cases: (Case & { template?: number; error?: boolean })[];
    fill: (Case & { filled: string; native?: boolean })[];
    fail: (Case & { line?: number; missing?: string[]; slow?: boolean })[];
  } = JSON.parse(readFileSync(join(import.meta.dirname, "vitroTemplateCases.json"), "utf8"));
  const whats = (r: VitroAuditResult) => r.unchecked.map((u) => u.what);

  it.each(cases)("$what", ({ yaml, template, error, unchecked = [] }) => {
    const r = auditDashboard(yaml);
    // only a template is ever filled in: everything else is read as it's written
    expect(isTemplate(yaml)).toBe(!!template);
    expect(r.templateLine).toBe(template);
    if (template) expect(r.error).toBe(templateError(template));
    else if (error) expect(r.error).toMatch(/^YAML line/);
    else {
      expect(r.ok, r.error).toBe(true);
      expect(whats(r)).toEqual(unchecked);
      expect(r.isFullyNative).toBe(unchecked.length === 0);
      expect(r.views.some((v) => v.native)).toBe(unchecked.length === 0);
      expect(r.warnings).toEqual([]);
    }
  });

  it("leaves a text alone that only looks like a tag, also beside a real one", () => {
    const quoted = (content: string) => auditDashboard(`views:\n  - cards:\n      - {type: markdown, content: ${content}}\n`);
    expect(whats(quoted('"!important: close the porch"'))).toEqual([]);
    expect(whats(quoted("!secret porch"))).toEqual(["!secret porch"]);
    const r = auditDashboard('views:\n  - title: A\n    cards:\n      - type: markdown\n        content: "!important: close the porch"\n      - "!important"\n  - title: B\n    cards:\n      - !include porch.yaml\n');
    expect(r.views.map((v) => [v.name, v.native, v.unchecked])).toEqual([["A", true, false], ["B", false, true]]);
    expect(r.warnings).toEqual(["A/card[1]: not a card (expected a map with a type), skipped"]);
  });

  it("gives a tag in a list over several lines its own line", () => {
    const r = auditDashboard('views:\n  - cards: [\n      {type: markdown, content: "one\n        two"},  # a note\n\n      !include porch.yaml,\n      {type:\n        tile, entity: light.porch}]\n');
    expect(r.unchecked).toEqual([{ what: "!include porch.yaml", line: 6 }]);
    expect(r.totals.tier1).toBe(2);
    expect(parseYaml("a: [one\n  two, 'three\n  four', {b:\n  5}]\n")).toEqual({ a: ["one two", "three four", { b: 5 }] });
  });

  // `filled` is jinja2's own text. MiniJinja differs from it in two ways that can't change a verdict: `loop.last`,
  // `loop.length` and `loop.revindex` over the letters of a string (it doesn't count them first), and `tojson` keeps a
  // map's order where jinja2 sorts its keys.
  it.each(fill)("filled in like jinja2: $what", ({ yaml, filled, native, unchecked = [] }) => {
    expect(isTemplate(yaml)).toBe(true);
    const text = renderTemplate(yaml, new Environment());
    expect(text).toMatchObject({ ok: true, text: filled });
    const r = auditTemplate(yaml, text);
    expect(r.ok, r.error).toBe(true);
    expect(r.filled).toBe(true);
    expect(whats(r).sort()).toEqual([...unchecked].sort());
    expect(r.isFullyNative).toBe(!!native && unchecked.length === 0);
    if (native === false) expect(r.totals.tier3).toBe(1);
  });

  it.each(fail)("can't be filled in: $what", ({ yaml, line, missing = [], slow }) => {
    const filled = renderTemplate(yaml, new Environment());
    expect(filled).toMatchObject(slow ? { ok: false, reason: "slow" } : { ok: false, reason: "error", line, missing });
    const r = auditTemplate(yaml, filled);
    expect(r.ok).toBe(false);
    expect(r.templateLine).toBe(line ?? 1);
  });

  it("says which line it can't fill in where jinja2 could", () => {
    for (const code of ["{% macro m() %}{{ varargs | length }}{% endmacro %}{{ m(1) }}", "{{ '%02d' % 3 }}", "{% set l = [] %}{{ l.append(1) }}"]) {
      expect(renderTemplate(`# lovelace_gen\n${code}\n`, new Environment()), code).toMatchObject({ ok: false, reason: "error", line: 2, missing: [], detail: expect.stringMatching(/^[a-z %]+/) });
    }
  });

  it("gives the audit script's export line", () => {
    const literal = python.match(/^EXPORT_COMMAND = \(\n((?: {4}'.*'\n)+)\)/m)![1];
    expect([...literal.matchAll(/'(.*)'/g)].map((m) => m[1]).join("")).toBe(EXPORT_COMMAND);
  });
});

describe("auditDashboard and the cards built from a configuration", () => {
  it("draws Bubble Card's separator, plain buttons and media player, sends the rest to its island, and an unknown layout to the island or HA's frontend by what it holds", () => {
    const r = auditDashboard(
      JSON.stringify({
        views: [{ cards: [
          { type: "custom:bubble-card", card_type: "climate" },
          { type: "custom:bubble-card", card_type: "media-player" },
          { type: "custom:bubble-card", card_type: "separator" },
          { type: "custom:bubble-card" },
          { type: "custom:layout-card", layout_type: "custom:grid-layout", cards: [{ type: "tile", entity: "light.a" }] },
        ] }],
      }),
    );
    // Vitro draws Bubble Card 3.4.3's separator, its switch, state and name buttons and its media player; a climate card goes to the island.
    expect(r.triggers.map((t) => [t.type, t.reasons[0].split(": ")[0]])).toEqual([
      ["custom:bubble-card", "`custom:bubble-card` `card_type"],
    ]);
    // An unknown layout with a built-in card inside sends the view to HA's frontend: the island would draw the tile as
    // a summary.
    const builtIn = auditDashboard(
      JSON.stringify({ views: [{ cards: [{ type: "custom:layout-card", layout_type: "custom:my-layout", cards: [{ type: "tile", entity: "light.a" }] }] }] }),
    );
    expect(builtIn.triggers.map((t) => t.reasons)).toEqual([
      ["Home Assistant's frontend draws this view: `custom:layout-card` `layout_type: custom:my-layout` isn't drawn natively: a layout Vitro doesn't draw"],
    ]);
    const custom = auditDashboard(
      JSON.stringify({ views: [{ cards: [{ type: "custom:layout-card", layout_type: "my-layout", cards: [{ type: "custom:mushroom-entity-card", entity: "light.a" }] }] }] }),
    );
    expect(custom.triggers.map((t) => t.type)).toEqual(["custom:layout-card"]);
    // The island draws the cards inside it, so they aren't listed on their own.
    expect(custom.totals).toEqual({ tier1: 0, tier2: 0, tier3: 1 });
  });

  it("treats a type named like an inherited property as one Home Assistant doesn't know, which both draw as an error card", () => {
    const r = auditDashboard(JSON.stringify({ views: [{ cards: [{ type: "constructor" }, { type: "__proto__" }] }] }));
    expect(r.ok).toBe(true);
    expect(r.totals.tier3).toBe(0);
    expect(r.isFullyNative).toBe(true);
  });

  it("counts a generated card only once when a malformed explicit entry is skipped", () => {
    const audit = auditDashboard(JSON.stringify({ views: [{ cards: [{
      type: "custom:auto-entities", card_param: "cards", card: { type: "grid" },
      entities: [null], filter: { include: [{ domain: "sensor", options: { type: "custom:apexcharts-card" } }] },
    }] }] }));
    expect(audit.triggers.map((t) => t.path)).toEqual(["view_0/card[0].generated"]);
    expect(audit.totals.tier3).toBe(1);
  });

  it("inspects what auto-entities builds: its inner card and explicit card entries", () => {
    const island = auditDashboard(
      JSON.stringify({ views: [{ cards: [{ type: "custom:auto-entities", card: { type: "custom:apexcharts-card" } }] }] }),
    );
    expect(island.isFullyNative).toBe(false);
    const explicit = auditDashboard(
      JSON.stringify({ views: [{ cards: [{
        type: "custom:auto-entities", card_param: "cards", card: { type: "grid" },
        entities: ["light.kitchen", { entity: "light.lamp", type: "custom:apexcharts-card" }],
      }] }] }),
    );
    expect(explicit.triggers.map((t) => t.path)).toEqual(["view_0/card[0].card.entities[1]"]);
    // The default inner card (entities) and plain entries stay native.
    const plain = auditDashboard(
      JSON.stringify({ views: [{ cards: [{ type: "custom:auto-entities", filter: { include: [{ domain: "light" }] } }] }] }),
    );
    expect(plain.isFullyNative).toBe(true);
  });

  it("says an auto-entities view is native if the rows it matches at run time are, as the engine's report does", () => {
    const fixed = auditDashboard(JSON.stringify({ views: [{ cards: [{
      type: "custom:auto-entities", card_param: "cards",
      card: { type: "grid", cards: [{ type: "tile", entity: "light.porch" }, { type: "custom:acme-card" }] },
      filter: { include: [{ domain: "light", options: { type: "tile" } }] },
    }] }] }));
    expect(fixed.triggers.map((t) => t.type)).toEqual(["custom:acme-card"]);
    expect(fixed.warnings.join()).not.toContain(MATCHED_ROWS_NOTE);
    const plain = auditDashboard(
      JSON.stringify({ views: [{ cards: [{ type: "custom:auto-entities", filter: { include: [{ domain: "light" }] } }] }] }),
    );
    expect(plain.warnings).toContain(`view_0/card[0]: ${MATCHED_ROWS_NOTE}`);
    // One wording in the three checkers: the engine's constant (its literals joined) and the audit script's.
    const literals = (src: string, name: string) => {
      const body = src.match(new RegExp(`${name}\\s*=\\s*\\(?([\\s\\S]*?)(?:\\)\\n|\\n\\n|\\n\\s*/\\*\\*)`))?.[1] ?? "";
      return [...body.matchAll(/"((?:[^"\\]|\\.)*)"/g)].map((m) => m[1]).join("");
    };
    const engine = readFileSync(join(repo, "engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/compat/WebFallback.kt"), "utf8");
    expect(literals(engine, "const val MATCHED_ROWS_NOTE")).toBe(MATCHED_ROWS_NOTE);
    expect(literals(python, "MATCHED_ROWS_NOTE")).toBe(MATCHED_ROWS_NOTE);
    expect(literals(python, "GRID_QUERY_NOTE")).toBe(GRID_QUERY_NOTE);
    expect(literals(python, "GRID_GAP_NOTE")).toBe(GRID_GAP_NOTE);
  });

  it("notes a layout-card grid that one of its queries sends to Home Assistant", () => {
    const audit = (view: object) => auditDashboard(JSON.stringify({ views: [view] }));
    const config = (columns: string) => ({
      layout: { "grid-template-columns": "1fr 1fr", "grid-template-areas": '"a b"', mediaquery: { "(max-width: 800px)": { "grid-template-areas": columns } } },
      cards: [{ type: "markdown", content: "Hi", view_layout: { "grid-area": "b" } }],
    });
    const grid = (columns: string) => audit({ type: "custom:grid-layout", ...config(columns) });
    const card = (columns: string) => audit({ cards: [{ type: "vertical-stack", cards: [{ type: "custom:layout-card", layout_type: "grid", ...config(columns) }] }] });
    expect(card('"a a"').triggers).toEqual([]);
    expect(card('"a a"').warnings).toEqual([`view_0/card[0].vertical-stack[0]: ${GRID_QUERY_NOTE}`]);
    expect(card('"b a"').warnings).toEqual([]);
    const generated = (columns: string) => audit({ cards: [{ type: "custom:auto-entities", card_param: "cards", card: { type: "grid" },
      filter: { include: [{ domain: "light", options: { type: "custom:layout-card", layout_type: "grid", ...config(columns) } }] } }] });
    expect(generated('"a a"').triggers).toEqual([]);
    expect(generated('"a a"').warnings).toEqual([`view_0/card[0].generated: ${GRID_QUERY_NOTE}`, `view_0/card[0]: ${MATCHED_ROWS_NOTE}`]);
    expect(generated('"b a"').warnings).toEqual([`view_0/card[0]: ${MATCHED_ROWS_NOTE}`]);
    expect(grid('"a a"').triggers).toEqual([]);
    expect(grid('"a a"').warnings).toContain(`view_0: ${GRID_QUERY_NOTE}`);
    expect(grid('"b a"').warnings.join()).not.toContain(GRID_QUERY_NOTE);
  });

  it("notes a layout-card grid whose gap is a variable", () => {
    const warnings = (layout: object) => auditDashboard(JSON.stringify({ views: [{ type: "custom:grid-layout", layout, cards: [] }] })).warnings;
    expect(warnings({ "grid-gap": "calc(var(--g) * 2)" })).toEqual([`view_0: ${GRID_GAP_NOTE}`]);
    const both = { "grid-row-gap": "4px", "grid-column-gap": "4px" };
    expect(warnings({ "grid-gap": "var(--g)", ...both }), "others go over it").toEqual([]);
    expect(warnings({ ...both, "grid-gap": "var(--g)" })).toEqual([`view_0: ${GRID_GAP_NOTE}`]);
    expect(warnings({ "grid-gap": "var(--g)", "grid-row-gap": "4px" })).toEqual([`view_0: ${GRID_GAP_NOTE}`]);
    expect(warnings({ ...both, mediaquery: { "(max-width: 800px)": { "grid-row-gap": "var(--g)", "grid-gap": "2px" } } })).toEqual([]);
    expect(warnings({ "grid-gap": "8px", mediaquery: { "(max-width: 800px)": { "grid-gap": "var(--g)" } } })).toEqual([`view_0: ${GRID_GAP_NOTE}`]);
    expect(warnings({ "grid-gap": "8px" })).toEqual([]);
  });

  it("says what a native card with an icon of another set is native on, as the engine's report does", () => {
    const view = (card: object) => auditDashboard(JSON.stringify({ views: [{ cards: [card] }] }));
    expect(view({ type: "tile", entity: "light.a", icon: "phu:ceiling" }).warnings).toContain(`view_0/card[0]: ${NAMED_ICON_NOTE}`);
    expect(view({ type: "tile", entity: "light.a", icon: "mdi:lamp" }).warnings).toEqual([]);
    const stack = view({ type: "vertical-stack", cards: [{ type: "entities", entities: [{ entity: "light.a", icon: "tst:b" }] }] });
    expect(stack.warnings).toEqual([expect.stringMatching(/^view_0\/card\[0\]\.vertical-stack\[0\]: /)]);
    const words = JSON.parse(readFileSync(join(repo, "engines/engine-vitro/src/main/resources/dev/glassworks/i18n/vitro/en.json"), "utf8"));
    expect(words["vitro.note.namedIcon"]).toBe(NAMED_ICON_NOTE);
    expect(python.replace(/"\n\s+"/g, "")).toContain(`NAMED_ICON_NOTE = ("${NAMED_ICON_NOTE}")`);
  });

  it("looks for icons of other sets where the engine draws them", () => {
    const noted = (dashboard: object) =>
      auditDashboard(JSON.stringify(dashboard)).warnings.filter((w) => w.endsWith(NAMED_ICON_NOTE)).map((w) => w.split(":")[0]);
    const tile = { type: "tile", entity: "light.a", icon: "mdi:lamp" };
    const badge = { type: "entity", entity: "light.a", icon: "phu:ard" };
    expect(noted({ views: [{ cards: [{ ...tile, icon: "MDI:lamp" }, { ...tile, icon: "Hass:lamp" }, { ...tile, icon: " PHU:Ard " }] }] })).toEqual(["view_0/card[2]"]);
    expect(noted({ views: [{ cards: [{ ...tile, tap_action: { action: "perform-action", perform_action: "script.a", data: { variables: { icon: "phu:ard" } } } }] }] })).toEqual([]);
    expect(noted({ views: [{ type: "sections", badges: ["light.b", badge] }] })).toEqual(["view_0/badge[1]"]);
    expect(noted({ views: [{ type: "panel", cards: [tile], badges: [badge] }] })).toEqual([]);
    const button = { type: "custom:button-card", entity: "light.a", template: "room" };
    const templates = { button_card_templates: { room: { icon: "phu:ard" } } };
    expect(noted({ ...templates, views: [{ cards: [button, { ...button, icon: "mdi:lamp" }] }] })).toEqual(["view_0/card[0]"]);
    const popUp = { type: "custom:bubble-card", card_type: "pop-up", hash: "#a", icon: "phu:ard", cards: [{ ...tile, icon: "phu:ard" }] };
    expect(noted({ views: [{ cards: [popUp] }] })).toEqual([]);
  });

  it("reports a view with strategy original-states as check-on-panel, ignores its saved cards, and still rejects other strategies and view options", () => {
    const check = auditDashboard(
      JSON.stringify({
        views: [{ title: "Overview", path: "overview", strategy: { type: "original-states" } }],
      }),
    );
    expect(check.ok, check.error).toBe(true);
    expect(check.isFullyNative).toBe(false);
    expect(check.checkOnPanel).toBe(true);
    expect(check.totals.tier3).toBe(0);
    expect(check.views[0].native).toBe(false);
    expect(check.views[0].checkOnPanel).toBe(true);
    expect(check.triggers).toEqual([]);
    expect(check.warnings).toContain(`overview: ${ORIGINAL_STATES_NOTE}`);

    // The engine replaces a saved view's `cards` with the generated ones, so saved cards aren't audited.
    const withSavedCards = auditDashboard(
      JSON.stringify({
        views: [{ path: "overview", strategy: { type: "original-states" }, cards: [{ type: "custom:apexcharts-card" }] }],
      }),
    );
    expect(withSavedCards.ok, withSavedCards.error).toBe(true);
    expect(withSavedCards.isFullyNative).toBe(false);
    expect(withSavedCards.checkOnPanel).toBe(true);
    expect(withSavedCards.totals).toEqual({ tier1: 0, tier2: 0, tier3: 0 });
    expect(withSavedCards.triggers).toEqual([]);

    // Another view with a Tier 3 trigger makes the dashboard fail while keeping the original-states view as check-on-panel.
    const mixed = auditDashboard(
      JSON.stringify({
        views: [
          { path: "overview", strategy: { type: "original-states" } },
          { path: "charts", cards: [{ type: "custom:apexcharts-card" }] },
        ],
      }),
    );
    expect(mixed.isFullyNative).toBe(false);
    expect(mixed.checkOnPanel).toBe(false);
    expect(mixed.totals.tier3).toBe(1);
    expect(mixed.views[0].checkOnPanel).toBe(true);
    expect(mixed.views[0].native).toBe(false);
    expect(mixed.views[1].checkOnPanel).toBe(false);
    expect(mixed.views[1].native).toBe(false);

    // Other unsupported options on an original-states view still send it to HA's frontend.
    const withUnsupported = auditDashboard(
      JSON.stringify({
        views: [{ path: "overview", strategy: { type: "original-states" }, top_margin: true }],
      }),
    );
    expect(withUnsupported.isFullyNative).toBe(false);
    expect(withUnsupported.checkOnPanel).toBe(false);
    expect(withUnsupported.views[0].checkOnPanel).toBe(false);
    expect(withUnsupported.triggers.some((t) => t.reasons.some((r) => /top_margin/.test(r)))).toBe(true);

    // Other view strategies (map, custom, non-object) still open in HA's frontend.
    for (const strategy of [{ type: "map" }, { type: "custom:my-strategy" }, "original-states"]) {
      const other = auditDashboard(JSON.stringify({ views: [{ path: "other", strategy }] }));
      expect(other.isFullyNative).toBe(false);
      expect(other.checkOnPanel).toBe(false);
      expect(other.views[0].checkOnPanel).toBe(false);
      expect(other.triggers.some((t) => t.reasons.some((r) => /strategy/.test(r)))).toBe(true);
    }

    // One wording in both checkers.
    const literals = (src: string, name: string) => {
      const body = src.match(new RegExp(`${name}\\s*=\\s*\\(?([\\s\\S]*?)(?:\\)\\n|\\n\\n|\\n\\s*/\\*\\*)`))?.[1] ?? "";
      return [...body.matchAll(/"((?:[^"\\]|\\.)*)"/g)].map((m) => m[1]).join("");
    };
    expect(literals(python, "ORIGINAL_STATES_NOTE")).toBe(ORIGINAL_STATES_NOTE);
    expect(literals(python, "AUTO_GENERATED_DASHBOARD_ERROR")).toBe(AUTO_GENERATED_DASHBOARD_ERROR);
  });
});

// The cases of the engine's CompatCheckerTest.kt, card by card: the site's checker must route each one as the engine
// does. A built-in card stays native (its reason becomes a note); a custom card goes to an island with the reason.
describe("auditDashboard routes cards as the engine's CompatCheckerTest does", () => {
  const one = (card: object) => auditDashboard(JSON.stringify({ views: [{ path: "v", cards: [card] }] }));
  const style = (css: string, type = "tile", extra: object = {}) => ({ type, entity: "light.a", ...extra, card_mod: { style: css } });
  const native = (card: object) => {
    const r = one(card);
    expect(r.ok, r.error).toBe(true);
    expect(r.triggers, JSON.stringify(r.triggers)).toEqual([]);
    return r.warnings;
  };
  const island = (card: object, part: string) => {
    const r = one(card);
    expect(r.triggers).toHaveLength(1);
    expect(r.triggers[0].reasons.join(" | ")).toContain(part);
  };
  /** The strict rule: a built-in card with something Vitro doesn't draw as HA does sends its view to HA's frontend. */
  const frontend = (card: object, part: string) => {
    const r = one(card);
    expect(r.triggers, JSON.stringify(r.triggers)).toHaveLength(1);
    expect(r.triggers[0].reasons[0].startsWith("Home Assistant's frontend draws this view: ")).toBe(true);
    expect(r.triggers[0].reasons.join(" | ")).toContain(part);
  };
  const noted = (card: object, part: string) => {
    const warnings = native(card);
    expect(warnings.join(" | ")).toContain(part);
    expect(warnings.join(" | ")).toContain("built-in");
  };

  it("keeps the Mirror, tablet and S1 idioms native", () => {
    expect(
      native({
        type: "markdown",
        text_only: true,
        content: "{{ 'Good morning' }}",
        card_mod: {
          style: {
            ".": "ha-card { background: none; border: none; box-shadow: none; transition: opacity 0.8s; }",
            "ha-markdown$": "ha-markdown-element { font-size: 16px; font-weight: 600; letter-spacing: 0.14em; text-transform: uppercase; opacity: 0.65; }",
          },
        },
      }),
    ).toEqual([]);
    native({
      type: "grid",
      cards: [{ type: "markdown", content: "x" }],
      card_mod: { style: ":host { margin: 3px 36px 0; --grid-card-gap: 11.6px; transition: opacity 0.8s; } ha-card { background: none; border: none; box-shadow: none; }" },
    });
    native({
      type: "markdown",
      content: "**21°**",
      card_mod: {
        style: {
          ".": "ha-card { position: fixed; top: 50%; right: 20px; transform: translateY(-50%); width: 108px; background: rgba(255,255,255,0.05); border-radius: 21.8px; --card-text-align: center; } ha-card ha-markdown { padding: 0 } :host ha-card { height: auto }",
          "ha-markdown$": "ha-markdown-element p { margin: 0; line-height: 1.2 }",
        },
      },
    });
    native(
      style(
        "{% if is_state(entity, 'on') %}ha-card { background: linear-gradient(150deg, rgba(251,191,36,0.22), rgba(251,191,36,0.05)); }{% else %}ha-card { background: rgba(255,255,255,0.045); }{% endif %} ha-card { border-radius: 24px; padding: 6px 4px; box-shadow: none; }",
        "custom:mushroom-template-card",
      ),
    );
    native({
      type: "custom:stack-in-card",
      cards: [{ type: "custom:mushroom-template-card", primary: "a" }],
      card_mod: { style: "ha-card { height: 100%; box-sizing: border-box; background: none; border: none; padding: 16px 20px; --vertical-stack-card-gap: 8px; }" },
    });
  });

  it("says that a named theme's other card-mod styles aren't drawn", () => {
    const warnings = (view: object, card: object) => auditDashboard(JSON.stringify({ views: [{ ...view, cards: [{ type: "button", entity: "light.a", ...card }] }] })).warnings.filter((w) => w.includes("card-mod styles from your theme"));
    expect(warnings({}, {})).toEqual([]);
    expect(warnings({}, { theme: "default" })).toEqual([]);
    expect(warnings({}, { theme: "Glass" })).toHaveLength(1);
    expect(warnings({}, { type: "tile", theme: "Glass" }), "a tile takes no theme").toEqual([]);
    expect(warnings({ theme: "Glass" }, {})).toHaveLength(1);
  });

  it("says that a Bubble Card's colors from the theme are for the panel to check", () => {
    const styled = (styles: string) => native({ type: "custom:bubble-card", card_type: "separator", name: "Den", styles });
    expect(styled(".bubble-line { background: VAR(--my-panel) }").join()).toMatch(/colors from your theme: check on the panel$/);
    expect(styled(".bubble-line { background: red }")).toEqual([]);
  });

  it("says which rows of an entities card don't ask for their confirmation", () => {
    const rows = (...entities: unknown[]) => native({ type: "entities", entities });
    const sure = { text: "Sure?" };
    expect(rows(...["script.a", "scene.a", "button.a", "input_button.a", "lock.a"].map((entity) => ({ entity, confirmation: sure })))).toEqual([]);
    const [note, ...more] = rows("sun.sun", { entity: "switch.pump", confirmation: sure });
    expect(note).toMatch(/`entities\[1\]`: Home Assistant doesn't ask for a `confirmation` on this row, so Vitro doesn't either\./);
    expect(more).toEqual([]);
    expect(rows({ type: "conditional", conditions: [], row: { entity: "switch.pump", confirmation: true } }).join()).toContain("`entities[0].row`");
    expect(rows({ type: "button", entity: "scene.a", confirmation: true })).toHaveLength(1);
    expect(rows({ entity: "switch.pump", confirmation: false })).toEqual([]);
    expect(rows({ type: "custom:slider-entity-row", entity: "light.a", confirmation: true })).toHaveLength(1);
    const noted = (type: string) => confirmationNotes(published.nativeOptions, { entities: [{ type, entity: "lock.a", confirmation: true }] });
    for (const type of ["lock-entity", "script-entity", "scene-entity", "button-entity", "input-button-entity", "custom:acme-row"]) expect(noted(type), type).toEqual([]);
  });

  it("notes the known gaps of a native card without sending it to an island", () => {
    expect(
      native({
        type: "custom:mushroom-chips-card",
        chips: [{ type: "conditional", conditions: [], chip: { type: "template", content: "Door" } }],
        card_mod: { style: "ha-card { --chip-background: rgba(255,255,255,0.08); padding: 6px 0 0 8px; }" },
      }).join(" "),
    ).toContain("the chips card doesn't apply its card_mod yet");
    expect(native(style("ha-card { backdrop-filter: blur(12px); }")).join(" ")).toContain("backdrop-filter");
    // What HA drops, benign properties and interaction states aren't notes at all.
    expect(native(style("background: red; ha-card { background: none !important; border-radius: 12px !important }"))).toEqual([]);
    expect(native({ type: "markdown", content: "## Hi", card_mod: { style: { "ha-markdown$": "h2 { font-size: 34px !important }" } } })).toEqual([]);
    expect(native({ type: "clock", no_background: true, card_mod: { style: { "hui-clock-card-digital$": ".time-parts { font-size: 40px !important }" } } })).toEqual([]);
    expect(
      native(
        style(
          "ha-card { cursor: pointer; transition: all 0.3s ease; user-select: none; will-change: opacity; outline: none; animation: none } ha-card:hover { background: rgba(255,255,255,0.1) } ha-card:active { opacity: 0.8 } ha-card::-webkit-scrollbar { display: none }",
        ),
      ),
    ).toEqual([]);
    expect(native(style("ha-card { font-family: Lobster, cursive }"))).toEqual([]);
  });

  // CompatCheckerTest.aVariableIsNotedOnACardThatDoesntReadIt, the same cases.
  it("notes a variable on a card that doesn't read it", () => {
    const cases: [Record<string, unknown>, string, boolean][] = [
      [{"type": "heading", "heading": "Hall"}, "--ha-heading-card-title-font-size: 20px", false],
      [{"type": "heading", "heading": "Hall", "heading_style": "subtitle"}, "--ha-heading-card-title-font-size: 20px", true],
      [{"type": "heading", "heading": "Hall"}, "--ha-heading-card-subtitle-color: red", true],
      [{"type": "heading", "heading": "Hall", "heading_style": "subtitle"}, "--ha-heading-card-subtitle-color: red; --ha-heading-card-subtitle-line-height: 2", false],
      [{"type": "picture-glance", "image": "/local/a.png", "entities": ["light.a"]}, "--ha-picture-card-text-color: red; --ha-picture-icon-button-on-color: red", false],
      [{"type": "picture-entity", "entity": "light.a", "image": "/local/a.png"}, "--ha-picture-card-background-color: red", false],
      [{"type": "picture-entity", "entity": "light.a", "image": "/local/a.png"}, "--ha-picture-icon-button-color: red", true],
      [{"type": "tile", "entity": "light.a"}, "--ha-tile-info-primary-color: red", false],
      [{"type": "button", "entity": "light.a"}, "--ha-tile-info-primary-color: red", true],
      [{"type": "entities", "entities": ["light.a"]}, "--ha-switch-thumb-border-color: red; --ha-slider-thumb-color: red; --ha-card-header-font-family: serif", false],
      [{"type": "tile", "entity": "light.a"}, "--ha-switch-thumb-border-color: red", true],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-header-font-family: serif", true],
      [{"type": "tile", "entity": "light.a"}, "color: red; /* --ha-slider-thumb-color: red; */", false],
      [{"type": "markdown", "title": "A", "content": "x"}, "--ha-card-header-font-family: serif", false],
      [{"type": "vertical-stack", "cards": [{"type": "tile", "entity": "light.a"}]}, "--ha-tile-info-primary-color: red", false],
      [{"type": "custom:stack-in-card", "cards": [{"type": "tile", "entity": "light.a"}]}, "--ha-tile-info-primary-color: red", false],
      [{"type": "entity-filter", "entities": ["light.a"], "state_filter": ["on"]}, "--ha-switch-thumb-border-color: red", false],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-background: #223344; --ha-card-border-radius: 28px; --ha-card-border-width: 0; --ha-card-border-color: red; --ha-card-box-shadow: none", false],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-radius: calc(12px * 2); --ha-card-border-width: 1.5em; --ha-card-background: linear-gradient(red, blue)", false],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-width: 18pt", false],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-width: 4px 4px", false],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-width: 4px calc(2px + 2px)", false],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-width: 4px calc(2px + 4px)", true],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-width: 4px 8px", true],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-width: 4px\t8px", true],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-width: 1e1vw", true],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-width: min(4px, sqrt(4) * 1px)", true],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-radius: min(4px, sqrt(4) * 1px)", true],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-width: 2vw", true],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-width: env(x, 4px)", true],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-width: max(2px, 0.5em)", false],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-width: max(2px, 1vw)", true],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-width: 4px red", false],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-radius: 50%", false],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-radius: 20px / 10px", false],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-radius: calc(20px / 2)", false],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-radius: calc(50% + 4px)", true],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-radius: 12px 0 0 12px", false],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-radius: 20pt 1cm 3pc 1mm / 1in 2q", false],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-radius: calc(25% + 2pt)", true],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-border-radius: 2vw", true],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-background: url(/local/a.png)", true],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-box-shadow: inset 0 0 4px red", false],
      [{"type": "tile", "entity": "light.a"}, "--ha-card-box-shadow: 0 0 calc(2px + 1em) red, inset 0 0 1vw red", true],
    ];
    for (const [card, css, noted] of cases) {
      const notes = native({ ...card, card_mod: { style: `ha-card { ${css} }` } }).filter((n) => n.includes("`--ha-"));
      expect(notes.length > 0, `${JSON.stringify(card)} with ${css}`).toBe(noted);
    }
  });

  // CompatCheckerTest.markdownTableSheetsWithStructuralSelectorsAreNative: Markdown draws a cut line, so no note.
  it("draws a Markdown line that doesn't wrap or ends in an ellipsis without a note", () => {
    const md = (css: string) => ({ type: "markdown", content: "Milk, eggs, bread, butter", card_mod: { style: { "ha-markdown$": css } } });
    expect(native(md("ha-markdown-element h6 { white-space: nowrap; overflow: hidden; text-overflow: ellipsis; margin: 0 }"))).toEqual([]);
  });

  // CompatCheckerTest.markdownLineClampIsNativeAndTheUnprefixedOneIsBenign.
  it("draws a Markdown line clamp natively, and the unprefixed line-clamp is benign", () => {
    const md = (css: string) => ({ type: "markdown", text_only: true, content: "Milk, eggs, bread, butter", card_mod: { style: { "ha-markdown$": css } } });
    const notes = native(
      md("ha-markdown-element p { display: -webkit-box; -webkit-line-clamp: 2; line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; text-overflow: ellipsis }"),
    );
    expect(notes.filter((n) => /clamp|text-overflow|-webkit-box/.test(n))).toEqual([]);
  });

  // CompatCheckerTest.theClockKeepsItsCutLinesAsGapsAndDoesntClamp.
  it("keeps the clock's cut lines as known gaps, and doesn't draw a clamp there", () => {
    const digital = (css: string) => ({ type: "clock", card_mod: { style: { "hui-clock-card-digital$": css } } });
    const notes = native(digital("div.time-parts { white-space: nowrap; overflow: hidden; text-overflow: ellipsis }")).join(" | ");
    expect(notes).toMatch(/text-overflow[^|]*known gap/);
    expect(notes).toMatch(/white-space: nowrap[^|]*known gap/);
    // The engine's island reason; the clock is built in, so here it is a note.
    noted(digital("div.time-parts { display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 1 }"), "`-webkit-line-clamp: 1` isn't drawn natively");
  });

  // CompatCheckerTest.whatTheClocksDateDoesntDrawIsNamed: the same cases.
  it("names what the clock doesn't draw on its date", () => {
    const { cases, margins } = JSON.parse(readFileSync(join(repo, "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/clock-date-style-cases.json"), "utf8")) as {
      cases: { what: string; css: string; undrawn: string[] }[];
      margins: { card?: object; css: string; drawn: boolean; island?: boolean }[];
    };
    for (const { card = { type: "clock" }, css, drawn, island: inBrowser } of margins) {
      const config = { ...card, card_mod: { style: css } };
      if (inBrowser) island(config, "margin");
      else expect(native(config).length === 0, css).toBe(drawn);
    }
    for (const { what, css, undrawn } of cases) {
      const notes = native({ type: "clock", date_format: "long", card_mod: { style: { "hui-clock-card-digital$": css } } });
      const named = notes.flatMap((n) => [...n.matchAll(/`(\S+) \{ ([\w-]+): [^`]*` isn't drawn natively/g)].map((m) => `${m[1]} ${m[2]}`));
      expect([...new Set(named)], what).toEqual(undrawn);
      if (undrawn.length === 0) expect(notes, what).toEqual([]);
    }
  });

  // CompatCheckerTest.aLongClockSelectorTakesNoMoreThanItsLength.
  it("reads a long selector and value of the clock's date once", () => {
    const n = 400_000;
    const started = performance.now();
    expect(clockDatePart(".date".repeat(n / 5))).toBe(".date");
    expect(clockDatePart(`${".date-line".repeat(n / 10)} x`)).toBeUndefined();
    expect(clockDatePart(`${"(".repeat(n / 2)}${")".repeat(n / 2)}.date`)).toBe(".date");
    expect(clockDatePart("[".repeat(n))).toBeUndefined();
    for (const value of ["1".repeat(n), "a-".repeat(n / 2), "1.1.".repeat(n / 4), "-".repeat(n), "10px ".repeat(n / 5)]) {
      cardMarginUndrawn(value);
      clockDateUndrawn(".date-container", "margin-top", value, true);
    }
    expect(performance.now() - started).toBeLessThan(4000);
  });

  // TextShadowTest: the same cases.
  it("takes the text shadows Vitro draws, and names the rest", () => {
    const { cases, styles } = JSON.parse(readFileSync(join(repo, "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat/text-shadow-cases.json"), "utf8")) as {
      cases: { css: string; drawn: boolean }[];
      styles: { style: string | Record<string, string>; drawn: boolean }[];
    };
    for (const { style, drawn } of styles) {
      expect(native({ type: "markdown", content: "x", card_mod: { style } }).length === 0, JSON.stringify(style)).toBe(drawn);
    }
    for (const { css, drawn } of cases) {
      const card_mod = { style: `ha-card { text-shadow: ${css}; }` };
      expect(native({ type: "markdown", content: "x", card_mod }).length === 0, css).toBe(drawn);
      expect(one({ type: "custom:clock-weather-card", entity: "weather.home", card_mod }).triggers.length === 0, css).toBe(drawn);
    }
    noted({ type: "clock", card_mod: { style: "ha-card { text-shadow: 0 0 4px #000; }" } }, "text-shadow");
    noted({ type: "tile", entity: "light.a", card_mod: { style: "ha-card { text-shadow: 0 0 4px #000; }" } }, "text-shadow");
  });

  // CompatCheckerTest.aQuotedCommentOpenerDoesNotHideTheRulesAfterIt and ThemeResolverTest.aQuotedCommentOpenerIsTextNotAComment.
  it("doesn't let a quoted comment opener hide the rules after it", () => {
    const mushroom = (css: string) => ({ type: "custom:mushroom-template-card", primary: "x", card_mod: { style: css } });
    island(mushroom('ha-card { --label: "/*"; } @media (prefers-contrast: more) { ha-card { padding: 0 } } /* note */'), "`@media`");
    island(mushroom("ha-card { --label: '/*'; } ha-card .content { font-size: 20px } /* note */"), "reaches inside the card");
    expect(native(mushroom("/* @media (max-width: 1px) { } */ ha-card { opacity: 0.5 }"))).toEqual([]);
    // Native, and the rule is read (its custom property is noted): the quoted brace doesn't swallow it.
    expect(native(mushroom('ha-card { --label: "/* { */"; opacity: 0.5 }')).join(" | ")).toContain("`--label`");
    expect(native(mushroom('ha-card[data-label="a;b{"] { opacity: 0.5 }'))).toEqual([]);
    island(mushroom('ha-card { --label: "{"; } ha-card .content { font-size: 20px }'), "reaches inside the card");
    expect(stripCssComments('a { content: "/*" } /* x */ b { c: d }')).toBe('a { content: "/*" }   b { c: d }');
    expect(stripCssComments("a { content: '*/ /*' } /* never closed")).toBe("a { content: '*/ /*' }  ");
    expect(stripCssComments('a { content: "\\" /*" }')).toBe('a { content: "\\" /*" }');
    expect(stripCssComments('a { content: "x\n /**/ b { c: d }')).toBe('a { content: "x\n   b { c: d }');
  });

  // CompatCheckerTest.anAtSignCountsOnlyWhereARuleCanStart.
  it("counts an @ as an at-rule only where a rule can start", () => {
    const mushroom = (css: string) => ({ type: "custom:mushroom-template-card", primary: "x", card_mod: { style: css } });
    expect(native(mushroom('ha-card[data-label="@media"] { opacity: 0.5 }'))).toEqual([]);
    expect(native(mushroom("ha-card[data-label='@supports'] { opacity: 0.5 }"))).toEqual([]);
    expect(native(mushroom("--art: url(/local/a@home.png); ha-card { opacity: 0.5 }"))).toEqual([]);
    island(mushroom("@media (prefers-contrast: more) { ha-card { padding: 0 } }"), "`@media`");
    island(mushroom("ha-card { opacity: 0.5 }\n  @supports (display: grid) { ha-card { padding: 0 } }"), "`@supports`");
    island(mushroom('@charset "utf-8"; @layer base { ha-card { padding: 0 } }'), "`@layer`");
    expect(native(mushroom('@charset "utf-8"; ha-card { opacity: 0.5 }'))).toEqual([]);
    expect(topLevelAtRules("a { b: url(x@y) } @media x { @supports y { } } c[d='@e'] { }")).toEqual(["media"]);
  });

  it("checks centering against the winning offset on the host", () => {
    const button = (left: string) => ({
      type: "custom:button-card",
      card_mod: {
        class: "hero",
        style: `:host(.hero) { position: fixed; top: 0; left: ${left}; transform: translateX(-50%) } :host { position: static; transform: none }`,
      },
    });
    island(button("20px"), "only centering");
    native(button("50%"));
  });

  it("falls back for unknown cards and for card_mod Vitro can't draw on a custom card", () => {
    island({ type: "custom:acme-floorplan-card" }, "custom card with no native renderer");
    frontend({ type: "map" }, "the built-in `map` card");
    const mushroom = (css: string | object) => ({ type: "custom:mushroom-template-card", card_mod: { style: css } });
    island(mushroom({ "ha-tile-icon$": ".shape { --icon-size: 64px }" }), "card_mod path `ha-tile-icon$`");
    island(mushroom({ ".": { "ha-card$": "x" } }), "nests further");
    island(mushroom("ha-card .content { font-size: 20px }"), "reaches inside the card");
    island(mushroom("ha-card { background: url('/local/wood.jpg') center / cover }"), "background images");
    island(mushroom("ha-card { background: radial-gradient(circle, #fff, #000) }"), "only linear gradients");
    island(mushroom("ha-card { transform: scale(0.9) }"), "transform");
    island(mushroom("ha-card { animation: pulse 2s infinite } @keyframes pulse { 50% { opacity: 0.5 } }"), "animation");
    island(mushroom("@media (max-width: 600px) { ha-card { filter: grayscale(1) } }"), "filter");
    island(mushroom("@media (pointer: coarse) { ha-card { padding: 0 } }"), "`@media`");
    island(mushroom("ha-card { filter: grayscale(1) }"), "filter");
    island(mushroom("ha-card { border: 2px dashed #fff }"), "only solid borders");
    island(mushroom("ha-card { height: 120px }"), "height");
    island(mushroom("ha-card { width: 50% }"), "only applies to pinned");
    native(mushroom("ha-card { box-shadow: 0 2px 4px #000, inset 0 0 4px #000 }"));
    native(mushroom("ha-card { box-shadow: inset 0 0 calc(2 * 1em) color-mix(in srgb, rgb(255, 0, 0) 50%, #000), 0 .2em 1rem }"));
    native(mushroom("ha-card { box-shadow: inset 0 0 min(4px, 1em) red }"));
    for (const css of ["0 0 1vh red", "0 2px 4px #000, inset 0 0 calc(1vw + 2px) red", "inset 0 0 min(4px, 1vw) red", "0 0 min(4px, infinity * 1px) red", "0 0 4px oklch(0.5 0.1 200)"])
      island(mushroom(`ha-card { box-shadow: ${css} }`), "only a browser reads");
    expect(native(mushroom("ha-card { --ha-card-border-radius: min(calc(4px + 2px), 50%) }")).join(" | ")).toContain("--ha-card-border-radius");
    expect(native(mushroom("ha-card { --ha-card-border-radius: min(4px, 8px) 50% }"))).toEqual([]);
    // One no browser takes is dropped: it costs nobody a native card.
    for (const css of ["0 2 4px red", "0 0 4px nocolor", "0 0 -4px red"]) native(mushroom(`ha-card { box-shadow: ${css} }`));
    island(mushroom("ha-card { color: red }"), "`color: red` isn't supported here");
    island(mushroom("ha-card::before { content: '' }"), "pseudo-element");
    island(mushroom("ha-card { pointer-events: none }"), "pointer-events");
    island(mushroom("ha-card { contain: size }"), "contain");
    island(mushroom("ha-card { background: linear-gradient(red, blue), linear-gradient(blue, red) }"), "layered backgrounds");
    island(mushroom("ha-card { position: fixed; top: 10px; bottom: 10px }"), "stretch it between them");
    native(mushroom("ha-card { position: fixed; left: 10px; right: 10px }"));
    // font-size is read on tile and Mushroom cards.
    native(mushroom("ha-card { font-size: 18px }"));
    // A pinned card needs a width above zero, as the engine reads it.
    island(mushroom("ha-card { position: fixed; top: 0; left: 0; width: 0px }"), "a pinned width of zero");
    native(mushroom("ha-card { position: fixed; top: 0; left: 0; width: 120px }"));
  });

  it("draws a side border on built-in cards whose content sits inside it, as the engine does", () => {
    const stripe = "ha-card { border-left: 4px solid var(--accent-color); }";
    expect(native({ type: "entities", entities: ["light.a"], card_mod: { style: stripe } })).toEqual([]);
    expect(native({ type: "markdown", content: "**Humidity**", card_mod: { style: stripe } })).toEqual([]);
    expect(native({ type: "entities", entities: ["light.a"], card_mod: { style: "ha-card { border-top-width: 2px; border-style: solid none; }" } })).toEqual([]);
    noted({ type: "entities", entities: ["light.a"], card_mod: { style: "ha-card { border-left: 4px dashed red }" } }, "only solid borders");
    noted({ type: "entities", entities: ["light.a"], card_mod: { style: "ha-card { border-left: calc(2px + 2px) solid red }" } }, "a width or a color Vitro can't read");
    // Mushroom's cards draw them too (#4013), but its title card has no card of its own.
    for (const type of ["entity", "template", "light"]) expect(native({ type: `custom:mushroom-${type}-card`, entity: "light.a", card_mod: { style: stripe } })).toEqual([]);
    island({ type: "custom:mushroom-title-card", title: "Hi", card_mod: { style: "ha-card { border-left: 4px solid red !important; }" } }, "`border-left: 4px solid");
    // So do HA's tile and the cards built like it.
    expect(native(style(stripe))).toEqual([]);
    for (const card of [{ type: "toggle-group", entities: ["light.a"] }, { type: "shortcut", label: "A" }, { type: "alert", entity: "lock.a" }, { type: "home-summary", summary: "light" }, { type: "updates" }, { type: "repairs" }, { type: "discovered-devices" }])
      expect(native({ ...card, card_mod: { style: stripe } })).toEqual([]);
  });

  it("keeps a built-in card native for its card_mod and notes what it would have fallen back for", () => {
    noted(style("ha-card .primary { font-size: 20px }"), "reaches inside the card");
    noted({ type: "tile", entity: "light.a", card_mod: { style: { "ha-tile-icon$": ".container { border-radius: 4px }" } } }, "card_mod path `ha-tile-icon$`");
    noted({ type: "vertical-stack", cards: [], card_mod: { style: "hui-tile-card { margin: 4px }" } }, "reaches inside the stack");
    // Tags HA's sanitizer escapes show as text there too, so they don't count.
    expect(native({ type: "markdown", content: '<script>x</script> <iframe src="x"></iframe>' })).toEqual([]);
    // The same `color` that sends a custom card to an island flows into a Markdown card's text.
    expect(native({ type: "markdown", content: "x", card_mod: { style: "ha-card { color: red; font-size: 18px }" } })).toEqual([]);
  });

  it("accepts Bubble state items and leaves unsupported formats with the web card", () => {
    const card = { type: "custom:bubble-card", card_type: "button", entity: "light.desk" };
    native({ ...card, state_content: ["entity-id", "area_name", "last-updated", "missing", "fan_modes", "room.name", "items[0]", "forecast", "forecast[0].temperature", "days[0]['temp-zone']", "{{ value }}", "{% if on %}On{% endif %}"] });
    for (const item of ["${state}", "[[[ return foo ]]]", "days[bad]", "days['foo bar']", "days.constructor"]) {
      island({ ...card, state_content: ["state", item] }, "state_content");
    }
  });

  it("checks only visible standalone menus and keeps a fixed footer with the whole view", () => {
    const main = [{ entity: "select.mode", content_layout: "icon-top" }];
    const card = { type: "custom:bubble-card", card_type: "sub-buttons", sub_button: { main, bottom: [{ entity: "scene.movie" }] } };
    native(card);
    native({ ...card, sub_button: main });
    native({ ...card, sub_button: { bottom: main } });
    native({ ...card, sub_button: { bottom: [{ sub_button_type: "slider", entity: "light.desk" }] } });
    const footer = { ...card, footer_mode: true };
    frontend(footer, "footer");
    frontend({ type: "vertical-stack", cards: [footer] }, "footer");
    frontend({ type: "custom:auto-entities", card: footer, filter: {} }, "footer");
  });

  it("keeps a stacked menu in a short two-row layout with HA", () => {
    const card = { type: "custom:bubble-card", card_type: "button", button_type: "state", entity: "select.mode", card_layout: "large-2-rows", sub_button: [{ icon: "mdi:cog", content_layout: "icon-top" }] };
    island(card, "too short for both");
  });

  it("sends the view of a built-in card with an option or content Vitro doesn't draw to HA's frontend", () => {
    frontend({ type: "tile", entity: "light.a", features: [{ type: "custom:clock-feature" }] }, "`features[0].type: custom:clock-feature`");
    frontend({ type: "entities", entities: [{ type: "custom:template-entity-row", entity: "light.a" }] }, "`entities[0].type: custom:template-entity-row`");
    native({ type: "entities", entities: [{ type: "cast", dashboard: "lovelace" }] });
    frontend({ type: "entities", entities: ["light.a"], footer: { type: "custom:banner" } }, "`footer.type: custom:banner`");
    native({ type: "picture-elements", image: "/local/p.png", elements: [{ type: "image", image: "/local/q.png", style: { left: "50%", top: "50%", width: "25%", transform: "translate(-50%, -50%) rotate(-15deg)" } }] });
    frontend({ type: "picture-elements", image: "/local/p.png", elements: [{ type: "image", image: "/local/q.png", filter: "blur(4px)" }] }, "elements[0].filter");
    // As on the panel (CodeRabbit's #3417 review): a no-break space isn't CSS whitespace, a number past what Vitro holds,
    // a lone "." and commas with a slash alpha aren't drawn natively.
    const icon = (style: object) => ({ type: "picture-elements", image: "/local/p.png", elements: [{ type: "icon", icon: "mdi:home", style: { left: "50%", top: "50%", ...style } }] });
    frontend(icon({ left: "\u00a050%" }), "elements[0].style.left");
    frontend(icon({ top: `1${"0".repeat(400)}px` }), "elements[0].style.top");
    frontend(icon({ color: "rgba(255,0,0,.)" }), "elements[0].style.color");
    frontend(icon({ color: "hsla(0, 100%, 50% / 50%)" }), "elements[0].style.color");
    frontend(icon({ transform: "scale(2, 1) rotate(45deg)" }), "elements[0].style.transform");
    native(icon({ color: "rgba(255, 0, 0, .5)", left: "33.33333333%", width: "40px", height: "auto", transform: "none" }));
    frontend({ type: "markdown", content: "<ha-alert><video></video></ha-alert>" }, "`<video>`");
    frontend({ type: "markdown", content: "<details><summary>More</summary>x</details>" }, "`<details>`");
    // GitHub's alerts and task lists, outside code (the same texts as CompatCheckerTest).
    for (const type of ["NOTE", "TIP", "IMPORTANT", "WARNING", "CAUTION", "note", "Warning"]) {
      for (const content of [`> [!${type}]\n> Door open`, `Hi\n\n>[!${type}] Door open`, `- a\n    > [!${type}]\n    > b`, `1. > [!${type}]`]) {
        native({ type: "markdown", content });
      }
    }
    for (const content of ["> hi [!NOTE]", "> **[!NOTE]**", ">\n> [!NOTE]", "> # [!TIP]", "> > [!NOTE]", "- a\n\n  > [!NOTE]"]) {
      native({ type: "markdown", content });
    }
    for (const content of ["- [ ] Filters", "* [x] Filters", "1. [X] Filters", "- a\n    - [ ] b", "> - [ ] b",
      "- ```\n  literal\n  ```\n\n- [ ] real", "> ```\n> a\n\n- [ ] b", "1) [x] b", "a\n- [ ] b", "> a\n2) [ ] b"]) {
      native({ type: "markdown", content });
    }
    for (const content of [
      "```\n> [!NOTE]\n- [ ] a\n```", "~~~ md\n> [!NOTE]\n~~~", "````\n```\n> [!NOTE]\n````", "    > [!NOTE]\n    - [ ] a", "[!NOTE] no quote",
      "> [!HINT]", "> a quote", "- [link](/a)", "- []", "a - [ ] b", "[ ] a",
      "```\n    ```\n- [ ] a\n```", "> ```\n> - [ ] a\n> ```", "- ```\n  - [ ] a\n  ```", "> a\n>\n> [!NOTE]", "> a\n> [!NOTE]",
      "> - [!NOTE]", "- [ ]", "a\n2. [ ] b", "- - -", "* a\n\n      - [ ] code",
    ]) {
      native({ type: "markdown", content });
    }
    // auto-entities builds an entities card: a filter it doesn't evaluate sends the view to HA's frontend.
    frontend({ type: "custom:auto-entities", filter: { include: [{ domain: "light", area: "kitchen" }] } }, "`filter.include[0].area`");
  });

  it("routes the options of the custom cards Vitro draws", () => {
    island({ type: "custom:mushroom-chips-card", chips: [{ type: "unknown" }] }, "`chips[0].type: unknown`");
    island({ type: "custom:mushroom-chips-card", chips: [{ type: "conditional", chip: { type: "conditional" } }] }, "`chips[0]");
    island({ type: "custom:bubble-card", card_type: "climate" }, "`card_type: climate`");
    island({ type: "custom:mushroom-entity-card", entity: "light.a", icon_color: "rgb(1, 2, 3)" }, "`icon_color");
    native({ type: "custom:mushroom-entity-card", entity: "light.a", icon_color: "amber", icon_type: "entity-picture", primary_info: "state", vertical: true });
    native({ type: "custom:mushroom-chips-card", chips: [{ type: "template", picture: "/local/a.png", entity_id: ["light.a"] }] });
    island({ type: "custom:layout-card", layout_type: "custom:foo-layout", cards: [] }, "`layout_type: custom:foo-layout`");
    native({ type: "custom:layout-card", layout_type: "custom:vertical-layout", cards: [{ type: "tile" }, { type: "custom:layout-break" }, { type: "tile" }] });
  });

  it("counts a vertical layout's breaks as no card", () => {
    const r = one({ type: "custom:layout-card", layout_type: "vertical-layout", cards: [{ type: "tile" }, { type: "custom:layout-break" }, { type: "tile" }] });
    expect(r.totals).toEqual({ tier1: 2, tier2: 0, tier3: 0 });
  });

  it("takes a panel view's first card among the objects in its cards, as the engine parses them", () => {
    const r = auditDashboard(JSON.stringify({ views: [{ path: "p", panel: true, cards: ["x", { type: "custom:apexcharts-card" }, { type: "tile" }] }] }));
    expect(r.triggers.map((t) => t.path)).toEqual(["p/card[1]"]);
    expect(r.warnings).toEqual(["p: a panel view shows only its first card, so the other 1 aren't checked"]);
  });

  it("reads `panel` as the engine's optBoolean does, the text \"true\" included", () => {
    const view = (panel: unknown) => auditDashboard(JSON.stringify({ views: [{ panel, cards: [{ type: "tile" }, { type: "tile" }] }] })).views[0].type;
    expect(view(true)).toBe("panel");
    expect(view("True")).toBe("panel");
    expect(view("false")).toBe("masonry");
  });

  it("leaves addresses out of the values it shows, as the engine's report does", () => {
    const r = one({ type: "custom:mushroom-entity-card", card_mod: { style: "ha-card { background: image-set('/api/image/a?token=abc' 1x) }" } });
    expect(r.triggers[0].reasons.join(" ")).toContain('image-set("…" 1x)');
    expect(r.triggers[0].reasons.join(" ")).not.toContain("token");
    const u = one({ type: "custom:mushroom-entity-card", card_mod: { style: "ha-card { background: url('https://example.invalid/a.png?sig=x') }" } });
    expect(u.triggers[0].reasons.join(" ")).toContain("url(…)");
  });

  it("walks only the cards a view builds: a sections view's sections, else its cards", () => {
    const r = auditDashboard(
      JSON.stringify({ views: [{ path: "s", type: "sections", sections: [{ cards: [{ type: "tile" }] }], cards: [{ type: "custom:apexcharts-card" }] }] }),
    );
    expect(r.isFullyNative).toBe(true);
    expect(r.totals.tier1).toBe(1);
  });

  it("routes unknown custom wrappers around built-in cards to HA's frontend, keeps all-custom wrappers as islands, and leaves native wrappers native", () => {
    // Unknown custom wrappers around built-in HA types (direct or recursive) send the view straight to HA's frontend.
    frontend(
      { type: "custom:acme-mod-card", card: { type: "vertical-stack", cards: [{ type: "tile", entity: "light.a" }] } },
      "a custom card Vitro doesn't have: a browser view can't draw the built-in `vertical-stack` card in it",
    );
    frontend(
      { type: "custom:acme-wrapper", cards: [{ type: "custom:mushroom-entity-card", entity: "light.a" }, { type: "grid", cards: [] }] },
      "a custom card Vitro doesn't have: a browser view can't draw the built-in `grid` card in it",
    );
    frontend(
      { type: "custom:acme-outer", card: { type: "custom:acme-inner", card: { type: "markdown", content: "hi" } } },
      "a custom card Vitro doesn't have: a browser view can't draw the built-in `markdown` card in it",
    );
    frontend(
      { type: "custom:acme-wrapper", card: { type: "entities", entities: ["light.a"] } },
      "a custom card Vitro doesn't have: a browser view can't draw the built-in `entities` card in it",
    );
    // Even inside a native wrapper with unsupported card_mod, the nested unknown wrapper still routes to HA's frontend.
    frontend(
      {
        type: "custom:vertical-stack-in-card",
        card_mod: { style: "ha-card { filter: blur(4px) }" },
        cards: [{ type: "custom:acme-wrapper", card: { type: "tile", entity: "light.a" } }],
      },
      "a custom card Vitro doesn't have: a browser view can't draw the built-in `tile` card in it",
    );
    // For custom:mod-card wrapping a built-in card, unsupported wrapper card_mod itself routes straight to HA's frontend.
    frontend(
      {
        type: "custom:mod-card",
        card_mod: { style: { "hui-horizontal-stack-card$": "#root { justify-content: space-between }" } },
        card: { type: "horizontal-stack", cards: [{ type: "tile", entity: "light.a" }] },
      },
      "hui-horizontal-stack-card$",
    );

    // An unknown custom wrapper whose nested cards are all `custom:` stays an island (not HA's frontend).
    const allCustom = one({
      type: "custom:acme-wrapper",
      cards: [
        { type: "custom:mushroom-entity-card", entity: "light.a" },
        { type: "custom:acme-inner", card: { type: "custom:apexcharts-card" } },
      ],
    });
    expect(allCustom.triggers).toHaveLength(1);
    expect(allCustom.triggers[0].reasons[0]).toBe("`custom:acme-wrapper` is a custom card with no native renderer");

    // Native wrappers Vitro draws recurse as today so their built-in children stay native.
    expect(native({ type: "custom:mod-card", card: { type: "vertical-stack", cards: [{ type: "tile", entity: "light.a" }] } })).toEqual([]);
    expect(native({ type: "custom:stack-in-card", cards: [{ type: "tile", entity: "light.a" }, { type: "markdown", content: "hi" }] })).toEqual([]);
    expect(native({ type: "custom:vertical-stack-in-card", cards: [{ type: "entities", entities: ["light.a"] }] })).toEqual([]);
    native({ type: "custom:auto-entities", card: { type: "entities" }, filter: { include: [{ domain: "light" }] } });
  });

  it("matches JS Number() semantics for mini-media-player volume strings", () => {
    const backwards = "mini-media-player `min_volume` above `max_volume`";
    const hex = auditDashboard(JSON.stringify({ views: [{ cards: [{ type: "custom:mini-media-player", entity: "media_player.den", min_volume: "0x60", max_volume: 50 }] }] }));
    expect(hex.ok).toBe(true);
    expect(hex.triggers[0].reasons).toContain(backwards);
    const javaFloat = auditDashboard(JSON.stringify({ views: [{ cards: [{ type: "custom:mini-media-player", entity: "media_player.den", min_volume: "50f", max_volume: 40 }] }] }));
    expect(javaFloat.ok).toBe(true);
    expect(javaFloat.triggers[0].reasons).not.toContain(backwards);
  });

  it("matches Kotlin toDoubleOrNull() semantics for mini-graph-card numbers", () => {
    const wholeHours = "mini-graph-card `hours_to_show` that isn't a whole number of hours";
    const missingEndpoints = "mini-graph-card `color_thresholds` without a first and last `value`";
    const run = (card: Record<string, unknown>) => {
      const r = auditDashboard(JSON.stringify({ views: [{ cards: [{ type: "custom:mini-graph-card", entities: ["sensor.a"], ...card }] }] }));
      expect(r.ok).toBe(true);
      return r.triggers[0].reasons;
    };
    expect(run({ hours_to_show: "48.5d" })).toContain(wholeHours);
    expect(run({ hours_to_show: "NaN" })).toContain(wholeHours);
    expect(run({ hours_to_show: "Infinity" })).not.toContain(wholeHours);
    expect(run({ hours_to_show: "0x30.8p0" })).toContain(wholeHours);
    expect(run({ hours_to_show: "0x30p0" })).not.toContain(wholeHours);
    expect(run({ hours_to_show: "48.5\u0001" })).toContain(wholeHours);
    expect(run({ hours_to_show: "48.5\ufeff" })).not.toContain(wholeHours);
    expect(run({ hours_to_show: "48.5\u0085" })).not.toContain(wholeHours);
    expect(run({ color_thresholds: [{ value: "1_0", color: "#00ff00" }, { value: 30, color: "#ff0000" }] })).toContain(missingEndpoints);
    // Android's platform org.json returns "null" from optString("color") on JSON null (whereas JVM org.json returns "").
    expect(run({ entities: [{ entity: "sensor.a", color: null }] })).toContain(
      "Use a CSS color or theme variable. Vitro needs the web view for this mini-graph-card color.",
    );
    // An invalid literal gets SVG's default paint. It cannot be interpolated as a threshold color.
    for (const color of ["rgb(1., 2, 3)", "hsl(180., 50.%, 50.%)"]) {
      expect(run({ color_thresholds: [{ value: 0, color }] })).toContain("mini-graph-card `color_thresholds` color that isn't a plain CSS color");
    }
    const trailing = auditDashboard(JSON.stringify({ views: [{ cards: [{ type: "custom:mini-graph-card", entities: ["sensor.a"], line_color: ["rgb(1., 2, 3)", "hsl(180., 50.%, 50.%)"] }] }] }));
    expect(trailing.ok).toBe(true);
    expect(trailing.triggers).toHaveLength(0);
    // Hue unit conversion overflow (`1e308turn` -> Infinity) is rejected by CssColor4.parseHue on the panel.
    expect(run({ line_color: "hsl(1e308turn 100% 50%)" })).toContain("Use a CSS color or theme variable. Vitro needs the web view for this mini-graph-card color.");
    expect(run({ line_color: "hsl(1e308rad 100% 50%)" })).toContain("Use a CSS color or theme variable. Vitro needs the web view for this mini-graph-card color.");
    expect(run({ line_color: "rgb(1.2.3, 2, 3)" })).toContain("Use a CSS color or theme variable. Vitro needs the web view for this mini-graph-card color.");
    // Object colors with non-callable toString must not throw.
    expect(run({ entities: [{ entity: "sensor.a", color: { toString: null } }] })).toContain(
      "Use a CSS color or theme variable. Vitro needs the web view for this mini-graph-card color.",
    );
    expect(run({ line_color: [{ toString: null }] })).toContain(
      "Use a CSS color or theme variable. Vitro needs the web view for this mini-graph-card color.",
    );
    // Long invalid inputs must not backtrack quadratically.
    const longDigits = "1".repeat(32000);
    const t0 = performance.now();
    expect(run({ line_color: `rgb(${longDigits}x)` })).toContain("Use a CSS color or theme variable. Vitro needs the web view for this mini-graph-card color.");
    expect(run({ line_color: `hsl(${longDigits}x)` })).toContain("Use a CSS color or theme variable. Vitro needs the web view for this mini-graph-card color.");
    expect(run({ hours_to_show: `${longDigits}.5x` })).not.toContain(wholeHours);
    expect(performance.now() - t0).toBeLessThan(500);
  });

  it("draws mini-graph-card's theme colors, several states and its own config errors", () => {
    const reasons = (card: Record<string, unknown>) => {
      const r = auditDashboard(JSON.stringify({ views: [{ cards: [{ type: "custom:mini-graph-card", ...card }] }] }));
      expect(r.ok).toBe(true);
      return r.triggers.flatMap((t) => t.reasons);
    };
    const color = "Use a CSS color or theme variable. Vitro needs the web view for this mini-graph-card color.";
    for (const c of ["rgb(., 2, 3)", "notacolor", "rgb(1, 2)", "var(--p1-color)", "var(--x, red)", "var( --x , var(--y, #fff) )", "rgb(var(--rgb-x))", "rgba(var(--rgb-x), 0.5)", "currentColor", " #f00"]) {
      expect(reasons({ entities: [{ entity: "sensor.a", color: c }] }), c).toEqual([]);
      expect(reasons({ entities: ["sensor.a"], line_color: [c] }), c).toEqual([]);
    }
    for (const c of ["CanvasText", "inherit", "var(--x, notacolor)", "none", "color-mix(in srgb, var(--x), red)", `rgb(${"var(--x) ".repeat(9999)})`]) {
      expect(reasons({ entities: ["sensor.a"], line_color: c }), c.slice(0, 40)).toEqual([color]);
    }
    expect(reasons({ entities: ["sensor.a"], line_color: "var(--mine)", card_mod: { style: "ha-card { --mine: red }" } })).toContain(
      "mini-graph-card color from a variable its own card_mod sets",
    );
    const three = ["sensor.a", "sensor.b", "sensor.c"].map((entity) => ({ entity, show_state: true, show: { labels: true } }));
    expect(reasons({ entities: three })).toEqual([]);
    // The card throws for these, so Home Assistant draws its error card, whatever else is in them.
    const refused: Record<string, unknown>[] = [
      { entity: "sensor.a", nonsense: 1 },
      { entities: "sensor.a" },
      { entities: null },
      { entities: ["sensor.a"], line_color_above: [] },
      { entities: ["sensor.a"], color_thresholds: [{ color: "red" }, { value: 3, color: "blue" }] },
      { entities: ["sensor.a"], color_thresholds: ["red", "blue"] },
    ];
    for (const card of refused) expect(reasons(card), JSON.stringify(card)).toEqual([]);
    // It doesn't for these: they stay web cards.
    expect(reasons({ entities: [] })).toContain("mini-graph-card with an empty `entities` list (the card shows nothing)");
    expect(reasons({ entities: ["sensor.a"], line_color_above: "" })).not.toEqual([]);
    expect(reasons({ entities: ["sensor.a"], state_map: [null] })).toContain("mini-graph-card with an empty `state_map` entry (the card shows an error)");
  });

  it("sends entity-filter regexes with nested quantifiers or repeated alternations to HA's frontend (card-level and per-entry)", () => {
    frontend(
      { type: "entity-filter", entities: ["sensor.a"], state_filter: [{ operator: "regex", value: "(a+)+$" }] },
      "an entity-filter regex with nested quantifiers",
    );
    frontend(
      { type: "entity-filter", entities: [{ entity: "sensor.a", state_filter: [{ operator: "regex", value: "([a-z]*)*x" }] }] },
      "an entity-filter regex with nested quantifiers",
    );
    frontend(
      { type: "entity-filter", entities: ["sensor.a"], state_filter: [{ operator: "regex", value: "(a|aa)+$" }] },
      "an entity-filter regex with nested quantifiers",
    );
    expect(native({ type: "entity-filter", entities: ["sensor.a"], state_filter: [{ operator: "regex", value: "^kitchen_\\d+$" }] })).toEqual([]);
    expect(native({ type: "entity-filter", entities: ["sensor.a"], state_filter: [{ operator: "regex", value: "(a|b)?x" }] })).toEqual([]);
    expect(native({ type: "entity-filter", entities: ["sensor.a"], state_filter: [{ operator: "regex", value: "^(on|off)$" }] })).toEqual([]);
  });

  it("sends auto-entities unsafe regexes and dynamic options (this.entity_id / eval_js) to HA frontend or island", () => {
    const unsafe = [
      { type: "custom:auto-entities", card: { type: "entities" }, filter: { include: [{ state: "/^(a+)+$/" }] } },
      { type: "custom:auto-entities", card: { type: "entities" }, filter: { include: [{ entity_id: "*(\\w+)+x" }] } },
      { type: "custom:auto-entities", card: { type: "entities" }, filter: { include: [{ attributes: { note: "/(a|aa)+$/" } }] } },
      { type: "custom:auto-entities", card: { type: "entities" }, filter: { exclude: [{ not: { or: [{ name: "/(a*)*b/" }] } }] } },
    ];
    for (const c of unsafe) {
      frontend(c, "an auto-entities regex with nested quantifiers");
      const custom = { ...c, card: { type: "custom:mushroom-entity-card" } };
      const r = auditDashboard(JSON.stringify({ views: [{ cards: [custom] }] }));
      expect(r.triggers.some((t) => t.reasons.includes("an auto-entities regex with nested quantifiers"))).toBe(true);
    }
    const dynamic = [
      { type: "custom:auto-entities", card: { type: "entities" }, filter: { include: [{ domain: "scene", options: { tap_action: { service_data: { entity_id: "this.entity_id" } } } }] } },
      { type: "custom:auto-entities", card: { type: "entities" }, filter: { include: [{ domain: "light", options: { eval_js: true } }] } },
    ];
    for (const c of dynamic) {
      frontend(c, "auto-entities options with this.entity_id or eval_js");
      const custom = { ...c, card: { type: "custom:mushroom-entity-card" } };
      const r = auditDashboard(JSON.stringify({ views: [{ cards: [custom] }] }));
      expect(r.triggers.some((t) => t.reasons.includes("auto-entities options with this.entity_id or eval_js"))).toBe(true);
    }
    const safe = auditDashboard(
      JSON.stringify({ views: [{ cards: [{ type: "custom:auto-entities", card: { type: "entities" }, filter: { include: [{ entity_id: "/^(light|switch)\\..+/", attributes: { room: "*kitchen*" } }] } }] }] }),
    );
    expect(safe.ok).toBe(true);
    expect(safe.triggers).toHaveLength(0);
  });

  it("keeps primitive mini-media-player idle_view and featureless mushroom-template-card ha-card font-weight native", () => {
    for (const idle of [true, false, null, "on", 5]) {
      native({ type: "custom:mini-media-player", entity: "media_player.kitchen", idle_view: idle });
    }
    island({ type: "custom:mini-media-player", entity: "media_player.kitchen", idle_view: [] }, "`idle_view`");
    island({ type: "custom:mini-media-player", entity: "media_player.kitchen", idle_view: { after: 5 } }, "`idle_view.after`");

    const fw = { style: "ha-card { font-weight: 600; }" };
    native({ type: "custom:mushroom-template-card", primary: "Alert", secondary: "Check", card_mod: fw });
    native({
      type: "custom:mushroom-template-card",
      primary: "Alert",
      secondary: "A\nB",
      vertical: true,
      multiline_secondary: true,
      icon: "mdi:alert",
      badge_text: "!",
      card_mod: { style: "ha-card { font-weight: bold; }" },
    });
    native({ type: "custom:mushroom-template-card", primary: "Empty", features: [], card_mod: fw });
    island(
      { type: "custom:mushroom-template-card", entity: "light.a", primary: "Lamp", features: [{ type: "toggle" }], card_mod: fw },
      "font-weight",
    );
    island({ type: "custom:mushroom-entity-card", entity: "light.a", card_mod: fw }, "font-weight");
  });

  it("sends Horizon Card --hc-* card_mod overrides and null defaults to the island", () => {
    native({ type: "custom:horizon-card" });
    native({ type: "custom:horizon-card", language: "sv" });
    native({ type: "custom:horizon-card", language: null });
    island({ type: "custom:horizon-card", moon: null }, "`moon`");
    island({ type: "custom:horizon-card", now: null }, "`now`");
    island({ type: "custom:horizon-card", title: null }, "`title`");
    island({ type: "custom:horizon-card", time_zone: null }, "`time_zone`");
    island(
      { type: "custom:horizon-card", card_mod: { style: "ha-card { --hc-card-padding: 0; --hc-day-color: red; }" } },
      "--hc-card-padding",
    );
  });

  it("matches CSS var() case-insensitively and ignores strings, comments, and url() payloads", () => {
    expect(hasCssVar("VAR(--accent)")).toBe(true);
    expect(hasCssVar("Var(--accent, red)")).toBe(true);
    expect(hasCssVar("my-var(--accent)")).toBe(false);
    expect(hasCssVar('url("var(--bg)")')).toBe(false);
    expect(hasCssVar("url(var(--bg))")).toBe(false);
    expect(hasCssVar("/* var(--bg) */ red")).toBe(false);
    expect(hasCssVar("url(/local/a(1.png); color: VAR(--x)")).toBe(true);
    expect(cssVarNames("VAR(--Foo, Var(--bar))")).toEqual(["Foo", "bar"]);
    expect(cssVarNames("var(--my\\.color, red)")).toEqual(["my.color"]);
    const escaped = "var(--a\\,b, red)";
    const close = findCssVarClose(escaped, 4);
    const comma = findCssVarComma(escaped, 4, close);
    expect(close).toBe(escaped.length - 1);
    expect(comma).toBe(escaped.indexOf(", red"));
    expect(cssCustomPropertyName(escaped, 4, comma)).toBe("a,b");

    // Escaped quotes/parens, backslash+CRLF in strings & hex escapes, and Unicode >= U+0080 identifiers
    const escapedQuote = "var(--a\\'b, red)";
    expect(findCssVarClose(escapedQuote, 4)).toBe(escapedQuote.length - 1);
    expect(cssCustomPropertyName(escapedQuote, 4, findCssVarComma(escapedQuote, 4, escapedQuote.length - 1))).toBe("a'b");
    const crlfQuoted = '"hello\\\r\nvar(--x)"';
    expect(hasCssVar(crlfQuoted)).toBe(false);
    expect(cssVarNames(`${crlfQuoted} var(--after)`)).toEqual(["after"]);
    expect(cssCustomPropertyName("--a\\62\r\nc")).toBe("abc");
    expect(cssCustomPropertyName("--a\\62\nc")).toBe("abc");
    expect(cssCustomPropertyName("--a\u1680b")).toBe("a\u1680b");
    expect(cssCustomPropertyName("--a\u00a0b")).toBe("a\u00a0b");

    // mini-graph-card: uppercase/mixed-case var() and case-sensitive custom property matching
    const miniReasons = (card: Record<string, unknown>) => {
      const r = auditDashboard(JSON.stringify({ views: [{ cards: [{ type: "custom:mini-graph-card", ...card }] }] }));
      expect(r.ok).toBe(true);
      return r.triggers.flatMap((t) => t.reasons);
    };
    for (const c of ["VAR(--p1-color)", "Var(--x, red)", "VAR( --x , Var(--y, #fff) )", "rgb(VAR(--rgb-x))", "rgba(Var(--rgb-x), 0.5)", "VAR(--my\\2d color)"]) {
      expect(miniReasons({ entities: [{ entity: "sensor.a", color: c }] }), c).toEqual([]);
    }
    expect(miniReasons({ entities: ["sensor.a"], line_color: "VAR(--x, notacolor)" })).toEqual([
      "Use a CSS color or theme variable. Vitro needs the web view for this mini-graph-card color.",
    ]);
    expect(miniReasons({ entities: ["sensor.a"], line_color: "VAR(--mine)", card_mod: { style: "ha-card { --mine: red }" } })).toContain(
      "mini-graph-card color from a variable its own card_mod sets",
    );
    expect(miniReasons({ entities: ["sensor.a"], line_color: "VAR(--foo)", card_mod: { style: "ha-card { --\\66 oo: red; }" } })).toContain(
      "mini-graph-card color from a variable its own card_mod sets",
    );
    expect(miniReasons({ entities: ["sensor.a"], line_color: "VAR(--Mine)", card_mod: { style: "ha-card { --mine: red }" } })).toEqual([]);

    // card_mod: url("var(--bg)") isn't treated as a var() call, while VAR(--bg) is
    const urlCardMod = auditDashboard(
      JSON.stringify({
        views: [{ cards: [{ type: "custom:mushroom-entity-card", entity: "light.a", card_mod: { style: 'ha-card { background: url("var(--bg)"); }' } }] }],
      }),
    );
    expect(urlCardMod.triggers).toHaveLength(1);
    expect(urlCardMod.triggers[0].reasons.join()).toContain("background images");
    native({ type: "custom:mushroom-entity-card", entity: "light.a", card_mod: { style: "ha-card { background: VAR(--bg); }" } });

    // analog clock face background: url("var(--bg)") still triggers, VAR(--bg) stays native
    const clockUrl = auditDashboard(
      JSON.stringify({
        views: [{ cards: [{ type: "clock", clock_style: "analog", card_mod: { style: 'ha-card { --ha-clock-card-analog-face-background: url("var(--bg)"); }' } }] }],
      }),
    );
    expect(clockUrl.triggers).toHaveLength(1);
    native({ type: "clock", clock_style: "analog", card_mod: { style: "ha-card { --ha-clock-card-analog-face-background: VAR(--bg); }" } });

    // custom:button-card: url("var(--bg)") on icon still triggers, VAR(--c) stays native
    island(
      { type: "custom:button-card", entity: "light.a", styles: { icon: [{ background: 'url("var(--bg)")' }] } },
      "background",
    );
    native({ type: "custom:button-card", entity: "light.a", styles: { card: [{ color: "VAR(--my-color)" }] } });

    // cssPaint / box-shadow / layout-card grid-gap with uppercase VAR(
    expect(cssPaint("rgba(VAR(--rgb-x), 0.5)", "color", new Set())).toBe(true);
    expect(shadowKind("0 2px 4px VAR(--shadow-color)")).toBe("read");
    expect(shadowKind("0px 2px 6px red /* var( */")).toBe("read");
    expect(shadowKind("0 2px 4px my-var(--shadow-color)")).toBe("invalid");
    expect(gridNotes(VITRO_COMPAT.nativeOptions as never, { "grid-gap": "VAR(--g)" }, [])).toEqual([GRID_GAP_NOTE]);
    expect(gridNotes(VITRO_COMPAT.nativeOptions as never, { "grid-gap": 'url("var(--g)")' }, [])).toEqual([]);
  });
});

import { readFileSync, readdirSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import { textFor } from "@/i18n/text";
import { LANGS } from "@/i18n/langs";
import { auditDashboard } from "./vitroCompat";
import { BROWSER_VIEWS, summarize } from "./vitroSummary";
import { MOST_CHARS, leadLines, summaryText } from "./vitroSummaryText";

type Obj = Record<string, unknown>;
const repo = join(import.meta.dirname, "../../..");
const t = textFor("en");
const tile = { type: "tile", entity: "light.kitchen" };
const map = { type: "map", entities: ["device_tracker.alex"] };
const other = (type = "custom:xyz-card") => ({ type, entity: "sensor.alex_phone" });
const many = (n: number, card: Obj) => Array.from({ length: n }, () => card);
const view = (title: string, cards: Obj[]) => ({ title, type: "masonry", cards });
const check = (...views: Obj[]) => {
  const result = auditDashboard(JSON.stringify({ views }));
  expect(result.error).toBeUndefined();
  return { result, summary: summarize(result), text: summaryText(t, summarize(result), result.unchecked.length > 0) };
};

describe("who draws a view", () => {
  it("keeps cards in browser views apart from a view in Home Assistant's page", () => {
    const { summary } = check(view("A", many(3, tile)), view("B", [tile, ...many(2, other())]), view("C", [tile, tile, map]));
    expect(summary.views).toEqual([{ drawnBy: "vitro", browser: 0 }, { drawnBy: "browser", browser: 2 }, { drawnBy: "page", browser: 0 }]);
    // Vitro could draw C's tiles, but the page draws the whole view
    expect(summary.cards).toEqual({ all: 9, vitro: 4, browser: 2, page: 3 });
    expect(leadLines(t, summary, false)).toEqual([
      "Vitro draws 4 of your 9 cards itself. The others work too.",
      "2 cards work in small browser views inside the page, which use more memory.",
      "1 view opens in Home Assistant’s own page, which draws every card in it.",
    ]);
  });

  it("says when a view has more browser views than a panel opens", () => {
    const { views } = check(...[4, 5, 6, 7, 12, 13].map((n) => view("V", many(n, other())))).summary;
    expect(views).toEqual([
      { drawnBy: "browser", browser: 4 },
      { drawnBy: "browser", browser: 5, notBelow: 1.5 },
      { drawnBy: "browser", browser: 6, notBelow: 1.5 },
      { drawnBy: "browser", browser: 7, notBelow: 2 },
      { drawnBy: "browser", browser: 12, notBelow: 2 },
      { drawnBy: "page", browser: 13, most: 12 },
    ]);
  });

  it("has the engine's own limits, and so has the skill's script", () => {
    const kotlin = readFileSync(join(repo, "engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro/compat/IslandBudget.kt"), "utf8");
    const limits = new Map([...kotlin.matchAll(/const val (SMALL|MEDIUM|LARGE) = (\d+)$/gm)].map(([, name, count]) => [name, Number(count)]));
    expect(BROWSER_VIEWS).toEqual({ small: limits.get("SMALL"), medium: limits.get("MEDIUM"), large: limits.get("LARGE") });
    const python = readFileSync(join(repo, ".agents/skills/vitro-native-dashboard/scripts/audit_vitro_dashboard.py"), "utf8");
    expect(Number(python.match(/^MOST_BROWSER_VIEWS = (\d+)$/m)?.[1])).toBe(BROWSER_VIEWS.large);
  });

  it("doesn't count a view's own settings, or a link nothing answers, as a card", () => {
    const stray = { ...tile, tap_action: { action: "navigate", navigation_path: "#nothing" } };
    const { result, summary } = check({ ...view("A", [tile]), type: "custom:unknown-layout" }, view("B", [stray, tile]));
    expect(result.totals.tier3).toBe(2);
    expect(summary.cards).toEqual({ all: 3, vitro: 0, browser: 0, page: 3 });
    expect(summary.groups.map((g) => g.type)).toContain(null);
  });

  it("claims nothing for a dashboard that's all Vitro but for what it can't see", () => {
    expect(leadLines(t, check(view("A", [tile, tile])).summary, false)).toEqual(["Vitro draws all 2 cards itself."]);
    expect(leadLines(t, check(view("A", [tile, tile])).summary, true)).toEqual([]);
    expect(check({ title: "G", strategy: { type: "original-states" } }).summary.views).toEqual([{ drawnBy: "panel", browser: 0 }]);
  });
});

describe("the groups", () => {
  it("are by card and reason, the most frequent first", () => {
    const { summary } = check(view("A", [...many(2, other("custom:abc-card")), ...many(5, other()), map]), view("B", many(3, other())));
    expect(summary.groups).toEqual([
      { type: "custom:xyz-card", reason: null, cards: 8, wholeView: false },
      { type: "custom:abc-card", reason: null, cards: 2, wholeView: false },
      { type: "map", reason: null, cards: 1, wholeView: true },
    ]);
    expect(summary.option).toBeUndefined();
  });

  it("put one option with different values together, and name the one behind many", () => {
    const button = (i: number) => ({ type: "custom:button-card", entity: `light.room_${i}`, name: `[[[ return "Room ${i}" ]]]` });
    const styled = (i: number) => ({ type: "custom:mushroom-light-card", entity: `light.room_${i}`, card_mod: { style: `ha-card::before { content: "Room ${i}"; }` } });
    const { summary, text } = check(view("A", [...[1, 2, 3, 4].map(button), styled(1), styled(2)]));
    expect(summary.groups.map((g) => [g.type, g.cards])).toEqual([["custom:button-card", 4], ["custom:mushroom-light-card", 2]]);
    expect(summary.option).toEqual({ name: "[[[ ]]]", cards: 4 });
    expect(text).toContain("`[[[ ]]]` is behind 4 of them.");
    expect(text).not.toMatch(/Room \d|room_/);
  });

  it("say when a card counts more than once", () => {
    const both = { type: "custom:button-card", entity: "light.a", name: "[[[ return 1 ]]]", card_mod: { style: ".x { color: red; }" } };
    expect(check(view("A", [both])).summary).toMatchObject({ overlap: true, cards: { all: 1, browser: 1 } });
    expect(check(view("A", [other()])).summary.overlap).toBe(false);
  });
});

describe("the text to copy", () => {
  it("has the summary, and nothing that says whose it is", () => {
    const { text } = check(
      view("Alex's kitchen", [
        tile,
        ...many(3, { ...other(), name: "Alex", url: "https://alex.duckdns.org:8123/local/x.png" }),
        { type: "custom:button-card", entity: "light.alex_desk", name: "[[[ return states['person.alex'].state ]]]", styles: { custom_fields: { alex: [{ color: "red" }] } } },
        { type: "custom:mushroom-template-card", primary: "Alex", card_mod: { style: { "alex-row$": ".alex { color: red }", ".": "ha-card.alex::before { content: '192.0.2.7' }" } } },
      ]),
      view("Bedroom", [{ type: "tile", entity: "light.alex_bed", features: [{ type: "custom:alex-feature" }], alex_option: "bed" }]),
    );
    expect(text).toMatchInlineSnapshot(`
      "**Vitro compatibility check**
      Vitro draws 2 of your 7 cards itself. The others work too.
      4 cards work in small browser views inside the page, which use more memory.
      1 view opens in Home Assistant’s own page, which draws every card in it.

      Views: 2
      - 1 × Some cards in browser views
      - 1 × Opens in Home Assistant’s own page

      **What to look at first**
      - 3 × \`custom:xyz-card\`: Vitro doesn’t have this card.
      - 1 × \`tile\`: \`features[].type: custom:…\` isn't drawn natively: a tile feature Vitro doesn't draw as HA does (Opens in Home Assistant’s own page)
      - 1 × \`custom:button-card\`: button-card JavaScript templates (\`[[[ ]]]\`) in \`name\`"
    `);
    expect(text).not.toMatch(/alex|kitchen|bedroom|light\.|person\.|192|duckdns|https?:/i);
  });

  it("never holds the dashboard's own words, whatever a card has in it", () => {
    // every card of the engine's own compat cases, with a word planted in each text, key and list
    const folder = join(repo, "engines/engine-vitro/src/test/resources/dev/glassworks/engine/vitro/compat");
    const cards: Obj[] = [];
    const find = (v: unknown) => {
      if (typeof v !== "object" || v === null) return;
      if (!Array.isArray(v) && typeof (v as Obj).type === "string") cards.push(v as Obj);
      Object.values(v).forEach(find);
    };
    for (const file of readdirSync(folder).filter((f) => f.endsWith("-cases.json"))) find(JSON.parse(readFileSync(join(folder, file), "utf8")));
    expect(cards.length).toBeGreaterThan(500);
    const WORD = "Zqalex";
    const plants: ((v: unknown, key?: string) => unknown)[] = [
      (v, key) => (typeof v === "string" && key !== "type" ? WORD : v),
      (v, key) => (typeof v === "string" && key !== "type" ? `${v} ${WORD}` : v),
      (v, key) => (typeof v === "string" && key !== "type" ? `${WORD}.${v}: .${WORD} { ${WORD}: 192.0.2.7 }` : v),
      (v, key) => (typeof v === "string" && key !== "type" ? `[[[ ${WORD} ]]] <${WORD}> {{ ${WORD} }}` : v),
    ];
    const planted = (v: unknown, plant: (typeof plants)[number], keys: boolean, key?: string): unknown => {
      if (Array.isArray(v)) return v.map((x) => planted(x, plant, keys, key));
      if (typeof v !== "object" || v === null) return plant(v, key);
      const made = Object.fromEntries(Object.entries(v).map(([k, x]) => [k, planted(x, plant, keys, k)]));
      return keys ? { ...made, [WORD]: WORD, [`${WORD} ü`]: { [WORD]: 1 } } : made;
    };
    const seen = new Set<string>();
    for (const keys of [false, true]) for (const plant of plants) {
      for (const card of cards) {
        const mod = { card_mod: { style: { ".": `.${WORD} { --${WORD}: ${WORD}; color: ${WORD} }`, [`${WORD}$`]: `${WORD} { x: y }` } } };
        for (const made of [planted(card, plant, keys) as Obj, { ...card, ...mod }]) {
          const result = auditDashboard(JSON.stringify({ views: [view(WORD, [made])] }));
          if (!result.ok) continue;
          const summary = summarize(result);
          for (const g of summary.groups) seen.add(`${g.type} ${g.reason}`);
          seen.add(String(summary.option?.name));
        }
      }
    }
    expect(seen.size).toBeGreaterThan(300);
    expect([...seen].filter((s) => /zqalex|192|ü/i.test(s))).toEqual([]);
  }, 60_000);

  it("leaves out a card type that isn't one", () => {
    const { text } = check(view("A", many(3, other("custom:https://alex.example/x"))));
    expect(text).not.toMatch(/alex/);
    expect(text).toContain("- 3 × `…`: Vitro doesn’t have this card.");
  });

  it("names no missing part, which is a file's name", () => {
    const result = auditDashboard("views:\n  - title: A\n    cards:\n      - !include alex/kitchen.yaml\n      - type: custom:xyz-card\n");
    const text = summaryText(t, summarize(result), result.unchecked.length > 0);
    expect(text).toContain("Can’t check everything.");
    expect(text).not.toMatch(/alex|kitchen/);
  });

  it("fits in one Discord message, in every language", () => {
    const views = Array.from({ length: 40 }, (_, i) => view(`V${i}`, many(14, other(`custom:a-rather-long-name-for-a-card-${i}`))));
    const { result, summary } = check(...views);
    for (const lang of LANGS) {
      const text = summaryText(textFor(lang), summary, result.unchecked.length > 0);
      expect(text.length, lang).toBeLessThanOrEqual(MOST_CHARS);
      expect(text, lang).toContain("custom:a-rather-long-name-for-a-card-0");
    }
  });

  it("has none of the old words, in any language", () => {
    const { summary } = check(view("A", [tile, ...many(5, other())]), view("B", many(14, other())), view("C", [map]));
    for (const lang of LANGS) expect(summaryText(textFor(lang), summary, true), lang).not.toMatch(/gecko|\btier\b|\bpass\b|\bfail\b|\{|undefined/i);
  });
});

import { runInNewContext } from "node:vm";
import { describe, expect, it } from "vitest";
import { argumentsOf, pickLanguage } from "@glassworks/i18n";
import { STAGE_TEXT, cardTags, testedText } from "@glassworks/frame-card";
import { frames } from "../lib/frames";
import { ratingKeys, ratingText, supportText, testedLine } from "../lib/frameText";
import { panesIn, supportIn } from "../lib/paneText";
import { support } from "../lib/paneSupport";
import { panes } from "../lib/site";
import { shardLine, shards } from "../lib/shards";
import { LANGS, LANG_SCRIPT, OTHER_LANGS, isTranslated, linkIn, splitPath } from "./langs";
import { catalogs, data } from "./load";
import { frameIn, textFor } from "./text";

describe("addresses", () => {
  it("prefixes only pages that exist in the language", () => {
    expect(linkIn("de", "/")).toBe("/de");
    expect(linkIn("de", "/frames#compare")).toBe("/de/frames#compare");
    expect(linkIn("pt-BR", "/shards/photos")).toBe("/pt-BR/shards/photos");
    expect(linkIn("de", "/frames/lululemon-mirror-1.1")).toBe("/de/frames/lululemon-mirror-1.1");
    expect(linkIn("en", "/frames")).toBe("/frames");
    for (const only of ["/docs/vitro", "/blog", "/developers", "/frames/aqara-s1-plus/render.webp", "https://kiln.glassworks.dev", "#guide"]) {
      expect(linkIn("de", only)).toBe(only);
    }
  });

  it("splits what it joins", () => {
    expect(splitPath("/de")).toEqual(["de", "/"]);
    expect(splitPath("/pt-BR/panes/assist")).toEqual(["pt-BR", "/panes/assist"]);
    expect(splitPath("/docs")).toEqual(["en", "/docs"]);
    expect(isTranslated("/panes/assist")).toBe(true);
    expect(isTranslated("/docs/panes/assist")).toBe(false);
  });
});

describe("the head's script", () => {
  /** Runs it on [path] in a browser that prefers [languages], and says where it went and what it set <html lang> to. */
  const run = (path: string, languages: string[], picked: string | null = null) => {
    const root = { lang: "en" };
    let went: string | undefined;
    const location = { pathname: path, search: "", hash: "#x", replace: (to: string) => { went = to; } };
    runInNewContext(LANG_SCRIPT, {
      location, document: { documentElement: root }, navigator: { languages, language: languages[0] }, localStorage: { getItem: () => picked },
    });
    return { went, lang: root.lang };
  };

  it("picks the language Kiln would", () => {
    for (const wanted of [["de-CH", "en"], ["pt"], ["pt-PT"], ["ja", "fr"], ["ja"], ["en-GB", "de"], ["SV"], []]) {
      const lang = pickLanguage(wanted, LANGS);
      expect(run("/frames", wanted).went, wanted.join()).toBe(lang === "en" ? undefined : `/${lang}/frames#x`);
    }
  });

  it("follows the picked language over the browser's, and leaves English-only pages alone", () => {
    expect(run("/", ["de"], "en").went).toBeUndefined();
    expect(run("/", ["en"], "sv").went).toBe("/sv#x");
    expect(run("/docs/vitro", ["de"]).went).toBeUndefined();
    expect(run("/blog", ["de"], "de").went).toBeUndefined();
  });

  it("stays on a page in another language and names it", () => {
    expect(run("/nl/panes", ["de"])).toEqual({ went: undefined, lang: "nl" });
  });
});

/** Catalog namespaces for English-only pages (kept in sync with isTranslated in langs.ts). */
const englishOnlyNamespaces = [["guide", "/buying-guide"]] as const;
const translatedKeys = (keys: string[]) =>
  keys
    .filter((key) => !englishOnlyNamespaces.some(([ns, path]) => !isTranslated(path) && key.startsWith(`${ns}.`)))
    .sort();

describe("text", () => {
  it.each(OTHER_LANGS)("%s has every text for translated pages, with English's arguments", (lang) => {
    expect(Object.keys(catalogs[lang]).sort()).toEqual(translatedKeys(Object.keys(catalogs.en)));
    for (const [key, text] of Object.entries(catalogs[lang])) {
      expect(argumentsOf(text), key).toEqual(argumentsOf(catalogs.en[key]));
      expect(text.split("\n").length, `${key}: lines`).toBe(catalogs.en[key].split("\n").length);
    }
  });

  it("has a word for every rating a frame.json gives", () => {
    const t = textFor("en");
    for (const f of frames) {
      for (const k of ratingKeys) expect(() => ratingText(t, k, f.ratings[k].value), `${f.id} ${k}`).not.toThrow();
    }
  });

  it("says what the English-only pages and the frame card say", () => {
    const t = textFor("en");
    for (const [k, v] of Object.entries(supportText)) expect(t(`support.${k}`)).toBe(v);
    for (const [k, v] of Object.entries(STAGE_TEXT)) expect(t(`stage.${k}`)).toBe(v);
    for (const f of frames) {
      if (f.tested) expect(testedLine(t, f.tested)).toBe(testedText(f.tested));
      for (const tag of cardTags(f.ratings)) {
        if (!(tag.key === "reversible" && f.ratings.reversible.label)) expect(t(`card.${tag.key}.${tag.value}`)).toBe(tag.text);
      }
    }
  });
});

describe("the repo's data", () => {
  it.each(OTHER_LANGS)("%s changes a frame's text and nothing a page looks up", (lang) => {
    for (const f of frames) {
      const g = frameIn(f, lang);
      expect([g.id, g.name, g.kind, g.status, g.model, g.credits]).toEqual([f.id, f.name, f.kind, f.status, f.model, f.credits]);
      expect(g.specs.map((s) => s.label)).toEqual(f.specs.map((s) => s.label));
      for (const [k, r] of Object.entries(f.ratings)) expect(g.ratings[k as keyof typeof g.ratings].value).toBe(r.value);
      for (const p of panes) expect(supportIn(lang, f, p.id).support).toBe(support(f, p.id).support);
    }
    expect(Object.keys(data[lang]).sort()).toEqual(Object.keys(data.de).sort());
    expect(panesIn(lang).map((p) => p.id)).toEqual(panes.map((p) => p.id));
    for (const s of shards) expect(shardLine(lang, s.id)).not.toBe("");
  });
});

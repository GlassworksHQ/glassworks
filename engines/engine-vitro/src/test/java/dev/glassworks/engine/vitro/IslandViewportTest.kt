/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * An island's viewport media queries answer for the dashboard's window, as on HA's page ([WebIslandCardView.ISLAND_VIEWPORT_JS]).
 * The device parity run found it on Bubble Card's media player at w150 (2026-12-02): its island, a 150 px page, matched
 * `@media screen and (max-width: 160px)` and hid the volume, next and previous buttons that HA's 720 px page shows.
 * The page's script runs under node ([IslandNode]: skipped on a desk without node, failed on CI).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w720dp-h1600dp-mdpi")
class IslandViewportTest {

    private fun ctx(resources: List<LovelaceResource> = emptyList()) = VitroCardContext(
        context = RuntimeEnvironment.getApplication(),
        haBase = "http://homeassistant.local:8123",
        store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = resources,
        accessToken = { "made-up-token" },
        callService = { _, _, _, _ -> },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
        pageStorage = { JSONObject().put("k", "v") },
    )

    private val card = LovelaceParser.parseCard(JSONObject("""{"type": "custom:bubble-card", "card_type": "media-player"}"""))

    @Test
    fun theWindowsSizeComesFirstBeforeTheSeedAndEveryCardScript() {
        val html = WebIslandCardView.buildIslandHtml(ctx(listOf(LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module"))), card)
        val at = html.indexOf("vitroHostViewport(window, ")
        assertTrue("the viewport is in the page", at > 0)
        assertTrue("before the storage seed", at < html.indexOf("vitroSeedStorage(window.localStorage"))
        assertTrue("before the card's script", at < html.indexOf("/hacsfiles/Bubble-Card/bubble-card.js"))
        // The display, in CSS px: what HA's page in the same window has as its viewport.
        val dm = RuntimeEnvironment.getApplication().resources.displayMetrics
        val w = "%.3f".format(java.util.Locale.ROOT, dm.widthPixels / dm.density)
        val h = "%.3f".format(java.util.Locale.ROOT, dm.heightPixels / dm.density)
        assertTrue(html.substring(at, at + 80), html.contains("vitroHostViewport(window, $w, $h);"))
        assertEquals("720.000", w)
    }

    @Test
    fun theQueriesAnswerForTheDashboardsWindow() {
        val node = IslandNode.require()
        val harness = File.createTempFile("island-viewport", ".mjs")
        try {
            harness.writeText(WebIslandCardView.ISLAND_VIEWPORT_JS + HARNESS)
            val (code, out) = IslandNode.run(node, listOf("--test", harness.path))
            assertEquals(out, 0, code)
        } finally {
            harness.delete()
        }
    }

    private companion object {
        /** node:test cases for `vitroHostViewport`, appended to it: a stub window with a CSSOM just deep enough. */
        const val HARNESS = """
import { test } from 'node:test';
import assert from 'node:assert/strict';

const YES = '(min-width: 0px)';
const NO = '(min-width: 100000000px)';

// A rule list the way CSSOM has it: grouping rules hold a MediaList (mediaText) and their own cssRules. Every rule the
// script reads `media` of is a visit: the cost of a pass over the page's rules.
let visits = 0;
const counted = (r) => new Proxy(r, { get(t, k) { if (k === 'media') visits++; return t[k]; } });
const media = (text, inner = []) => counted({ media: { mediaText: text }, cssRules: inner });
const plain = () => counted({ selectorText: 'a', style: {} });
function stubWindow(doc) {
  const asked = [];
  const observers = [];
  const frames = [];
  class CSSStyleSheet { constructor() { this.cssRules = []; } replaceSync(t) { this.cssRules = parse(t); } replace(t) { this.cssRules = parse(t); return Promise.resolve(this); } insertRule(t) { this.cssRules.unshift(...parse(t)); return 0; } }
  // Enough of a parser for the cases below: each @media block becomes one media rule, an @supports block a group of them.
  function parse(t) {
    if (/^@supports/.test(t)) return [counted({ cssRules: parse(t.replace(/^@supports[^{]*\{/, '').replace(/\}\s*$/, '')) })];
    return [...t.matchAll(/@media ([^{]+)\{/g)].map((m) => media(m[1].trim()));
  }
  class Element { attachShadow() { return { styleSheets: [], adoptedStyleSheets: [], querySelectorAll: () => [] }; } }
  class MutationObserver { constructor(cb) { observers.push(cb); } observe() {} }
  // What the stub's matchMedia answers: the rewritten constants only.
  const matchMedia = (q) => {
    asked.push(q);
    const list = new EventTarget();
    list.media = q;
    list.matches = q === YES;
    return list;
  };
  const win = { CSSStyleSheet, Element, MutationObserver, matchMedia, Event, requestAnimationFrame: (f) => { frames.push(f); return frames.length; } };
  if (doc) win.document = doc;
  // One animation frame: what was queued, once.
  const runFrame = () => { const todo = frames.splice(0); todo.forEach((f) => f()); return todo.length; };
  return { win, asked, observers, frames, runFrame };
}
const documentOf = (sheets = []) => ({ styleSheets: sheets, adoptedStyleSheets: [], querySelectorAll: () => [] });
const sheetOf = (n, query = '(max-width: 160px)') => ({ cssRules: Array.from({ length: n }, () => media(query)) });
const records = {
  text: () => [{ type: 'childList', target: { nodeName: 'DIV' }, addedNodes: [{ nodeType: 1, nodeName: 'DIV', querySelector: () => null }], removedNodes: [] }, { type: 'characterData', target: { parentNode: { nodeName: 'SPAN' } } }],
  style: () => [{ type: 'childList', target: { nodeName: 'HEAD' }, addedNodes: [{ nodeType: 1, nodeName: 'STYLE' }], removedNodes: [] }],
};

test("Bubble Card's media player at 150 px in a 720 px window: HA's buttons stay", () => {
  const { win } = stubWindow();
  const fix = vitroHostViewport(win, 720, 1600);
  assert.equal(fix('screen and (max-width: 250px)'), 'screen and ' + NO);
  assert.equal(fix('screen and (max-width: 206px)'), 'screen and ' + NO);
  assert.equal(fix('screen and (max-width: 160px)'), 'screen and ' + NO);
  // A narrow window: they go, as on HA's page.
  const narrow = vitroHostViewport(stubWindow().win, 150, 600);
  assert.equal(narrow('screen and (max-width: 160px)'), 'screen and ' + YES);
});

test('min, max and exact width and height, in px, em and rem (em at 16 px), and unitless 0', () => {
  const fix = vitroHostViewport(stubWindow().win, 720, 1600);
  assert.equal(fix('(min-width: 600px)'), YES);
  assert.equal(fix('(min-width: 721px)'), NO);
  assert.equal(fix('(max-width: 45em)'), YES);
  assert.equal(fix('(max-width: 44.9rem)'), NO);
  assert.equal(fix('(width: 720px)'), YES);
  assert.equal(fix('(min-height: 1601px)'), NO);
  assert.equal(fix('(max-height: 0)'), NO);
  assert.equal(fix('(MIN-WIDTH:600PX)'), YES);
});

test('range syntax, either way round, and a range on both sides', () => {
  const fix = vitroHostViewport(stubWindow().win, 720, 1600);
  assert.equal(fix('(width <= 250px)'), NO);
  assert.equal(fix('(width > 250px)'), YES);
  assert.equal(fix('(250px >= width)'), NO);
  assert.equal(fix('(800px > width)'), YES);
  assert.equal(fix('(600px < width <= 870px)'), YES);
  assert.equal(fix('(100px < width <= 250px)'), NO);
  assert.equal(fix('(height >= 50em)'), YES);
});

test("what isn't a viewport size stays as it is, and so does the rest of a query", () => {
  const fix = vitroHostViewport(stubWindow().win, 720, 1600);
  assert.equal(fix('(prefers-color-scheme: dark)'), '(prefers-color-scheme: dark)');
  assert.equal(fix('(hover: hover) and (pointer: fine)'), '(hover: hover) and (pointer: fine)');
  assert.equal(fix('(orientation: landscape), print'), '(orientation: landscape), print');
  assert.equal(fix('not all and (max-width: 600px)'), 'not all and ' + NO);
  assert.equal(fix('(max-width: 600px), (min-width: 700px)'), NO + ', ' + YES);
  // A viewport length is the dashboard's window's too (360 px of 720); one it can't read (calc): left to the browser.
  assert.equal(fix('(max-width: 50vw)'), NO);
  assert.equal(fix('(min-height: 50vh)'), YES);
  assert.equal(fix('(max-width: calc(100px + 1em))'), '(max-width: calc(100px + 1em))');
  assert.equal(fix(undefined), undefined);
});

test('matchMedia asks for the rewritten query', () => {
  const { win, asked } = stubWindow();
  vitroHostViewport(win, 720, 1600);
  win.matchMedia('(max-width: 450px)');
  win.matchMedia('(prefers-reduced-motion: reduce)');
  assert.deepEqual(asked, [NO, '(prefers-reduced-motion: reduce)']);
});

test('matchMedia(q).media is the text the page asked, and a query with no size feature is left alone', () => {
  const { win } = stubWindow();
  vitroHostViewport(win, 720, 1600);
  const list = win.matchMedia('screen and (max-width: 450px)');
  assert.equal(list.media, 'screen and (max-width: 450px)');
  assert.equal(list.matches, false);
  assert.equal(win.matchMedia('(prefers-reduced-motion: reduce)').media, '(prefers-reduced-motion: reduce)');
});

test("a constructed sheet's media rules are rewritten once each, nested ones too", async () => {
  const { win } = stubWindow();
  vitroHostViewport(win, 720, 1600);
  const s = new win.CSSStyleSheet();
  s.replaceSync('@media screen and (max-width: 160px) { .v {} } @media (min-width: 600px) { .w {} }');
  assert.deepEqual(s.cssRules.map((r) => r.media.mediaText), ['screen and ' + NO, YES]);
  const t = new win.CSSStyleSheet();
  await t.replace('@media (max-width: 206px) { .n {} }');
  assert.equal(t.cssRules[0].media.mediaText, NO);
  s.insertRule('@media (max-width: 250px) { .p {} }');
  assert.equal(s.cssRules[0].media.mediaText, NO);
  // A group inside a group: @supports holding an @media.
  const u = new win.CSSStyleSheet();
  u.insertRule('@supports (display: grid) { @media (max-width: 160px) { .x {} } }');
  assert.equal(u.cssRules[0].cssRules[0].media.mediaText, NO);
});

test("a shadow root's own sheets are rewritten when it's attached", () => {
  const { win } = stubWindow();
  const sheet = { cssRules: [media('(max-width: 160px)')] };
  win.Element.prototype.attachShadow = function () { return { styleSheets: [sheet], adoptedStyleSheets: [], querySelectorAll: () => [] }; };
  vitroHostViewport(win, 720, 1600);
  new win.Element().attachShadow({ mode: 'open' });
  assert.equal(sheet.cssRules[0].media.mediaText, NO);
});

test('a page that redraws non-style content 100 times visits no rule again, and styles coalesce into one frame', () => {
  visits = 0;
  const sheet = sheetOf(50);
  const doc = documentOf([sheet]);
  const { win, observers, frames, runFrame } = stubWindow(doc);
  vitroHostViewport(win, 720, 1600);
  assert.equal(visits, 50, 'the first scan sees each rule once');
  assert.equal(sheet.cssRules[0].media.mediaText, NO);
  const seen = visits;
  const notify = observers[0];
  for (let i = 0; i < 100; i++) { notify(records.text()); runFrame(); }
  assert.equal(visits, seen, 'a text redraw asks for no scan and visits nothing');
  assert.equal(frames.length, 0);
  // Ten style insertions in one frame: one scan, of the new sheet only.
  const fresh = sheetOf(3);
  doc.styleSheets.push(fresh);
  for (let i = 0; i < 10; i++) notify(records.style());
  assert.equal(frames.length, 1, 'one animation frame for all of them');
  runFrame();
  assert.equal(visits, seen + 3, 'the new sheet is walked, the 50 rules of the first not again');
  assert.equal(fresh.cssRules[0].media.mediaText, NO);
});

test('a style whose text changed, and a media attribute that did, are scanned; other attributes and nodes are not', () => {
  visits = 0;
  const sheet = sheetOf(4);
  const doc = documentOf([sheet]);
  const { win, observers, runFrame } = stubWindow(doc);
  vitroHostViewport(win, 720, 1600);
  const seen = visits;
  const styleEl = { nodeName: 'STYLE', parentNode: null };
  const text = { parentNode: styleEl };
  // A <style>'s text node changing makes a new sheet; the old one is left.
  doc.styleSheets[0] = sheetOf(2);
  observers[0]([{ type: 'characterData', target: text }]);
  runFrame();
  assert.equal(visits, seen + 2);
  // `<link media>`: the sheet's own list is rewritten, and again after the attribute changes.
  const linked = { media: { mediaText: '(max-width: 160px)' }, cssRules: [] };
  doc.styleSheets.push(linked);
  observers[0]([{ type: 'childList', target: { nodeName: 'HEAD' }, addedNodes: [{ nodeType: 1, nodeName: 'LINK' }], removedNodes: [] }]);
  runFrame();
  assert.equal(linked.media.mediaText, NO);
  linked.media.mediaText = '(min-width: 600px)';
  observers[0]([{ type: 'attributes', target: { nodeName: 'LINK', sheet: linked } }]);
  runFrame();
  assert.equal(linked.media.mediaText, YES);
  const after = visits;
  observers[0]([{ type: 'attributes', target: { nodeName: 'DIV' } }]);
  assert.equal(runFrame(), 0);
  assert.equal(visits, after);
});

test('100 insertRule calls visit about 100 rules, not the 5,000 of a pass over the sheet each time', () => {
  visits = 0;
  const { win } = stubWindow(documentOf());
  vitroHostViewport(win, 720, 1600);
  const s = new win.CSSStyleSheet();
  s.replaceSync('');
  const before = visits;
  for (let i = 0; i < 100; i++) s.insertRule('@media (max-width: 160px) { .r' + i + ' {} }');
  const n = visits - before;
  assert.equal(s.cssRules.length, 100);
  assert.ok(n >= 100 && n <= 110, 'visited ' + n);
  assert.ok(s.cssRules.every((r) => r.media.mediaText === NO));
});

test("the page's own words are kept, so a new window size rewrites the rules and fires change where the answer flips", () => {
  const sheet = sheetOf(2);
  const linked = { media: { mediaText: '(max-width: 160px)' }, cssRules: [] };
  const doc = documentOf([sheet, linked]);
  const { win } = stubWindow(doc);
  const fix = vitroHostViewport(win, 720, 1600);
  assert.equal(sheet.cssRules[0].media.mediaText, NO);
  assert.equal(linked.media.mediaText, NO);
  const wide = win.matchMedia('(max-width: 160px)');
  const same = win.matchMedia('(min-width: 600px)');
  const never = win.matchMedia('(prefers-reduced-motion: reduce)');
  const heard = [];
  wide.addEventListener('change', (e) => heard.push(['wide', e.matches, e.media]));
  same.addEventListener('change', (e) => heard.push(['same', e.matches]));
  never.addEventListener('change', () => heard.push(['never']));
  assert.equal(wide.matches, false);
  assert.equal(same.matches, true);
  // Rotated to a 150 px wide window: the rules answer for it, from the page's text, and the lists that flipped say so.
  win.__vitroViewportResize(150, 600);
  assert.equal(sheet.cssRules[0].media.mediaText, YES);
  assert.equal(linked.media.mediaText, YES);
  assert.equal(wide.matches, true);
  assert.equal(same.matches, false);
  assert.equal(wide.media, '(max-width: 160px)');
  assert.deepEqual(heard, [['wide', true, '(max-width: 160px)'], ['same', false]]);
  // The same size again changes nothing, and back to the first flips them back.
  heard.length = 0;
  fix.resize(150, 600);
  assert.deepEqual(heard, []);
  win.__vitroViewportResize(720, 1600);
  assert.equal(sheet.cssRules[0].media.mediaText, NO);
  assert.equal(wide.matches, false);
  assert.equal(heard.length, 2);
  // And the size reaches queries asked after it, and nonsense is ignored.
  win.__vitroViewportResize(0, NaN);
  assert.equal(fix('(max-width: 160px)'), NO);
  win.__vitroViewportResize(150, 600);
  assert.equal(fix('(max-width: 160px)'), YES);
});

// A style rule the way CSSOM has it: its declarations as `style.cssText`, which the script reads and sets. Reads count.
let cssTextReads = 0;
const styled = (text) => {
  let t = text;
  return { selectorText: '.r', style: { get cssText() { cssTextReads++; return t; }, set cssText(v) { t = v; } } };
};

test("a census title card's clamp(30px, 6vw, 44px) is 6% of HA's window, not of the island's page", () => {
  const rule = styled('font-size: clamp(30px, 6vw, 44px) !important; line-height: 1.05 !important;');
  vitroHostViewport(stubWindow(documentOf([{ cssRules: [rule] }])).win, 1440, 720);
  assert.equal(rule.style.cssText, 'font-size: clamp(30px, 86.4px, 44px) !important; line-height: 1.05 !important;');
});

test('every viewport unit, in calc, a custom property and a shorthand; quotes, url() and names are left alone', () => {
  const { lengths } = vitroHostViewport(stubWindow().win, 720, 1600);
  assert.equal(lengths('width: 50vw; height: 25vh;'), 'width: 360px; height: 400px;');
  assert.equal(lengths('margin: 10vmin -10vmax .5vw;'), 'margin: 72px -160px 3.6px;');
  assert.equal(lengths('height: calc(100dvh - 56px); max-height: 100svh; min-height: 100lvh;'), 'height: calc(1600px - 56px); max-height: 1600px; min-height: 1600px;');
  assert.equal(lengths('inline-size: 10vi; block-size: 10vb;'), 'inline-size: 72px; block-size: 160px;');
  assert.equal(lengths('--gap: 2VW; padding: var(--gap) 1vw;'), '--gap: 14.4px; padding: var(--gap) 7.2px;');
  assert.equal(lengths('width: 33.333vw;'), 'width: 239.9976px;');
  assert.equal(lengths('content: "6vw"; background: url(a-6vw.png); --x6vw: 1px; grid-area: a6vw;'),
    'content: "6vw"; background: url(a-6vw.png); --x6vw: 1px; grid-area: a6vw;');
  assert.equal(lengths("content: '10vh' ; width: 10vh"), "content: '10vh' ; width: 160px");
  assert.equal(lengths('width: 100%; font-size: 1.5em;'), 'width: 100%; font-size: 1.5em;');
});

test("a sheet's style rules, nested ones and a shadow root's, are rewritten; a rule with none is read once", () => {
  cssTextReads = 0;
  const title = styled('font-size: 6vw;');
  const inner = styled('height: 10vh;');
  const plainRules = Array.from({ length: 20 }, () => styled('color: red;'));
  const doc = documentOf([{ cssRules: [title, media('(min-width: 600px)', [inner]), ...plainRules] }]);
  const shadowRule = styled('width: 50vw;');
  const { win, observers, runFrame } = stubWindow(doc);
  win.Element.prototype.attachShadow = function () { return { styleSheets: [{ cssRules: [shadowRule] }], adoptedStyleSheets: [], querySelectorAll: () => [] }; };
  vitroHostViewport(win, 720, 1600);
  new win.Element().attachShadow({ mode: 'open' });
  assert.equal(title.style.cssText, 'font-size: 43.2px;');
  assert.equal(inner.style.cssText, 'height: 160px;');
  assert.equal(shadowRule.style.cssText, 'width: 360px;');
  // A new sheet comes in: the old ones' 20 plain rules aren't read again.
  const reads = cssTextReads;
  doc.styleSheets.push({ cssRules: [styled('width: 1vw;')] });
  observers[0](records.style());
  runFrame();
  assert.equal(doc.styleSheets[1].cssRules[0].style.cssText, 'width: 7.2px;');
  assert.ok(cssTextReads - reads <= 3, 'read ' + (cssTextReads - reads));
});

test('a new window size rewrites the lengths from the text the page gave, and plain rules stay unread', () => {
  const rule = styled('font-size: clamp(30px, 6vw, 44px);');
  const plainRule = styled('color: red;');
  const { win } = stubWindow(documentOf([{ cssRules: [rule, plainRule] }]));
  vitroHostViewport(win, 720, 1600);
  assert.equal(rule.style.cssText, 'font-size: clamp(30px, 43.2px, 44px);');
  cssTextReads = 0;
  win.__vitroViewportResize(1440, 720);
  assert.equal(rule.style.cssText, 'font-size: clamp(30px, 86.4px, 44px);');
  win.__vitroViewportResize(150, 600);
  assert.equal(rule.style.cssText, 'font-size: clamp(30px, 9px, 44px);');
  assert.equal(plainRule.style.cssText, 'color: red;');
  assert.ok(cssTextReads <= 6, 'read ' + cssTextReads);
});
"""
    }
}

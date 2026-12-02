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

// A rule list the way CSSOM has it: grouping rules hold a MediaList (mediaText) and their own cssRules.
const media = (text, inner = []) => ({ media: { mediaText: text }, cssRules: inner });
const plain = () => ({ selectorText: 'a', style: {} });
function stubWindow() {
  const asked = [];
  class CSSStyleSheet { constructor() { this.cssRules = []; } replaceSync(t) { this.cssRules = parse(t); } replace(t) { this.cssRules = parse(t); return Promise.resolve(this); } insertRule(t) { this.cssRules.unshift(...parse(t)); return 0; } }
  // Enough of a parser for the cases below: each @media block becomes one media rule.
  function parse(t) { return [...t.matchAll(/@media ([^{]+)\{/g)].map((m) => media(m[1].trim(), [plain()])); }
  class Element { attachShadow() { return { styleSheets: [], adoptedStyleSheets: [], querySelectorAll: () => [] }; } }
  class MutationObserver { constructor(cb) { this.cb = cb; } observe() {} }
  const win = { CSSStyleSheet, Element, MutationObserver, matchMedia: (q) => { asked.push(q); return { media: q }; } };
  return { win, asked };
}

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
  // A length it can't read (vw, calc): left to the browser.
  assert.equal(fix('(max-width: 50vw)'), '(max-width: 50vw)');
  assert.equal(fix(undefined), undefined);
});

test('matchMedia asks for the rewritten query', () => {
  const { win, asked } = stubWindow();
  vitroHostViewport(win, 720, 1600);
  win.matchMedia('(max-width: 450px)');
  win.matchMedia('(prefers-reduced-motion: reduce)');
  assert.deepEqual(asked, [NO, '(prefers-reduced-motion: reduce)']);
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
  u.cssRules = [{ cssRules: [media('(max-width: 160px)', [plain()])] }];
  u.insertRule('.x {}');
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
"""
    }
}

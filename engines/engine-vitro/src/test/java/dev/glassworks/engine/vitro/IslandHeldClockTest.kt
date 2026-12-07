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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * An island page's wall clock while the device parity run holds Vitro's ([VitroClock]): Vitro writes the instant into the
 * page ([WebIslandCardView.heldClockScript]), so the page never asks for it. The run's extension used to, with a
 * synchronous request through the island server, which queued behind the card scripts every island page of the screen
 * had preloaded and held each page at its first line for seconds (CI's `b120`, 2026-12-02: its two wide Mushroom lock
 * islands drew neither lock icon). The page's script runs under node ([IslandNode]: skipped on a desk without node,
 * failed on CI).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IslandHeldClockTest {

    @After
    fun runAgain() = VitroClock.reset()

    private fun ctx() = VitroCardContext(
        context = RuntimeEnvironment.getApplication(),
        haBase = "http://homeassistant.local:8123",
        store = EntityStore(),
        theme = ThemeResolver.resolve(ThemeCatalog(), false),
        resources = listOf(LovelaceResource("/hacsfiles/lovelace-mushroom/mushroom.js", "module")),
        accessToken = { "made-up-token" },
        callService = { _, _, _, _ -> },
        navigate = {},
        openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { _, _ -> {} },
    )

    private val card = LovelaceParser.parseCard(JSONObject("""{"type": "custom:mushroom-lock-card", "entity": "lock.front_door"}"""))

    @Test
    fun aHeldClockIsThePagesFirstScriptWithTheInstantInIt() {
        VitroClock.freeze(AT)
        val html = WebIslandCardView.buildIslandHtml(ctx(), card)
        val call = html.indexOf("vitroHoldClock(window, $AT);")
        assertTrue("the instant is in the page", call > 0)
        // Before anything else the page runs: the viewport, the storage seed, HA's stand-ins, the bridge and the card.
        val firstScript = html.indexOf("<script")
        assertTrue("the first script holds the clock", firstScript in 0 until call && html.indexOf("</script>", firstScript) > call)
        assertTrue("before the viewport", call < html.indexOf("vitroHostViewport(window, "))
        assertTrue("before the card's script", call < html.indexOf("/hacsfiles/lovelace-mushroom/mushroom.js"))
        // Nothing in the page asks for the instant.
        assertFalse(html.contains("vitro-parity/held"))
    }

    @Test
    fun aHeldScreenStartsItsPagesAtTheInstantAndVitroWhereTheirTimersReadIt() {
        // DeviceParityRun holds each screen with VitroClock.hold: the island page's clock starts at the instant, as HA's
        // page's does, and Vitro's own cards read the end of its second, where every page's setInterval tick reads it
        // (#1297: a media player's position on its timer, the same on every side).
        VitroClock.hold(AT)
        assertEquals(AT + VitroClock.HELD_TICK_MS, VitroClock.now())
        assertEquals(AT, VitroClock.instant())
        assertEquals(999L, VitroClock.HELD_TICK_MS)
        assertTrue(WebIslandCardView.buildIslandHtml(ctx(), card).contains("vitroHoldClock(window, $AT);"))
        // reset() lets both go.
        VitroClock.reset()
        assertFalse(VitroClock.isFrozen)
        assertTrue(kotlin.math.abs(VitroClock.instant() - System.currentTimeMillis()) < 60_000)
    }

    @Test
    fun aClockThatRunsWritesNothing() {
        val html = WebIslandCardView.buildIslandHtml(ctx(), card)
        assertFalse(html.contains("vitroHoldClock"))
        assertEquals("", WebIslandCardView.heldClockScript())
    }

    @Test
    fun thePageReadsTheInstantAsHasPageDoes() {
        val node = IslandNode.require()
        val harness = File.createTempFile("island-held-clock", ".mjs")
        try {
            harness.writeText(WebIslandCardView.ISLAND_HELD_CLOCK_JS + HARNESS)
            val (code, out) = IslandNode.run(node, listOf("--test", harness.path))
            assertEquals(out, 0, code)
        } finally {
            harness.delete()
        }
    }

    private companion object {
        /** A made-up instant: a whole second, as device.mjs holds the fake's. */
        const val AT = 1794500880000L

        /** node:test cases for `vitroHoldClock`, appended to it: each on a window of its own, with the real Date. */
        const val HARNESS = """
import { test } from 'node:test';
import assert from 'node:assert/strict';

const AT = 1794500880000;
const held = (at = AT) => { const win = { Date }; vitroHoldClock(win, at); return win.Date; };
const inInstant = (v) => v >= AT && v <= AT + 999;

test('new Date(), Date.now() and Date() read the instant', () => {
  const D = held();
  assert.ok(inInstant(D.now()));
  assert.ok(inInstant(new D().getTime()));
  assert.equal(new D().toISOString().slice(0, 20), new Date(AT).toISOString().slice(0, 20));
  assert.equal(new Date(D()).getTime(), AT);
});

test('each read is 1 ms after the one before, up to 999 ms: the second never changes', () => {
  const D = held();
  const a = D.now();
  assert.equal(D.now(), a + 1);
  let t = 0;
  for (let i = 0; i < 5000; i++) t = D.now();
  assert.equal(t, AT + 999);
  assert.equal(new D().getSeconds(), new Date(AT).getSeconds());
});

test('only the wall clock: dates with arguments, parse, UTC and subclasses are the real ones', () => {
  const D = held();
  assert.equal(new D(0).getTime(), 0);
  assert.equal(new D('2020-01-01T00:00:00Z').getTime(), Date.UTC(2020, 0, 1));
  assert.equal(D.parse('2020-01-01T00:00:00Z'), Date.UTC(2020, 0, 1));
  assert.equal(D.UTC(2020, 0, 1), Date.UTC(2020, 0, 1));
  assert.ok(new D() instanceof Date && new D(5) instanceof D);
  assert.equal(D.name, 'Date');
  class Sub extends D { tag() { return 'd'; } }
  const s = new Sub();
  assert.equal(s.tag(), 'd');
  assert.ok(inInstant(s.getTime()));
});

// A playing media player's timer (mini-media-player's trackProgress): its position, on a setInterval tick.
const ticking = (at = AT) => {
  const ticks = [];
  const win = { Date, setInterval: (fn, ms) => { ticks.push(fn); return ticks.length; } };
  vitroHoldClock(win, at);
  return { D: win.Date, win, ticks };
};

test("a timer's tick reads the end of the instant's second, and counts no read", () => {
  // HA's page reads its clock about ten times a second, this page far less: on a creeping clock mini-media-player's bar
  // at 498 px stood a few device px apart on the two sides, and moved on HA's (#1297). Every tick reads AT + 999.
  const { D, win, ticks } = ticking();
  const positions = [];
  win.setInterval(() => positions.push(92 + (D.now() - (AT - 60000)) / 1000), 1000);
  const before = D.now();
  for (let i = 0; i < 4; i++) {
    for (let r = 0; r < 300; r++) D.now();
    ticks.forEach((t) => t());
  }
  assert.deepEqual(positions, [152.999, 152.999, 152.999, 152.999]);
  // The reads outside a tick went on from where they were: 1200 of them, to 999 ms on.
  assert.equal(D.now(), AT + 999);
  assert.ok(before < AT + 999);
  // A tick alone counts nothing.
  const fresh = ticking();
  const a = fresh.D.now();
  fresh.win.setInterval(() => fresh.D.now(), 1000);
  for (let i = 0; i < 50; i++) fresh.ticks.forEach((t) => t());
  assert.equal(fresh.D.now(), a + 1);
});

test("a timer's own this and arguments, its id and a string timer are the page's", () => {
  const { win, ticks } = ticking();
  const id = win.setInterval(function (x, y) { this.seen = [x, y]; }, 1000, 'x', 'y');
  assert.equal(id, 1);
  const self = {};
  ticks[0].call(self, 'x', 'y');
  assert.deepEqual(self.seen, ['x', 'y']);
  assert.equal(win.setInterval('0', 1000), 2);
  assert.equal(ticks[1], '0');
});

test('no instant, or a bad one: the page keeps its own clock', () => {
  for (const at of [0, -1, NaN, Infinity, '1794500880000', undefined, null]) {
    const win = { Date };
    vitroHoldClock(win, at);
    assert.equal(win.Date, Date, String(at));
  }
});
"""
    }
}

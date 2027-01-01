/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.scripts

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The real engine, built for this computer: what a script gets, what it doesn't, and its limits. */
class NativeEngineTest {
    private val home = TestHome(mapOf("light.a" to "on", "light.b" to "off"))
    private var engine = open()

    private fun open(memory: Long = 16L shl 20) = NativeEngine(memory) { e ->
        object : EngineHome {
            override fun state(id: ByteArray) = home.state(id.decodeToString())
            override fun all() = home.ids().all { e.put(it.toByteArray(), home.state(it)) }
        }
    }.also { assertTrue(it.space("test".toByteArray(), TEST_SPACE)) }

    @After fun close() = engine.close()

    private fun run(script: String, reader: Int = 1, ms: Int = 50): Answer {
        val out = arrayOfNulls<ByteArray>(2)
        val status = engine.call("test".toByteArray(), "run".toByteArray(), reader, args(script), ms, out)
        return Answer(Ending.entries[status], out[0]?.decodeToString(), out[1]?.decodeToString()?.trim()?.split('\n').orEmpty())
    }

    private fun assertAnswer(text: String, script: String) = run(script).let { assertEquals(script, Ending.OK to text, it.ending to it.text) }

    @Test fun `a script reads the states it names, and each is asked for once`() {
        val first = run("return states['light.a'].state + states['light.b'].state + states['light.c']")
        assertEquals("onoffundefined", first.text)
        assertEquals(listOf("light.a", "light.b", "light.c"), first.reads)
        home.asked.clear()
        assertEquals("nothing it read before is told again", emptyList<String>(), run("return states['light.a'].state").reads)
        assertEquals("another reader reads for itself", listOf("light.a"), run("return states['light.a'].state", reader = 2).reads)
        assertEquals(emptySet<String>(), home.asked)
        assertAnswer("Lämp 💡", "return states['light.a'].attributes.name")
    }

    @Test fun `every state there is, in the home's order`() {
        run("return states['light.b'].state") // one that is there already doesn't come first
        assertAnswer("""["light.a","light.b"]""", "return Object.keys(states)")
        assertAnswer("2", "return Object.values(states).filter((s) => s.entity_id.startsWith('light.')).length")
        assertEquals("looking at the names alone reads none of them", listOf("*"), run("return Object.keys(states).length", reader = 3).reads)
    }

    @Test fun `a script changes nothing of the home`() {
        assertAnswer("on", "states['light.a'] = { state: 'x' }; delete states['light.b']; return states['light.a'].state")
        assertAnswer("off", "return states['light.b'].state")
    }

    @Test fun `what a browser has and this engine hasn't sends the script there, caught or not`() {
        val page = listOf("window", "document", "location.href", "localStorage", "fetch('/')", "new XMLHttpRequest()", "new WebSocket('ws://a')", "setTimeout(() => 1)",
            "setInterval", "requestAnimationFrame", "navigator.userAgent", "customElements", "Intl", "indexedDB", "crypto", "performance.now()", "require('fs')", "process.env",
            "std", "os", "WebAssembly", "Uint8Array", "SharedArrayBuffer", "Atomics", "Proxy", "WeakRef", "globalThis", "self", "top", "parent", "aCardsOwnGlobal",
            "Function('return this')().document")
        for (name in page) for (script in listOf("return $name", "try { $name } catch (e) { } return 1", "return typeof ($name)")) {
            assertEquals(script, Ending.LEFT to "page", run(script).let { it.ending to it.text })
        }
        for (script in listOf("return (1.5).toLocaleString()", "return new Date(0).toLocaleTimeString('de')", "return 'a'.localeCompare('b')")) {
            assertEquals(script, Ending.LEFT to "locale", run(script).let { it.ending to it.text })
        }
        assertEquals("what the last match left is a browser's too", Ending.LEFT to "regexp", run("/a(.)/.exec('ab'); return RegExp.\$1").let { it.ending to it.text })
        for (script in listOf("return hass.callService('light', 'turn_on')", "return hass.auth", "return 'connection' in hass", "return Object.keys(hass)", "return { ...hass }",
            "return JSON.stringify(hass)")) {
            assertEquals(script, Ending.LEFT to "hass", run(script).let { it.ending to it.text })
        }
        assertEquals("a module has nowhere to come from", "[object Promise]", run("return import('/local/a.js') + ''").text)
    }

    @Test fun `a script that doesn't end is ended, and the next one runs`() {
        for (script in listOf("for (;;);", "try { for (;;); } catch (e) { } return 1", "return /(a+)+$/.test('a'.repeat(40) + 'b')", "return [3, 2, 1].sort(() => { for (;;); })",
            "return 'x'.replace(/x/, () => { while (true); })")) {
            assertEquals(script, Ending.TIME, run(script).ending)
            assertFalse(engine.spent)
            assertAnswer("2", "return 1 + 1")
        }
        assertAnswer("threw RangeError", "const f = () => f() + 1; return f()")
    }

    @Test fun `a script that puts work off forever spends its engine, for it would go on in the next`() {
        val ending = run("const f = () => Promise.resolve().then(f); f(); return 1").ending
        assertTrue("$ending", ending == Ending.TIME || ending == Ending.MEMORY) // a fast computer fills the memory first
        assertTrue(engine.spent)
    }

    @Test fun `a script that takes all the memory spends its engine, even if it catches that`() {
        for (script in listOf("const a = []; for (;;) a.push('x'.repeat(1000) + a.length)", "try { 'x'.repeat(5e7) + 'y' } catch (e) { } return 1",
            "let s = 'x'; for (;;) s += s", "return new Array(3e7).fill(0).length")) {
            assertEquals(script, Ending.MEMORY, run(script, ms = 5_000).ending)
            assertTrue(engine.spent)
            engine.close()
            engine = open()
        }
        assertTrue("what's held stays small: ${engine.bytes}", engine.bytes < 400_000)
    }

    @Test fun `many runs of many readers hold no more than the first`() {
        fun round() = repeat(200) { run("const o = {}; for (const s of Object.values(states)) o[s.entity_id] = [s.state, /o(.)/.exec(s.state)]; return JSON.stringify(o).length", reader = it) }
        round()
        val held = engine.bytes
        repeat(20) { round() }
        assertTrue("$held, then ${engine.bytes}", engine.bytes < held + 200_000)
        repeat(200) { engine.forget(it) }
        assertTrue(engine.bytes < held)
    }

    @Test fun `an answer too long to send is none`() {
        assertEquals(Ending.LEFT to "size", run("return 'x'.repeat(70000)").let { it.ending to it.text })
    }

    @Test fun `this computer's time zone is the script's`() {
        val at = java.util.TimeZone.getDefault().getOffset(1_790_000_000_000L) / -60_000
        assertAnswer(if (at == 0) "0" else "$at", "return new Date(1790000000000).getTimezoneOffset() + 0")
    }
}

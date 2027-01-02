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

    @Test fun `what every script shares stays as it is, and one that tries to change it needs a browser`() {
        for (script in listOf("JSON.stringify = () => 'bad'", "Array.prototype.map = () => { for (;;); }", "states['light.a'].state = 'bad'", "states['light.a'].attributes.list = 1",
            "Object.defineProperty(Object.prototype, 'x', { value: 1 })", "Object.setPrototypeOf(states, {})")) {
            assertEquals(script, Ending.LEFT to "shared", run(script, reader = 2).let { it.ending to it.text })
        }
        assertEquals("a name it declares would stand in front of the built-in one", Ending.LEFT to "eval", run("(0, eval)('let JSON = 1')").let { it.ending to it.text })
        assertAnswer("on[2]undefined", "return states['light.a'].state + JSON.stringify([1].map((x) => x + 1)) + ({}).x")
        // A script's own objects may have a name of their own for what every object has.
        assertAnswer("mine N p", "const o = {}; o.toString = () => 'mine'; const e = new Error(); e.name = 'N'; function P() {} P.prototype.toString = () => 'p'; return [o, e.name, new P()].join(' ')")
    }

    @Test fun `a list of reads too long to send sends the script to a browser`() {
        assertEquals(Ending.LEFT to "size", run("for (let i = 0; i < 9000; i++) states['sensor.number_' + i]; return 1").let { it.ending to it.text })
        home.asked.clear()
        assertAnswer("undefined", "return states['a.' + 'q'.repeat(5000)]") // longer than any id
        assertEquals(emptySet<String>(), home.asked)
        assertEquals("after all of them no id says more", listOf("*"), run("let n = 0; for (const id of Object.keys(states)) n += states[id].state.length; return n", reader = 7).reads)
    }

    @Test fun `nothing of a script stays on anything it can reach, and ids it makes up aren't kept`() {
        run("return states['light.a'].state")
        val held = engine.bytes
        for (script in listOf(
            "anonymous.k = ['x']; return 1", "anonymous.prototype.k = 1; return 1", "const g = Object.getOwnPropertyDescriptor(states['light.a'], 'context').get; g.k = 1; return 1",
            "const c = Object.getOwnPropertyDescriptor((function () { return arguments })(), 'callee').get; c.k = 1; return 1",
        )) assertEquals(script, Ending.LEFT to "shared", run(script).let { it.ending to it.text })
        repeat(20) { assertAnswer("0", "let n = 0; for (let i = 0; i < 500; i++) if (('a.' + Math.random() + 'z'.repeat(200)) in states) n++; return n") }
        assertTrue("$held, then ${engine.bytes}", engine.bytes < held + 20_000)
    }

    @Test fun `a state too deep to hold sends its readers to a browser, before and after a change`() {
        fun deep(n: Int) = """{"entity_id":"light.a","state":"on","attributes":{"x":${"[".repeat(n)}1${"]".repeat(n)}}}""".toByteArray()
        assertAnswer("1", "return Object.values(states).filter((s) => s.state === 'on').length")
        engine.put("light.a".toByteArray(), deep(50))
        assertAnswer("on", "return states['light.a'].state")
        engine.put("light.a".toByteArray(), deep(100))
        for (script in listOf("return states['light.a'].state", "return states['light.a']?.attributes.x", "return Object.values(states).filter((s) => s.state === 'on').length")) {
            assertEquals(script, Ending.LEFT to "withheld", run(script).let { it.ending to it.text })
        }
        assertAnswer("off", "return states['light.b'].state")
        engine.put("light.a".toByteArray(), deep(1))
        assertAnswer("on", "return states['light.a'].state")
    }

    @Test fun `a home of thousands fits with room to spare`() {
        repeat(8_000) { home.states["sensor.room_${it / 50}_device_$it"] = "${it % 40}.${it % 10}" }
        assertEquals("8002", run("return Object.values(states).filter((s) => s.attributes.name).length", ms = 2_000).text)
        assertTrue("${engine.bytes}", engine.bytes < 6_000_000)
    }

    @Test fun `nothing of a script stays after its run`() {
        run("return 1")
        val held = engine.bytes
        repeat(100) { assertAnswer("20", "const k = []; for (let i = 0; i < 20; i++) k.push('y'.repeat(50000) + i); return k.length") }
        assertTrue("$held, then ${engine.bytes}", engine.bytes < held + 20_000)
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
        run("const a = []; try { for (;;) a.push('x'.repeat(1000) + a.length) } catch (e) { } return 1", ms = 5_000)
        assertTrue(engine.spent)
        engine.close()
        engine = open()
        for (script in listOf("const a = []; for (;;) a.push('x'.repeat(1000) + a.length)", "try { 'x'.repeat(5e7) + 'y' } catch (e) { } return 1",
            "let s = 'x'; for (;;) s += s", "return new Array(3e7).fill(0).length")) {
            assertEquals(script, Ending.MEMORY, run(script, ms = 5_000).ending)
            // A size past what it can count fails before it asks for any memory, which leaves the engine as it was.
            if (!engine.spent) assertAnswer("2", "return 1 + 1")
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

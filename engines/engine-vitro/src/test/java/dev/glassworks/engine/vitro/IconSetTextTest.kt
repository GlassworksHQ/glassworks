/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.icons.IconSetText
import dev.glassworks.engine.vitro.icons.SetIcon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory

/** Reading an icon set's script (#3350): made-up icons in the layouts the real sets have, then texts made to break it. */
class IconSetTextTest {
    private fun find(text: String, names: Set<String>, prefix: String = "") = IconSetText.read(text.reader(), setOf(prefix), names)!!
    private fun registers(text: String, prefix: String) = (prefix in find(text, emptySet(), prefix).registers)
    private fun icon(text: String, name: String = "a") = find(text, setOf(name)).icons[name]
    private fun box(path: String, w: Float = 24f, h: Float = w, x: Float = 0f, y: Float = 0f) = SetIcon(path, x, y, w, h)

    // ---- the layouts

    @Test fun aListOfABoxAndAPath() {
        // custom-brand-icons: a file by itself, a comma after the last entry.
        val text = "export default {\n  \"one\":[0,0,24,24,\"M1 1h2z\"],\n  \"tv-2\":[0, -1, 40.5, 20, \"m1,1 l.5-3Z\"],\n};\n"
        val found = find(text, setOf("one", "tv-2", "none"))
        assertEquals(mapOf("one" to box("M1 1h2z"), "tv-2" to box("m1,1 l.5-3Z", 40.5f, 20f, 0f, -1f)), found.icons)
        assertTrue(found.files.isEmpty())
    }

    @Test fun anObjectWithAPath() {
        // hass-hue-icons: `path` unquoted. Others: quoted, after its keywords, or with a viewBox.
        val text = """const ICONS_MAP = {
            "bulb":{
                path:"M2 2h1z",
                keywords:["light", "lamp"]
            },
            "quoted": { "keywords": [], "path": "M3 3h1z" },
            'single': {'path': 'M4 4h1z', 'viewBox': '0 0 123 100'}, bare: {path: "M5 5h1z", viewBox: "-1,-1,26,26"}
        };"""
        assertEquals(
            mapOf("bulb" to box("M2 2h1z"), "quoted" to box("M3 3h1z"), "single" to box("M4 4h1z", 123f, 100f), "bare" to box("M5 5h1z", 26f, 26f, -1f, -1f)),
            find(text, setOf("bulb", "quoted", "single", "bare")).icons,
        )
    }

    @Test fun aSetInSeveralFiles() {
        val text = """var CHUNKS = ["set-0.js?v=5caa","set-1.js?v=76"]; var MANIFEST = {"a":0,"b":1,"gone":7};"""
        val found = find(text, setOf("a", "b", "gone", "none"))
        assertEquals(mapOf("a" to "set-0.js?v=5caa", "b" to "set-1.js?v=76"), found.files)
        assertTrue(found.icons.isEmpty())
        for (other in listOf("../set-0.js", "/set-0.js", "https://example.com/set-0.js", "//example.com/a.js", "set-0.css", ".js", "a.js#x", "a.js?u=//b"))
            assertTrue(other, find("""var C = ["$other"]; var M = {"a":0};""", setOf("a")).files.isEmpty())
    }

    @Test fun namesAreFoundWhateverTheirCase() {
        assertEquals(box("M1 1z"), icon("""{"Hydro-Qu\u00e9bec":[0,0,24,24,"M1 1z"]}""", "hydro-québec"))
        assertEquals(box("M1 1z"), icon("""{"ARD":[0,0,24,24,"M1 1z"]}""", "ard"))
    }

    @Test fun whichSetAScriptRegisters() {
        for (text in listOf(
            """window.customIcons["phu"] = { getIcon };""", "window.customIcons.phu = x", "window.customIconsets['phu']=y",
            "window.customIcons = window.customIcons || {};\nwindow.customIcons [ \"phu\" ] = z",
        )) assertTrue(text, registers(text, "phu"))
        for (text in listOf("", "customIcons", "customIcons[", "customIcons[NAME] = x", """customIcons["phux"]""", "customIcons.ph", """icons["phu"]""", "// phu"))
            assertFalse(text, registers(text, "phu"))
        assertEquals("two in one", setOf("phu", "hue"), IconSetText.read("customIcons.phu=1;customIconsets[\"HUE\"]=2;customIcons.bha=3".reader(), setOf("phu", "hue", "tc"), emptySet())!!.registers)
        assertFalse("another word", registers("mycustomIcons.phu", "phu"))
    }

    // ---- what isn't read

    @Test fun anotherShapeIsntRead() {
        for (text in listOf(
            """{"a": "M1 1z"}""", """{"a": getIcon("M1 1z")}""", """{"a": [0,0,24,"M1 1z"]}""", """{"a": [0,0,24,24,24,"M1 1z"]}""",
            """{"a": {svg: "M1 1z"}}""", """{"a": {path: P1}}""", """{"a": {icon: {path: "M1 1z"}}}""", """{"a": {...b, path: "M1 1z"}}""", """{"a" "M1 1z"}""",
            """x ? "a" : "b" """, """{"b": [0,0,24,24,"M1 1z"]}""", """{"a": `M1 1z`}""", """{"a": {path: "M1 1" + "z"}}""",
        )) assertNull(text, icon(text))
    }

    @Test fun twoTonesAndBoxesThatArentOneArentRead() {
        assertNull(icon("""{"a": {path: "M1 1z", secondaryPath: "M2 2z"}}"""))
        assertNull(icon("""{"a": [0,0,24,24,"M1 1z","M2 2z"]}"""))
        assertEquals(box("M1 1z"), icon("""{"a": {path: "M1 1z", secondaryPath: ""}}"""))
        for (b in listOf("0 0 0 24", "0 0 24 -1", "0 0 24", "0 0 24 24 24", "0 0 NaN 24", "0 0 Infinity 24", "0 0 1e30 24", "a b c d", ""))
            assertNull(b, icon("""{"a": {path: "M1 1z", viewBox: "$b"}}"""))
        assertNull(icon("""{"a": [0,0,0,0,"M1 1z"]}"""))
        assertNull(icon("""{"a": [0,0,1e99,24,"M1 1z"]}"""))
    }

    @Test fun onlyAPathIsAPath() {
        for (d in listOf("", " ", "1 1", "z", "M1 1 <script>", "M1 1;alert(1)", "url(#a)", "M1 1\\u0000z", "M1\\x31z", "javascript:M")) assertNull(d, icon("""{"a": {path: "$d"}}"""))
        assertEquals("M1 1 h2 z", icon("""{"a": {path: " M1 1\u0020h2\nz"}}""")?.path)
    }

    // ---- broken texts

    @Test(timeout = 20_000) fun aTextCutOffAnywhereIsReadUpToThere() {
        val text = """window.customIcons["set"]=1; var C=["f-0.js"]; var M={"a":0}; var I = {"b":[0,0,24,24,"M1 1h2z"],"c":{"keywords":["x\u00e9"],"path":"M3 3z","viewBox":"0 0 9 9"}}"""
        val names = setOf("a", "b", "c")
        val whole = find(text, names)
        assertEquals(setOf("b", "c"), whole.icons.keys)
        assertEquals(mapOf("a" to "f-0.js"), whole.files)
        for (end in text.indices) {
            val part = text.substring(0, end)
            for ((name, icon) in find(part, names).icons) assertEquals("cut at $end", whole.icons[name], icon)
            registers(part, "set")
            find(text.substring(end), names)
        }
    }

    @Test fun aStrayQuoteDoesntMisleadTheRest() {
        // On one line, as a bundler writes it: a comment's apostrophe, a pattern with a quote, a quote never closed.
        val entry = """"a":[0,0,24,24,"M1 1z"]"""
        for (before in listOf("/* doesn't */", "/[\"']/.test(x);", "`it's`;", "'", "\"", "\\\"", "'\"'\"'")) assertEquals(before, box("M1 1z"), icon("$before var I={$entry}"))
        // The name as a text's content, or as part of a longer one, isn't the entry.
        assertEquals(box("M1 1z"), icon("""{"k":["a"],"b-a":[0,0,24,24,"M9 9z"],"a b":1,$entry}"""))
        assertEquals("the first that can be read", box("M1 1z"), icon("""{"a":"text","a":{x:1},$entry}"""))
    }

    // ---- hostile texts: each looked at in a moment, none with a crash

    private fun filled(piece: String, after: String = "", length: Int = IconSetText.MAX_TEXT) = piece.repeat((length - after.length) / piece.length) + after

    @Test(timeout = 150_000) fun aHugeTextOfOneThingTakesNoTimeToSpeakOf() {
        val names = (0 until 500).map { "n$it" }.toSet() + "a"
        for (piece in listOf(
            "[", "{", "\"", "'", "\\", "\"a", "\"a\"", "\"a\":", "\"a\":{", "\"a\":[", "a:", "a:{", "\"a\" ", " ", "\n", "x", "\"a\":[0,0,24,24,\"", "\"a\":{path:\"M",
            "\"a\":{path:\"M1 1\",", "a:{a:{", "\"a\":{\"k\":[\"a\",", "[\"", "[\"f.js\"", "[\"f.js\",", "customIcons", "customIcons[\"", "customIcons[ ", "\\u0061", "\"\\u0061", "\"\\u", "0,", "9", "\"a\":0,",
        )) {
            val text = filled(piece)
            // What this thread worked: other builds on the machine don't count.
            val clock = ManagementFactory.getThreadMXBean()
            val start = clock.currentThreadCpuTime
            assertTrue(find(text, names, "zz").registers.isEmpty())
            val ms = (clock.currentThreadCpuTime - start) / 1_000_000
            assertTrue("${piece.take(20)}: $ms ms", ms < 5_000)
        }
    }

    @Test(timeout = 20_000) fun aNameWithManyBadEntriesIsGivenUp() {
        val long = "\"a\":{path:\"M" + "1 ".repeat(60_000) + "<\"},"
        assertNull(icon(filled(long, "\"a\":[0,0,24,24,\"M1 1z\"]")))
        assertEquals("a few are passed", box("M1 1z"), icon("\"a\":{path:\"<\"},".repeat(5) + "\"a\":[0,0,24,24,\"M1 1z\"]"))
    }

    @Test(timeout = 20_000) fun whatIsTooLongIsntTaken() {
        fun path(length: Int) = "M" + "1 ".repeat(length / 2) + "z"
        val most = path(IconSetText.MAX_PATH - 3)
        assertEquals(most, icon("""{"a":[0,0,24,24,"$most"]}""")?.path)
        assertNull(icon("""{"a":[0,0,24,24,"${path(IconSetText.MAX_PATH + 2)}"]}"""))
        val entry = """"a":[0,0,24,24,"M1 1z"]"""
        assertNull("a text over the limit", IconSetText.read((filled(" ", entry) + " ").reader(), emptySet(), setOf("a")))
        assertEquals("one at the limit", box("M1 1z"), icon(filled(" ", entry)))
        assertNull("no end of spaces", icon("\"a\"" + " ".repeat(100_000) + ":[0,0,24,24,\"M1 1z\"]"))
        assertNull("a box of a million digits", icon("{\"a\":[" + "9".repeat(1_000_000) + ",0,24,24,\"M1 1z\"]}"))
        val name = "n".repeat(5_000)
        assertNull("a name without end", icon("""{"$name":[0,0,24,24,"M1 1z"]}""", name))
        val manyFiles = (0..3_000).joinToString(",") { "\"f-$it.js\"" }
        assertEquals(mapOf("a" to "f-3.js"), find("""var C=[$manyFiles], M={"a":3,"b":2999,"c":99999}""", setOf("a", "b", "c")).files)
    }

    /** The text goes by in a window: an entry is read the same wherever the window's end falls on it, however it arrives. */
    @Test(timeout = 60_000) fun anEntryIsReadWhereverItLies() {
        val long = "M" + "1 ".repeat(IconSetText.MAX_PATH / 2 - 2) + "z"
        val tail = """bell:{path:"M9 9z"},"a":[0,0,24,24,"$long"],"b":{path:"M2 2z"};window.customIcons.set=1"""
        val step = IconSetText.MAX_ENTRY
        for (before in listOf(0, step - 200, step - 30, step - 3, step - 1, step, step + 1, step + 5, 2 * step - 60, 2 * step, 3 * step - 1)) {
            // "barbell" ends in "bell", which is only a name of its own when nothing comes before it.
            for (offset in 0..3) {
                val found = find(" ".repeat(before + offset) + "bar" + tail, setOf("a", "b", "bell"), "set")
                assertEquals("at ${before + offset}", mapOf("a" to box(long), "b" to box("M2 2z")), found.icons)
                assertEquals(setOf("set"), found.registers)
            }
        }
        // A few characters at a time, as a slow network brings them.
        val slowly = object : java.io.FilterReader(tail.reader()) {
            override fun read(b: CharArray, off: Int, len: Int) = super.read(b, off, minOf(len, 7))
        }
        assertEquals(setOf("a", "b", "bell"), IconSetText.read(slowly, setOf("set"), setOf("a", "b", "bell"))!!.icons.keys)
    }

    @Test(timeout = 60_000) fun noiseNeverThrows() {
        val random = java.util.Random(3350)
        val pieces = listOf("\"a\"", ":", "[", "]", "{", "}", ",", "0", "24", "\"M1 1z\"", "path", "viewBox", "\"", "'", "\\", "\\u", "\\u00e9", " ", "\n", "a", "customIcons", ".", "\"f.js\"", "\u0000", "\uD83D", "é")
        repeat(20_000) {
            val text = buildString { repeat(random.nextInt(40)) { append(pieces[random.nextInt(pieces.size)]) } }
            val found = find(text, setOf("a", "path", "é"))
            for (icon in found.icons.values) assertTrue(text, icon.path == "M1 1z" && icon.width > 0f && icon.height > 0f)
            registers(text, "a")
        }
    }
}

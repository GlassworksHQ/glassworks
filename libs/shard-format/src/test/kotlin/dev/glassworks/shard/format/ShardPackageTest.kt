/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.format

import dev.glassworks.shard.format.Packages.key
import dev.glassworks.shard.format.Packages.otherKey
import dev.glassworks.shard.format.ShardRefusal.Kind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class ShardPackageTest {
    private val dir = Packages.tempDir()

    private fun refused(kind: Kind, contains: String, block: () -> Unit): ShardRefusal {
        try {
            block()
        } catch (e: ShardRefusal) {
            assertEquals("${e.message}", kind, e.kind)
            assertTrue("'${e.message}' should say '$contains'", e.message!!.contains(contains))
            return e
        }
        fail("not refused; expected $kind ($contains)")
        throw AssertionError()
    }

    private val valid: File by lazy { Packages.write(dir) }

    @Test fun `a written package opens, with its manifest, key, files and languages`() {
        val p = ShardPackage.open(valid)
        assertEquals(Packages.manifest(), p.manifest)
        assertEquals(key.publicKey, p.publisher)
        assertEquals(listOf("classes.dex", "icon.svg", "manifest.json", "words/de.json", "words/en.json"), p.files.map { it.path })
        assertEquals(listOf("de", "en"), p.languages)
        assertEquals(p.publisher, ShardPackage.open(valid, expectedKey = key.publicKey).publisher)
        // The layout: the manifest first, SIGNATURE last.
        val names = Packages.read(valid).map { it.first }
        assertEquals("manifest.json", names.first())
        assertEquals("SIGNATURE", names.last())
    }

    @Test fun `the same files and key give the same bytes`() {
        val again = File(dir, "again").apply { mkdirs() }
        val second = Packages.write(again)
        assertArrayEquals(valid.readBytes(), second.readBytes())
    }

    // Extraction.

    @Test fun `extract writes every signed file, hashed again`() {
        val p = ShardPackage.open(valid)
        val into = File(dir, "x/hello")
        p.extract(valid, into)
        for (f in p.files) assertArrayEquals(f.path, Packages.read(valid).first { it.first == f.path }.second, File(into, f.path).readBytes())
        assertTrue(!File(into, "SIGNATURE").exists())
    }

    @Test fun `a copy changed after it was checked is refused, and nothing is left`() {
        val copy = File(dir, "copy.gwp").also { valid.copyTo(it) }
        val p = ShardPackage.open(copy)
        // Swapped for a tampered one between the check and the extraction.
        Packages.rewrite(valid, File(dir, "swap.gwp")) { n, b -> n to if (n == "classes.dex") b.copyOf().also { it[20] = (it[20] + 1).toByte() } else b }
            .copyTo(copy, overwrite = true)
        val into = File(dir, "x/swapped")
        refused(Kind.SIGNATURE, "classes.dex doesn't match its signed SHA-256") { p.extract(copy, into) }
        assertTrue(!into.exists())
    }

    @Test fun `extract never writes over a folder`() {
        val into = File(dir, "x/there").apply { mkdirs() }
        try {
            ShardPackage.open(valid).extract(valid, into)
            fail()
        } catch (e: java.io.IOException) {
            assertTrue(e !is ShardRefusal)
        }
    }

    // Tampering.

    @Test fun `a file changed after signing is refused`() {
        val tampered = Packages.rewrite(valid, File(dir, "tampered.gwp")) { n, b ->
            n to if (n == "classes.dex") b.copyOf().also { it[10] = (it[10] + 1).toByte() } else b
        }
        refused(Kind.SIGNATURE, "classes.dex doesn't match its signed SHA-256") { ShardPackage.open(tampered) }
    }

    @Test fun `a file of another size than signed is refused`() {
        val tampered = Packages.rewrite(valid, File(dir, "longer.gwp")) { n, b -> n to if (n == "classes.dex") b + 0 else b }
        refused(Kind.SIGNATURE, "classes.dex isn't the size SIGNATURE says") { ShardPackage.open(tampered) }
    }

    @Test fun `a manifest edited after signing is refused before it's read`() {
        val tampered = Packages.rewrite(valid, File(dir, "manifest.gwp")) { n, b ->
            n to if (n == "manifest.json") String(b).replace("\"speaker\"", "\"network\"").toByteArray() else b
        }
        refused(Kind.SIGNATURE, "manifest.json") { ShardPackage.open(tampered) }
    }

    @Test fun `a SIGNATURE whose hash line was edited no longer verifies`() {
        val tampered = Packages.rewrite(valid, File(dir, "sig.gwp")) { n, b ->
            n to if (n == "SIGNATURE") {
                val text = String(b, Charsets.US_ASCII)
                val line = text.lines().first { it.endsWith(" classes.dex") }
                val hash = line.split(' ')[2]
                text.replace(hash, hash.reversed()).toByteArray(Charsets.US_ASCII)
            } else b
        }
        refused(Kind.SIGNATURE, "the signatures don't verify") { ShardPackage.open(tampered) }
    }

    @Test fun `a file added after signing is refused`() {
        val added = Packages.rewrite(valid, File(dir, "added.gwp")) { n, b -> n to b }.let { f ->
            Packages.zip(File(dir, "added2.gwp"), Packages.read(f) + ("words/fr.json" to """{ "hello.title": "Salut" }""".toByteArray()))
        }
        refused(Kind.SIGNATURE, "words/fr.json isn't signed") { ShardPackage.open(added) }
    }

    @Test fun `a signed file removed is refused`() {
        val dropped = Packages.rewrite(valid, File(dir, "dropped.gwp")) { n, b -> if (n == "words/de.json") null else n to b }
        refused(Kind.SIGNATURE, "words/de.json is signed but missing") { ShardPackage.open(dropped) }
    }

    // Keys.

    @Test fun `a package from another key than expected is refused`() {
        val e = refused(Kind.WRONG_KEY, "signed by key") { ShardPackage.open(valid, expectedKey = otherKey.publicKey) }
        assertTrue(e.message!!.contains(key.publicKey.fingerprint))
    }

    @Test fun `signatures checked against another key than SIGNATURE names don't verify`() {
        // Someone swaps in their own key line, keeping the original signatures.
        val swapped = Packages.rewrite(valid, File(dir, "swapped.gwp")) { n, b ->
            n to if (n == "SIGNATURE") String(b).replace(key.publicKey.toString(), otherKey.publicKey.toString()).toByteArray() else b
        }
        refused(Kind.SIGNATURE, "the signatures don't verify") { ShardPackage.open(swapped) }
    }

    @Test fun `a package signed again by another key opens as that key's`() {
        val other = File(dir, "other").apply { mkdirs() }
        val p = ShardPackage.open(Packages.write(other, key = otherKey))
        assertEquals(otherKey.publicKey, p.publisher)
    }

    // ABIs.

    @Test fun `abis must name exactly the lib folders`() {
        val so = mapOf("lib/arm64-v8a/libhello.so" to byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
        refused(Kind.ABI, "armeabi-v7a, but lib/ has no folder for it") {
            Packages.write(File(dir, "a").apply { mkdirs() }, Packages.manifest(abis = listOf("arm64-v8a", "armeabi-v7a")), so)
        }
        refused(Kind.ABI, "lib/ has arm64-v8a, which manifest.json's abis don't name") {
            Packages.write(File(dir, "b").apply { mkdirs() }, Packages.manifest(abis = emptyList()), so)
        }
        val ok = ShardPackage.open(Packages.write(File(dir, "c").apply { mkdirs() }, Packages.manifest(abis = listOf("arm64-v8a")), so))
        assertEquals(listOf("lib/arm64-v8a/libhello.so"), ok.nativeLibraries("arm64-v8a").map { it.path })
    }

    @Test fun `a panel without one of the shard's ABIs can't install it, and a shard without native code installs anywhere`() {
        val so = mapOf("lib/arm64-v8a/libhello.so" to byteArrayOf(1, 2, 3))
        val native = ShardPackage.open(Packages.write(File(dir, "n").apply { mkdirs() }, Packages.manifest(abis = listOf("arm64-v8a")), so))
        val s1 = ShardPanel(apiVersion = 1, appVersion = "1.2.0", sdkInt = 27, abi = "armeabi-v7a")
        val refusal = native.installableOn(s1)
        assertEquals(Kind.ABI, refusal?.kind)
        assertTrue(refusal!!.message!!.contains("not for this panel's armeabi-v7a"))
        assertNull(native.installableOn(ShardPanel(1, "1.2.0", 30, "arm64-v8a")))
        assertNull(ShardPackage.open(valid).installableOn(s1))
    }

    @Test fun `a panel with an older SDK, Glassworks or Android can't install it`() {
        val p = ShardPackage.open(valid) // apiVersion 1, minApp 1.2.0, minSdk 26
        assertEquals(Kind.API_VERSION, p.installableOn(ShardPanel(0, "1.2.0", 30, "arm64-v8a"))?.kind)
        assertEquals(Kind.APP_VERSION, p.installableOn(ShardPanel(1, "1.1.4", 30, "arm64-v8a"))?.kind)
        assertNull(p.installableOn(ShardPanel(1, "1.2.0-beta.3", 30, "arm64-v8a")))
        assertEquals(Kind.ANDROID_VERSION, p.installableOn(ShardPanel(1, "1.2.0", 25, "arm64-v8a"))?.kind)
    }

    @Test fun `a shard for a newer SDK than this module knows opens, and today's panel says it needs a newer one`() {
        val m = Packages.manifest()
        val future = ShardManifest(m.id, m.name, m.version, m.publisher, m.main, ShardManifest.API_VERSION + 1, m.minApp, m.minSdk, m.abis, m.uses)
        val p = ShardPackage.open(Packages.write(File(dir, "future").apply { mkdirs() }, future))
        val refusal = p.installableOn(ShardPanel(ShardManifest.API_VERSION, "1.2.0", 30, "arm64-v8a"))
        assertEquals(Kind.API_VERSION, refusal?.kind)
    }

    // Paths.

    @Test fun `a path that climbs out of the package is refused`() {
        for (evil in listOf("../evil.so", "lib/arm64-v8a/../../evil", "/etc/evil", "words\\..\\evil.json", "./classes.dex", "words//en.json")) {
            val zip = Packages.zip(File(dir, "evil.gwp"), Packages.read(valid) + (evil to byteArrayOf(1)))
            refused(Kind.LAYOUT, "$evil points outside the package") { ShardPackage.open(zip) }
        }
    }

    @Test fun `a file outside the layout is refused`() {
        for (odd in listOf("assets/.hidden", "assets/-x", "res/layout.xml", "lib/mips/libx.so", "lib/arm64-v8a/x.so", "lib/arm64-v8a/sub/libx.so", "words/English.json", "classes1.dex", "AndroidManifest.xml")) {
            val zip = Packages.zip(File(dir, "odd.gwp"), Packages.read(valid) + (odd to byteArrayOf(1)))
            refused(Kind.LAYOUT, "$odd isn't part of a shard's layout") { ShardPackage.open(zip) }
        }
        refused(Kind.LAYOUT, "isn't part of a shard's layout") {
            ShardPackageWriter.write(File(dir, "w.gwp"), Packages.manifest(), Packages.files(dir, mapOf("res/x.png" to byteArrayOf(1))), key)
        }
    }

    // Assets.

    @Test fun `assets are packed, signed and extracted like every other file`() {
        val wave = ByteArray(300) { it.toByte() }
        val zip = Packages.write(File(dir, "assets").apply { mkdirs() }, extra = mapOf("assets/wave.png" to wave, "assets/sounds/chime-1.ogg" to byteArrayOf(1, 2)))
        val p = ShardPackage.open(zip)
        assertEquals(listOf("assets/sounds/chime-1.ogg", "assets/wave.png"), p.assets.map { it.path })
        val into = File(dir, "assets-out/hello")
        p.extract(zip, into)
        assertArrayEquals(wave, File(into, "assets/wave.png").readBytes())
    }

    @Test fun `an asset path follows the rules`() {
        for (good in listOf("wave.png", "_x", "a/b/c/d/e/f/g/h.txt", "Images/Wave-2.PNG", "x".repeat(ShardPackage.MAX_ASSET_PATH))) {
            assertTrue(good, ShardPackage.isAssetPath(good))
        }
        for (bad in listOf("", "/wave.png", "a//b", "a/", "../x", "./x", ".x", "a/..", "-x", "a b", "a\\b", "é.png", "a/b/c/d/e/f/g/h/i.txt", "x".repeat(ShardPackage.MAX_ASSET_PATH + 1))) {
            assertTrue(bad, !ShardPackage.isAssetPath(bad))
        }
    }

    @Test fun `assets that differ only in case, or a file where a folder is, are refused`() {
        val case = Packages.zip(File(dir, "case.gwp"), Packages.read(valid) + ("assets/Wave.png" to byteArrayOf(1)) + ("assets/wave.png" to byteArrayOf(2)))
        refused(Kind.LAYOUT, "assets/Wave.png and assets/wave.png differ only in case") { ShardPackage.open(case) }
        val folder = Packages.zip(File(dir, "folder.gwp"), Packages.read(valid) + ("assets/a" to byteArrayOf(1)) + ("assets/A/b.png" to byteArrayOf(2)))
        refused(Kind.LAYOUT, "assets/a is a file, but assets/A/b.png puts a folder there") { ShardPackage.open(folder) }
    }

    @Test fun `assets over the cap are refused`() {
        refused(Kind.TOO_LARGE, "the assets add up to more than 16 MB") {
            ShardPackage.checkAssets(mapOf("assets/a.bin" to ShardPackage.MAX_ASSETS, "assets/b.bin" to 1L))
        }
        ShardPackage.checkAssets(mapOf("assets/a.bin" to ShardPackage.MAX_ASSETS - 1, "assets/b.bin" to 1L))
        val big = Packages.zip(File(dir, "big.gwp"), Packages.read(valid) + ("assets/a.bin" to ByteArray(ShardPackage.MAX_ASSETS.toInt() + 1)))
        refused(Kind.TOO_LARGE, "the assets add up to more than 16 MB") { ShardPackage.open(big) }
    }

    @Test fun `a required file missing is refused`() {
        for (required in listOf("SIGNATURE", "manifest.json", "classes.dex", "icon.svg", "words/en.json")) {
            val zip = Packages.rewrite(valid, File(dir, "missing.gwp")) { n, b -> if (n == required) null else n to b }
            refused(Kind.LAYOUT, "no $required") { ShardPackage.open(zip) }
        }
    }

    // Zip structure.

    @Test fun `a link, a directory, a name twice or no zip at all is refused`() {
        val link = Packages.rewrite(valid, File(dir, "link.gwp")) { n, b -> n to b }
        Packages.setUnixMode(link, "icon.svg", 0xA1FF) // S_IFLNK | 0777
        refused(Kind.ZIP, "icon.svg is a link") { ShardPackage.open(link) }

        val dirEntry = Packages.zip(File(dir, "dir.gwp"), Packages.read(valid) + ("words/" to ByteArray(0)))
        refused(Kind.ZIP, "a directory entry (words/)") { ShardPackage.open(dirEntry) }

        val twice = Packages.zip(File(dir, "twice.gwp"), Packages.read(valid) + ("words/xx.json" to "{}".toByteArray()))
        Packages.renameRaw(twice, "words/xx.json", "words/de.json")
        refused(Kind.ZIP, "words/de.json is in the zip twice") { ShardPackage.open(twice) }

        refused(Kind.ZIP, "not a zip") { ShardPackage.open(File(dir, "junk.gwp").apply { writeBytes(ByteArray(100) { 7 }) }) }
    }

    // Sizes.

    @Test fun `a file over its cap is refused`() {
        val bigWords = "{ \"hello.title\": \"${"a".repeat(ShardPackage.MAX_WORDS)}\" }".toByteArray()
        refused(Kind.TOO_LARGE, "words/de.json is larger than 256 KB") {
            Packages.write(File(dir, "big").apply { mkdirs() }, extra = mapOf("words/de.json" to bigWords))
        }
        val bigIcon = ("<svg>" + " ".repeat(ShardPackage.MAX_ICON) + "</svg>").toByteArray()
        refused(Kind.TOO_LARGE, "icon.svg is larger than 64 KB") {
            Packages.write(File(dir, "bigicon").apply { mkdirs() }, extra = mapOf("icon.svg" to bigIcon))
        }
    }

    @Test fun `files adding up to more than the cap are refused before anything is read`() {
        // Zeros deflate to almost nothing, so the zip stays small while the sizes it declares add up past the cap.
        val chunk = ByteArray(ShardPackage.MAX_FILE.toInt() - 1)
        val zip = Packages.zip(
            File(dir, "huge.gwp"),
            Packages.read(valid) + ("lib/arm64-v8a/liba.so" to chunk) + ("lib/arm64-v8a/libb.so" to chunk),
        )
        refused(Kind.TOO_LARGE, "the files add up to more than 96 MB") { ShardPackage.open(zip) }
        val one = Packages.zip(File(dir, "one.gwp"), Packages.read(valid) + ("lib/arm64-v8a/liba.so" to ByteArray(ShardPackage.MAX_FILE.toInt() + 1)))
        refused(Kind.TOO_LARGE, "lib/arm64-v8a/liba.so is larger than 64 MB") { ShardPackage.open(one) }
    }

    @Test fun `more files than allowed are refused`() {
        val many = Packages.zip(
            File(dir, "many.gwp"),
            Packages.read(valid) + (1..ShardPackage.MAX_FILES).map { "lib/x86/lib$it.so" to byteArrayOf(1) },
        )
        refused(Kind.TOO_LARGE, "more than ${ShardPackage.MAX_FILES} files") { ShardPackage.open(many) }
    }

    // Content.

    @Test fun `words and icons are checked`() {
        refused(Kind.WORDS, "words/de.json: hello.extra isn't in words/en.json") {
            Packages.write(File(dir, "w1").apply { mkdirs() }, extra = mapOf("words/de.json" to """{ "hello.extra": "Extra" }""".toByteArray()))
        }
        refused(Kind.WORDS, "words/de.json: hello.title: expected , or }") {
            Packages.write(File(dir, "w2").apply { mkdirs() }, extra = mapOf("words/de.json" to """{ "hello.title": "Hallo {name" }""".toByteArray()))
        }
        refused(Kind.WORDS, "words/de.json isn't UTF-8 text") {
            Packages.write(File(dir, "w3").apply { mkdirs() }, extra = mapOf("words/de.json" to byteArrayOf(0x7b, 0xff.toByte(), 0x7d)))
        }
        refused(Kind.ICON, "isn't an SVG image") {
            Packages.write(File(dir, "i1").apply { mkdirs() }, extra = mapOf("icon.svg" to "PNG".toByteArray()))
        }
        refused(Kind.ICON, "has a script in it") {
            Packages.write(File(dir, "i2").apply { mkdirs() }, extra = mapOf("icon.svg" to """<svg onload="alert(1)"/>""".toByteArray()))
        }
        for ((n, svg) in listOf(
            """<svg xmlns:s="http://www.w3.org/2000/svg"><s:script>x</s:script></svg>""",
            """<svg><foreignObject/></svg>""",
        ).withIndex()) {
            refused(Kind.ICON, "has a script in it") {
                Packages.write(File(dir, "s$n").apply { mkdirs() }, extra = mapOf("icon.svg" to svg.toByteArray()))
            }
        }
        for ((n, svg) in listOf(
            """<?xml version="1.0"?><!DOCTYPE svg [<!ENTITY x SYSTEM "file:///etc/passwd">]><svg>&x;</svg>""",
            """<svg><image href="https://example.com/track.png"/></svg>""",
            """<svg><use xlink:href='http://192.0.2.1/x.svg#a'/></svg>""",
        ).withIndex()) {
            refused(Kind.ICON, "reaches outside itself") {
                Packages.write(File(dir, "o$n").apply { mkdirs() }, extra = mapOf("icon.svg" to svg.toByteArray()))
            }
        }
        // A local reference is fine.
        Packages.write(File(dir, "i4").apply { mkdirs() }, extra = mapOf("icon.svg" to """<svg><defs><path id="p"/></defs><use href="#p"/></svg>""".toByteArray()))
        // A BOM and an XML declaration are fine.
        Packages.write(File(dir, "i3").apply { mkdirs() }, extra = mapOf("icon.svg" to "﻿<?xml version=\"1.0\"?>\n<svg/>".toByteArray()))
    }

    @Test fun `the writer refuses to write manifest_json or SIGNATURE from files`() {
        try {
            ShardPackageWriter.write(File(dir, "x.gwp"), Packages.manifest(), Packages.files(dir) + ("SIGNATURE" to File(dir, "src/icon.svg")), key)
            fail()
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("SIGNATURE"))
        }
    }

    @Test fun `a refused write leaves no package behind`() {
        val out = File(dir, "nope/hello.gwp")
        refused(Kind.ICON, "isn't an SVG image") {
            ShardPackageWriter.write(out, Packages.manifest(), Packages.files(File(dir, "nope"), mapOf("icon.svg" to "x".toByteArray())), key)
        }
        assertTrue(!out.exists() && !File(out.path + ".part").exists())
    }
}

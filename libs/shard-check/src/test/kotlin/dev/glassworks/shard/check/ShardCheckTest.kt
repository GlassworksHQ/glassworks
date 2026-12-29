/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.check

import dev.glassworks.shard.check.Compatibility.Verdict
import dev.glassworks.shard.check.Finding.Level
import dev.glassworks.shard.check.fixtures.*
import dev.glassworks.shard.format.ShardManifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class ShardCheckTest {
    private fun Report.rules(level: Level) = findings.filter { it.level == level }.map { it.rule }
    private fun assertFinds(level: Level, rule: String, report: Report) =
        assertEquals(report.findings.toString(), listOf(rule), report.rules(level))
    private fun assertClean(report: Report) = assertEquals(emptyList<String>(), report.findings.map { it.toString() })

    @Test fun `a shard that does nothing special is clean, and so is the released hello shard`() {
        assertClean(Packages.report(Quiet::class))
        assertClean(Packages.report(Inherits::class, Quiet::class))
        val released = File(System.getProperty("glassworks.releasedShards")).listFiles { f -> f.name.endsWith(".gwp") }!!
        assertTrue(released.isNotEmpty())
        released.forEach { assertClean(ShardCheck.check(it)) }
    }

    @Test fun `main has to be a Shard a panel can make`() {
        assertFinds(Level.ERROR, "main-class", Packages.report(NotAShard::class))
        assertFinds(Level.ERROR, "main-constructor", Packages.report(NeedsAnArgument::class, Quiet::class))
        for (type in listOf(Hidden::class, notPublic, NotWhole::class)) assertFinds(Level.ERROR, "main-constructor", Packages.report(type, Quiet::class))
    }

    @Test fun `what it uses has to be declared, and what it declares used`() {
        assertFinds(Level.ERROR, "undeclared-network", Packages.report(Network::class, Quiet::class))
        assertClean(Packages.report(Network::class, Quiet::class, uses = listOf("network")))
        assertFinds(Level.WARNING, "unused-network", Packages.report(Quiet::class, uses = listOf("network")))
        assertFinds(Level.ERROR, "undeclared-microphone", Packages.report(RecordsWithClaim::class, Quiet::class))
        assertClean(Packages.report(RecordsWithClaim::class, Quiet::class, uses = listOf("microphone")))
    }

    @Test fun `the microphone, speaker and camera are shared`() {
        assertFinds(Level.ERROR, "unclaimed-microphone", Packages.report(Records::class, Quiet::class, uses = listOf("microphone")))
        assertFinds(Level.WARNING, "unclaimed-speaker", Packages.report(Plays::class, Quiet::class, uses = listOf("speaker")))
        assertFinds(Level.ERROR, "own-camera", Packages.report(OpensCamera::class, Quiet::class, uses = listOf("camera")))
    }

    @Test fun `only the SDK's own surface loads on a panel`() {
        assertFinds(Level.ERROR, "panel-internals", Packages.report(PanelInternals::class, Quiet::class))
        assertFinds(Level.ERROR, "sdk-version", Packages.report(NotInTheSdk::class, Quiet::class, uses = listOf("speaker")))
        // take() is Claim's, called on a ShardCamera.
        assertClean(Packages.report(InheritedCall::class, Quiet::class, uses = listOf("camera")))
        assertFinds(Level.ERROR, "packs-provided", Packages.report(Quiet::class, dev.glassworks.shard.Shard::class))
        // A newer SDK's class too: a panel that has it wouldn't use the packed one.
        assertFinds(Level.ERROR, "packs-provided", Packages.report(Quiet::class, dev.glassworks.shard.TouchGesture::class, apiVersion = 1))
        assertFinds(Level.ERROR, "packs-provided", Packages.report(Quiet::class, dev.glassworks.shard.Shard::class, apiVersion = ShardManifest.API_VERSION + 1))
        assertFinds(Level.WARNING, "newer-sdk", Packages.report(Quiet::class, apiVersion = ShardManifest.API_VERSION + 1))
    }

    @Test fun `what an SDK class inherits, or keeps for its subclasses, is part of it, and nothing else is`() {
        assertClean(Packages.report(ReadsAnEnum::class, Quiet::class))
        assertFinds(Level.ERROR, "sdk-version", Packages.report(NotInTheEnum::class, Quiet::class))
        // Protected, for an entity of the shard's own.
        val base = MethodRef("Ldev/glassworks/esphome/ApiEntity;", "base", "()Ldev/glassworks/esphome/ProtoWriter;")
        assertTrue(SdkApi.newest.has(base))
        assertFalse(SdkApi.newest.has(base.copy(name = "bases")))
    }

    @Test fun `each apiVersion has its own surface, and the later ones only add`() {
        val gesture = "Ldev/glassworks/shard/TouchGesture;"
        assertFalse("Glassworks 1.2 has no gestures", checkNotNull(SdkApi.of(1)).has(gesture))
        assertTrue(SdkApi.newest.has(gesture))
        assertFinds(Level.ERROR, "sdk-version", Packages.report(HearsGestures::class, Quiet::class, apiVersion = 1))
        assertClean(Packages.report(HearsGestures::class, Quiet::class, apiVersion = 2))
        assertFinds(Level.ERROR, "sdk-version", Packages.report(ListensForGestures::class, Quiet::class, apiVersion = 1))
        assertClean(Packages.report(ListensForGestures::class, Quiet::class, apiVersion = 2))
        for (v in 1 until ShardManifest.API_VERSION) {
            val lines = { n: Int -> checkNotNull(resource("sdk-$n.api")).lines().map { it.trimEnd() }.filter { it.startsWith("\tpublic") || it.startsWith("\tprotected") }.toSet() }
            assertEquals("gone since $v", emptySet<String>(), lines(v) - lines(v + 1))
        }
    }

    @Test fun `a shard for an older panel can't call what a newer SDK added`() {
        assertFinds(Level.ERROR, "sdk-version", Packages.report(FillsTheScreen::class, Quiet::class))
        assertClean(Packages.report(FillsTheScreen::class, Quiet::class, apiVersion = 2))
        for (version in 1..ShardManifest.API_VERSION) assertTrue("SDK $version is known", SdkApi.of(version) != null)
    }

    @Test fun `apiVersion 1 lacks the room light snapshot and 2 has it`() {
        val light = MethodRef("Ldev/glassworks/shard/PanelControls;", "getRoomLight", "()Ldev/glassworks/shard/PanelLight;")
        assertFalse(checkNotNull(SdkApi.of(1)).has(light))
        assertTrue(checkNotNull(SdkApi.of(2)).has(light))
    }

    @Test fun `storage, secrets and addresses from the author's home are caught, and secrets never quoted`() {
        assertFinds(Level.WARNING, "panel-storage", Packages.report(PanelStorage::class, Quiet::class))
        assertFinds(Level.WARNING, "home-address", Packages.report(HomeAddress::class, Quiet::class))
        assertFinds(Level.ERROR, "secret", Packages.report(Secret::class, Quiet::class))
        assertClean(Packages.report(ReadsKeys::class, Quiet::class))
        val token = "eyJ" + "a".repeat(20) + ".eyJ" + "b".repeat(20) + "." + "c".repeat(43)
        val inAsset = Packages.report(Quiet::class, files = mapOf("assets/config.json" to """{"token": "$token"}""".toByteArray()))
        assertFinds(Level.ERROR, "secret", inAsset)
        for (text in listOf(ReportText.plain(inAsset), ReportText.markdown(inAsset), ReportText.json(inAsset))) assertFalse(token in text)
    }

    @Test fun `what an owner should know is said, and doesn't fail`() {
        val report = Packages.report(LoadsCode::class, Quiet::class)
        assertEquals(listOf("loads-code", "runs-programs"), report.rules(Level.REVIEW))
        assertTrue(report.passed)
    }

    @Test fun `what the author accepts is still said, and stops nothing`() {
        val library = Packages.report(OpensCamera::class, Quiet::class, uses = listOf("camera"), accept = listOf("own-camera"))
        assertTrue(library.passed)
        assertFinds(Level.REVIEW, "own-camera", library)
        assertTrue(library.findings.single().message.startsWith("Accepted by its author: It opens the camera"))
        // Only what's named, and a name that finds nothing is a mistake.
        assertFinds(Level.ERROR, "undeclared-camera", Packages.report(OpensCamera::class, Quiet::class, accept = listOf("own-camera")))
        assertFinds(Level.WARNING, "unused-accept", Packages.report(Quiet::class, accept = listOf("own-camra")))
    }

    @Test fun `a package's names stay on their own line`() {
        assertEquals("a\uFFFD::error::b\uFFFDc", plain("a\n::error::b\u202Ec"))
        // A space is a space in JSON, and what ends a line in JavaScript is escaped.
        assertEquals("""{"passed":false,"refused":"a b\u2028c"}""", ReportText.refusedJson("a b\u2028c"))
        val text = "Zo\u00eb \uD83D\uDD14"
        assertEquals(text, plain(text))
    }

    @Test fun `native libraries are read too`() {
        val path = "lib/arm64-v8a/libtest.so"
        fun with(bytes: ByteArray, uses: List<String> = emptyList()) = Packages.report(Quiet::class, uses = uses, files = mapOf(path to bytes))
        assertEquals(listOf("native-code"), with(Packages.elf()).findings.map { it.rule })
        assertFinds(Level.WARNING, "native-page-size", with(Packages.elf(align = 4096)))
        assertFinds(Level.ERROR, "native-abi", with(Packages.elf(machine = 62)))
        assertFinds(Level.ERROR, "undeclared-network", with(Packages.elf(imports = listOf("strlen", "connect"))))
        assertFinds(Level.ERROR, "undeclared-audio", with(Packages.elf(imports = listOf("AAudio_createStreamBuilder"))))
        assertTrue(with(Packages.elf(imports = listOf("AAudio_createStreamBuilder")), listOf("speaker")).passed)
        assertThrows(IOException::class.java) { with(ByteArray(64)) }
        // Cut anywhere, it's refused or read, never a crash of the check.
        val whole = Packages.elf(imports = listOf("connect"))
        for (n in whole.indices step 7) runCatching { ElfFile(whole.copyOf(n)) }.exceptionOrNull()?.let { assertTrue("$n: $it", it is IOException) }
    }

    @Test fun `each panel gets a verdict from its own hardware`() {
        fun Report.on(frame: String) = compatibility.single { it.frame == frame }
        val quiet = Packages.report(Quiet::class)
        assertEquals(Verdict.RUNS, quiet.on("aqara-s1-plus").verdict)
        // The Studio Mirror's own software is Android 6.
        assertEquals(Verdict.NO, quiet.on("lululemon-mirror").verdict)
        val camera = Packages.report(InheritedCall::class, Quiet::class, uses = listOf("camera"))
        assertEquals(Verdict.DEPENDS, camera.on("aqara-s1-plus").verdict)
        assertEquals(Verdict.RUNS, camera.on("lululemon-mirror-1.1").verdict)
        assertEquals(Verdict.DEPENDS, camera.on("generic-android").verdict)
        val needsIt = Packages.report(InheritedCall::class, Quiet::class, uses = listOf("camera"), requires = listOf("camera"))
        assertEquals(Verdict.NO, needsIt.on("aqara-s1-plus").verdict)
        assertThrows(IllegalArgumentException::class.java) { Packages.report(Quiet::class, requires = listOf("mic")) }
        // Its Android isn't known, so only what every panel has is a yes.
        val newer = Packages.report(Quiet::class, minSdk = 30)
        assertEquals(Verdict.RUNS, quiet.on("generic-android").verdict)
        assertEquals(Verdict.DEPENDS, newer.on("generic-android").verdict)
        assertEquals("needs Android API 30", newer.on("generic-android").reason)
        assertEquals(Verdict.NO, newer.on("aqara-s1-plus").verdict)
        val arm64 = Packages.report(Quiet::class, files = mapOf("lib/arm64-v8a/libtest.so" to Packages.elf()))
        assertEquals(Verdict.NO, arm64.on("aqara-s1-plus").verdict)
        assertEquals(Verdict.RUNS, arm64.on("shelly-wall-display-xl").verdict)
    }

    @Test fun `a dex cut short is refused, not a crash`() {
        val url = File(System.getProperty("glassworks.releasedShards")).listFiles { f -> f.name.endsWith(".gwp") }!!.first()
        val dex = java.util.zip.ZipFile(url).use { z -> z.getInputStream(z.getEntry("classes.dex")).readBytes() }
        for (n in dex.indices step 97) assertThrows("$n", IOException::class.java) { DexFile(dex.copyOf(n)) }
    }

    @Test fun `a file whose rows share one long string is refused before it fills the memory`() {
        val rows = 100_000
        val name = 1_000_000
        val b = java.nio.ByteBuffer.allocate(0x70 + rows * 4 + name + 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("dex\n".toByteArray()).putInt(0x20, b.capacity()).putInt(0x38, rows).putInt(0x3C, 0x70)
        for (n in 0 until rows) b.putInt(0x70 + n * 4, 0x70 + rows * 4)
        for (n in 1..name) b.put(0x70 + rows * 4 + n, 'a'.code.toByte())
        assertThrows(IOException::class.java) { DexFile(b.array()) }
        val elf = Packages.elf(imports = listOf("a".repeat(name)) + List(99) { "b" })
        // Every import named by the first one's string.
        for (n in 1..100) java.nio.ByteBuffer.wrap(elf).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(120 + 24 * n, 1)
        assertThrows(IOException::class.java) { ElfFile(elf) }
    }
}

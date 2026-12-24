/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.check

import dev.glassworks.shard.check.Compatibility.Verdict
import dev.glassworks.shard.check.Finding.Level
import dev.glassworks.shard.check.fixtures.*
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
        assertFinds(Level.ERROR, "main-constructor", Packages.report(Hidden::class, Quiet::class))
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
        assertFinds(Level.WARNING, "newer-sdk", Packages.report(Quiet::class, apiVersion = 2))
    }

    @Test fun `storage, secrets and addresses from the author's home are caught, and secrets never quoted`() {
        assertFinds(Level.WARNING, "panel-storage", Packages.report(PanelStorage::class, Quiet::class))
        assertFinds(Level.WARNING, "home-address", Packages.report(HomeAddress::class, Quiet::class))
        assertFinds(Level.ERROR, "secret", Packages.report(Secret::class, Quiet::class))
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
        val arm64 = Packages.report(Quiet::class, files = mapOf("lib/arm64-v8a/libtest.so" to Packages.elf()))
        assertEquals(Verdict.NO, arm64.on("aqara-s1-plus").verdict)
        assertEquals(Verdict.RUNS, arm64.on("shelly-wall-display-xl").verdict)
    }

    @Test fun `a dex cut short is refused, not a crash`() {
        val url = File(System.getProperty("glassworks.releasedShards")).listFiles { f -> f.name.endsWith(".gwp") }!!.first()
        val dex = java.util.zip.ZipFile(url).use { z -> z.getInputStream(z.getEntry("classes.dex")).readBytes() }
        for (n in dex.indices step 97) assertThrows("$n", IOException::class.java) { DexFile(dex.copyOf(n)) }
    }
}

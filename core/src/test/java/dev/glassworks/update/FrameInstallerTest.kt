/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

import dev.glassworks.esphome.UpdateStateData
import dev.glassworks.frame.BundleAgent
import dev.glassworks.frame.FrameRelease
import dev.glassworks.update.FrameBundleFixture.FILES
import java.io.File
import java.io.IOException
import java.net.UnknownHostException
import java.nio.file.Files
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #139: Home Assistant's Frame update installs the S1's frame bundle. The download is checked against the release's
 * `.sha256`, unpacked into the loader's staging dir, handed to the loader's install, and once the loader's record says
 * it is staged the panel restarts at once. Every way it can stop says why on the card, and nothing restarts then.
 */
class FrameInstallerTest {
    private val files: File = Files.createTempDirectory("frame-install").toFile()
    private val tag = "frames/aqara-s1-plus/v1.0.1"
    private val base = "https://github.com/GlassworksHQ/glassworks/releases/download/$tag"
    private val zipName = "frame-bundle-aqara-s1-plus-1.0.1.zip"
    private val zip = FrameBundleFixture.bundle()
    private val digest = MessageDigest.getInstance("SHA-256").digest(zip)

    private val loader = FrameBundleFixture.Loader(files)
    private val served = HashMap<String, ByteArray>().apply {
        put("$base/$zipName", zip)
        put("$base/$zipName.sha256", "${Releases.hex(digest)}  $zipName\n".toByteArray())
    }
    private var offline = false
    private var clock = 0L
    private val views = ArrayList<UpdateStateData>()

    private fun release(assets: List<ReleaseAsset> = listOf(asset(zipName, zip.size.toLong()), asset("$zipName.sha256", 90))) =
        GithubRelease(tag, "Aqara S1 Plus frame 1.0.1", "**Fixes the agent.**", "https://github.com/GlassworksHQ/glassworks/releases/tag/$tag", false, false, assets)

    private fun asset(name: String, size: Long, digest: ByteArray? = null) = ReleaseAsset(name, "$base/$name", size, digest)

    private val model = FrameUpdateModel(FrameRelease("aqara-s1-plus", "1.0.0", install = null), "Aqara S1 Plus frame", installs = true)

    private val net = object : FrameInstaller.Net {
        override fun text(url: String, max: Int): String {
            if (offline) throw UnknownHostException("github.com")
            return served[url]?.toString(Charsets.UTF_8) ?: throw IOException("HTTP 404 for ${url.substringAfterLast('/')}")
        }

        override fun download(url: String, to: File, size: Long, max: Long, progress: (Long) -> Boolean): ByteArray? {
            if (offline) throw UnknownHostException("objects.githubusercontent.com")
            val b = served[url] ?: throw IOException("HTTP 404")
            val md = MessageDigest.getInstance("SHA-256")
            to.outputStream().use { out ->
                for (chunk in b.toList().chunked(8192)) {
                    val c = chunk.toByteArray()
                    out.write(c); md.update(c)
                    clock += 2_000 // a slow link: every chunk publishes
                    if (!progress(to.length())) return null
                }
            }
            return md.digest()
        }
    }

    private val installer = FrameInstaller(
        "aqara-s1-plus", loader, files, model, net, onChange = { views += model.view() },
        now = { clock }, sleep = { clock += it },
    )

    /** Checked against [r], then Install: what the card said each time it changed. */
    private fun install(r: GithubRelease = release(), appBusy: Boolean = false): FrameUpdateModel.Begin {
        model.onChecked(FrameOffer.newest(listOf(r), "aqara-s1-plus"))
        val b = model.begin(clock, installer.busy(appBusy))
        if (b is FrameUpdateModel.Begin.Started) installer.run(b.attempt)
        return b
    }

    private fun last() = model.view()

    @Test fun anInstallDownloadsChecksStagesAndRestartsAtOnce() {
        val b = install()
        assertTrue(b is FrameUpdateModel.Begin.Started)
        assertEquals("the loader took it, then the panel restarted", listOf("request", "restart"), loader.calls)
        // What the loader found in the staging dir: the bundle's files and nothing else.
        assertEquals(FILES.keys + setOf("manifest", "manifest.sig"), loader.seen.keys)
        // The card: in progress with a percentage while downloading, then checking, staging, restarting.
        val downloading = views.filter { it.hasProgress }
        assertTrue("progress while downloading", downloading.size >= 3 && downloading.all { it.inProgress })
        assertEquals("rises to 100", downloading.map { it.progress }.sorted(), downloading.map { it.progress })
        val lines = views.map { it.releaseSummary.lineSequence().first() }.distinct()
        assertTrue(lines.toString(), lines.containsAll(listOf("Downloading frame 1.0.1", "Checking frame 1.0.1", "Staging frame 1.0.1",
            "Frame 1.0.1 is staged. Restarting the panel to finish")))
        val restarting = views.last { it.releaseSummary.startsWith("Frame 1.0.1 is staged") }
        assertTrue(restarting.inProgress)
        assertFalse(restarting.hasProgress)
        // A restart that didn't happen (the fake one returns): said, so nobody waits for it.
        assertFalse(last().inProgress)
        assertTrue(last().releaseSummary, last().releaseSummary.startsWith("Install of frame 1.0.1 failed: frame 1.0.1 is staged, but the panel didn't restart"))
        assertFalse("downloads cleaned up", File(files, FrameInstaller.DOWNLOAD_DIR).exists())
        assertFalse("staging dir cleaned up once the loader is done", File(files, loader.stageDir).exists())
    }

    // #1430: the boot writer's keys mode needs the loaded bundle's SLH-DSA signature, which today's loader never copies.
    @Test fun aStagedPqSignatureIsKeptBesideTheStagingDirForTheBootWriter() {
        val pq = "cd".repeat(7856) + "\n"
        val withPq = FrameBundleFixture.zip(linkedMapOf("manifest" to FrameBundleFixture.manifest().toByteArray(),
            "manifest.sig" to "ab".repeat(64).toByteArray(), "manifest.pqsig" to pq.toByteArray()) + FrameBundleFixture.FILES)
        served["$base/$zipName"] = withPq
        served["$base/$zipName.sha256"] = "${Releases.hex(MessageDigest.getInstance("SHA-256").digest(withPq))}  $zipName\n".toByteArray()
        install(release(listOf(asset(zipName, withPq.size.toLong()), asset("$zipName.sha256", 90))))
        assertEquals(listOf("request", "restart"), loader.calls)
        val kept = File(File(files, loader.stageDir).parentFile, FrameInstaller.KEPT_PQSIG)
        assertEquals(pq, kept.readText())
        assertFalse("the staging dir itself is still cleaned up", File(files, loader.stageDir).exists())
    }

    @Test fun aBundleWithoutAPqSignatureLeavesNoneKept() {
        val kept = File(File(files, loader.stageDir).parentFile, FrameInstaller.KEPT_PQSIG)
        kept.apply { parentFile.mkdirs(); writeText("from an older bundle") }
        install()
        assertEquals(listOf("request", "restart"), loader.calls)
        assertFalse("a signature never outlives its bundle", kept.exists())
    }

    @Test fun betaTwoCanFinishItsLowMemoryWaitAndCompileBeforeTheLoaderTakesTheBundle() {
        // Beta.2 takes 10 minutes to reach its last memory check and 70 s to compile.
        // The frame reached Checking 45 s into that wait.
        var remaining = 625_000L
        val i = FrameInstaller("aqara-s1-plus", loader, files, model, net, onChange = {}, now = { clock },
            updaterRunning = { remaining > 0 }, sleep = {
                if (remaining > 0) {
                    val card = model.view()
                    assertTrue(card.inProgress)
                    assertFalse(card.hasProgress)
                    assertTrue(card.releaseSummary.contains("Waiting for the app update or optimization to finish"))
                    assertEquals("Waiting for the app update or optimization to finish", model.installLine())
                    assertTrue(File(files, loader.stageDir + "/manifest").isFile)
                    assertTrue(loader.calls.isEmpty())
                    remaining -= it
                }
                clock += it
            })
        model.onChecked(FrameOffer.newest(listOf(release()), "aqara-s1-plus"))
        i.run((model.begin(clock, null) as FrameUpdateModel.Begin.Started).attempt)
        assertEquals(0L, remaining)
        assertEquals(listOf("request", "restart"), loader.calls)
    }

    @Test fun aStuckUpdaterCannotStageOrRebootAfterTheFrameAttemptExpires() {
        var waited = 0L
        val i = FrameInstaller("aqara-s1-plus", loader, files, model, net, onChange = {}, now = { clock },
            updaterRunning = { true }, sleep = { clock += it; waited += it })
        model.onChecked(FrameOffer.newest(listOf(release()), "aqara-s1-plus"))
        i.run((model.begin(clock, null) as FrameUpdateModel.Begin.Started).attempt)
        assertTrue(loader.calls.isEmpty())
        assertFalse(model.busy)
        assertEquals(15 * 60_000L, waited)
        assertTrue(model.installLine().contains("Wait for the app update or optimization to finish, then try again"))
        assertTrue(model.view().releaseSummary.contains("Wait for the app update or optimization to finish, then try again"))
        assertFalse(File(files, loader.stageDir).exists())
    }

    @Test fun theRestartComesOnlyAfterTheLoadersRecordSaysStaged() {
        loader.state = "none - 1000000 -"
        var stateAtRestart: String? = null
        val watching = object : dev.glassworks.frame.BundleAgent by loader {
            override fun restart() { stateAtRestart = loader.state; loader.restart() }
        }
        val i = FrameInstaller("aqara-s1-plus", watching, files, model, net, onChange = {}, now = { clock }, sleep = { clock += it })
        model.onChecked(FrameOffer.newest(listOf(release()), "aqara-s1-plus"))
        i.run((model.begin(clock, null) as FrameUpdateModel.Begin.Started).attempt)
        assertEquals("none - 1000000 1.0.1", stateAtRestart)
    }

    @Test fun aHashMismatchStopsBeforeAnythingIsStaged() {
        served["$base/$zipName.sha256"] = "${"0".repeat(64)}  $zipName\n".toByteArray()
        install()
        assertEquals(emptyList<String>(), loader.calls)
        assertTrue(last().releaseSummary, last().releaseSummary.startsWith("Install of frame 1.0.1 failed: the download doesn't match the release's SHA-256"))
        assertFalse(last().inProgress)
        assertFalse(File(files, loader.stageDir).exists())
    }

    @Test fun githubsOwnDigestMustAgreeWithTheSha256File() {
        install(release(listOf(asset(zipName, zip.size.toLong(), digest = ByteArray(32)), asset("$zipName.sha256", 90))))
        assertEquals(emptyList<String>(), loader.calls)
        assertTrue(last().releaseSummary, last().releaseSummary.contains("disagrees with GitHub's digest"))
    }

    @Test fun aRefusalByTheLoaderSaysItsDetailAndDoesntRestart() {
        loader.refuse = "error: refused: bundle version 1000001 is below the floor 1000002 (no downgrades)"
        install()
        assertEquals(listOf("request"), loader.calls)
        assertTrue(last().releaseSummary, last().releaseSummary.startsWith(
            "Install of frame 1.0.1 failed: the panel refused it (bundle version 1000001 is below the floor 1000002 (no downgrades))"))
    }

    @Test fun aStatusPropertyAloneNeverRestarts() {
        // Any app may set sys.glassworks.bundle.status: an "ok" there with no staged bundle in the record is no staging.
        loader.refuse = "ok: frame bundle 1.0.1 staged (3 files); it loads at the next restart"
        install()
        assertEquals(listOf("request"), loader.calls)
        assertTrue(last().releaseSummary, last().releaseSummary.contains("the panel didn't stage it"))
    }

    @Test fun aServiceThatNeverStartsIsSaid() {
        loader.dead = true
        install()
        assertEquals(listOf("request"), loader.calls)
        assertTrue(last().releaseSummary, last().releaseSummary.contains("the panel didn't stage it (its bundle service did not start)"))
    }

    @Test fun noNetworkIsSaid() {
        offline = true
        install()
        assertEquals(emptyList<String>(), loader.calls)
        assertTrue(last().releaseSummary, last().releaseSummary.startsWith("Install of frame 1.0.1 failed: no network (UnknownHostException)"))
    }

    @Test fun aBusyDeviceIsRefusedWithoutStarting() {
        val app = install(appBusy = true)
        assertTrue(app is FrameUpdateModel.Begin.Refused)
        assertEquals("Not installed: ${FrameInstaller.APP_BUSY}", last().releaseSummary.lineSequence().first())
        assertFalse(last().inProgress)
        loader.running = true
        val svc = model.begin(clock, installer.busy(false)) as FrameUpdateModel.Begin.Refused
        assertEquals(FrameInstaller.SERVICE_BUSY.ha, svc.reason)
        loader.running = false
        loader.state = null
        assertEquals(FrameInstaller.NO_LOADER, installer.busy(false))
        assertEquals(emptyList<String>(), loader.calls)
    }

    @Test fun aSpoiltZipIsRefusedBeforeTheLoaderSeesIt() {
        val bad = FrameBundleFixture.withUnixMode(zip, "services/agent.sh", 0xA1FF)
        served["$base/$zipName"] = bad
        served["$base/$zipName.sha256"] = "${Releases.hex(MessageDigest.getInstance("SHA-256").digest(bad))}  $zipName\n".toByteArray()
        install(release(listOf(asset(zipName, bad.size.toLong()), asset("$zipName.sha256", 90))))
        assertEquals(emptyList<String>(), loader.calls)
        assertTrue(last().releaseSummary, last().releaseSummary.startsWith("Install of frame 1.0.1 failed: the bundle doesn't check out (a link (services/agent.sh))"))
        assertFalse(File(files, loader.stageDir).exists())
    }

    @Test fun aReleaseWithoutABundleOffersNoInstall() {
        val b = install(release(emptyList()))
        assertEquals("Frame 1.0.1 has no bundle for this device.", (b as FrameUpdateModel.Begin.Refused).reason)
        assertEquals(emptyList<String>(), loader.calls)
    }

    @Test fun atStartAStagedBundleIsSaidAndLeftoversGo() {
        File(files, "${FrameInstaller.DOWNLOAD_DIR}/bundle.zip").apply { parentFile.mkdirs(); writeText("x") }
        File(files, "${loader.stageDir}/manifest").apply { parentFile.mkdirs(); writeText("x") }
        loader.state = "none - 1000000 1.0.1"
        installer.atStart()
        assertFalse(File(files, FrameInstaller.DOWNLOAD_DIR).exists())
        assertFalse(File(files, loader.stageDir).exists())
        model.onChecked(FrameOffer.newest(listOf(release()), "aqara-s1-plus"))
        assertTrue(model.view().releaseSummary, model.view().releaseSummary.startsWith("Frame 1.0.1 is staged. It loads at the next restart."))
    }

    @Test fun theStagingDirStaysWhileTheLoaderStillReadsIt() {
        File(files, "${loader.stageDir}/manifest").apply { parentFile.mkdirs(); writeText("x") }
        loader.running = true
        installer.atStart()
        assertTrue(File(files, "${loader.stageDir}/manifest").exists())
        assertTrue("after a restart, app updates still wait for the loader this app handed a bundle to", installer.loaderHolds())
        loader.running = false
        assertFalse("and not once it stopped", installer.loaderHolds())
    }

    @Test fun aLoaderRunNobodyHereStartedHoldsNothing() {
        loader.running = true
        installer.atStart()
        assertFalse(installer.loaderHolds())
    }

    @Test fun aSecondInstallWhileOneRunsIsRefused() {
        model.onChecked(FrameOffer.newest(listOf(release()), "aqara-s1-plus"))
        assertTrue(model.begin(clock, null) is FrameUpdateModel.Begin.Started)
        assertTrue(model.busy)
        assertEquals(FrameUpdateModel.ALREADY.ha, (model.begin(clock, null) as FrameUpdateModel.Begin.Refused).reason)
    }

    @Test fun aStuckDownloadTimesOut() {
        model.onChecked(FrameOffer.newest(listOf(release()), "aqara-s1-plus"))
        assertTrue(model.begin(0, null) is FrameUpdateModel.Begin.Started)
        assertEquals("timed out while downloading", model.expire(UpdateModel.DOWNLOAD_TIMEOUT_MS))
        assertFalse(model.busy)
    }

    /** S1 frame 1.0.0: the boot image and the first bundle are both 1.0.0. Without a bundle loaded, 1.0.0's is an update. */
    @Test fun aPanelOnItsBootImagesCopiesTakesTheSameVersionsBundle() {
        val t0 = "frames/aqara-s1-plus/v1.0.0"
        val b0 = "https://github.com/GlassworksHQ/glassworks/releases/download/$t0"
        val z0 = "frame-bundle-aqara-s1-plus-1.0.0.zip"
        val bytes = FrameBundleFixture.bundle("1.0.0")
        served["$b0/$z0"] = bytes
        served["$b0/$z0.sha256"] = "${Releases.hex(MessageDigest.getInstance("SHA-256").digest(bytes))}  $z0\n".toByteArray()
        val r0 = GithubRelease(t0, "Aqara S1 Plus frame 1.0.0", "**The first frame bundle.**", "https://github.com/GlassworksHQ/glassworks/releases/tag/$t0", false, false,
            listOf(ReleaseAsset(z0, "$b0/$z0", bytes.size.toLong()), ReleaseAsset("$z0.sha256", "$b0/$z0.sha256", 90)))

        loader.state = "none - 1000000 -"
        installer.atStart()
        assertEquals("1.0.0 (boot image)", model.installed.shown)
        model.onChecked(FrameOffer.newest(listOf(r0), "aqara-s1-plus"))
        assertTrue(model.updateAvailable)
        assertEquals("1.0.0 (boot image)", model.view().currentVersion)
        assertEquals("1.0.0", model.view().latestVersion)
        model.begin(clock, installer.busy(false)).let { installer.run((it as FrameUpdateModel.Begin.Started).attempt) }
        assertEquals(listOf("request", "restart"), loader.calls)

        // After the restart the loader has loaded it: up to date.
        val next = FrameUpdateModel(FrameRelease("aqara-s1-plus", "1.0.0", install = null), "Aqara S1 Plus frame", installs = true)
        next.onLoaderRecord(FrameBundleState.parse("ok 1.0.0 1000000 -"))
        next.onChecked(FrameOffer.newest(listOf(r0), "aqara-s1-plus"))
        assertEquals("1.0.0", next.installed.shown)
        assertFalse(next.updateAvailable)
        assertEquals(next.view().currentVersion, next.view().latestVersion)
    }

    private val REJECTED = "The frame bundle was rejected at boot (sisdk/NOTICE.txt does not match the manifest), so the panel runs its boot image's copies."

    /** The loader rejected the bundle at boot (#139): the boot image's version, and the Device page and HA say why. */
    @Test fun aRejectedBundleIsSaidWithWhyAndTheUpdateIsStillOffered() {
        loader.state = "bad - 1000000 -"
        loader.why = "sisdk/NOTICE.txt does not match the manifest"
        installer.atStart()
        assertEquals("1.0.0 (boot image)", model.installed.shown)
        assertEquals("sisdk/NOTICE.txt does not match the manifest", model.rejected)
        assertEquals("1.0.0 (boot image). Bundle rejected: sisdk/NOTICE.txt does not match the manifest", model.detail())
        model.onChecked(null)
        assertEquals("1.0.0 (boot image)", model.view().currentVersion)
        assertEquals(model.view().currentVersion, model.view().latestVersion)
        assertEquals(REJECTED, model.view().releaseSummary)

        model.onChecked(FrameOffer.newest(listOf(release()), "aqara-s1-plus"))
        assertTrue(model.updateAvailable)
        assertEquals("1.0.0 (boot image). Bundle rejected: sisdk/NOTICE.txt does not match the manifest. 1.0.1 is out", model.detail())
        assertEquals("Frame 1.0.1 is out. Installing it restarts the panel once", model.installLine())
        val v = model.view()
        assertEquals("1.0.0 (boot image)", v.currentVersion)
        assertEquals("1.0.1", v.latestVersion)
        assertTrue(v.releaseSummary, v.releaseSummary.startsWith("$REJECTED\n\n"))
        assertTrue(model.begin(clock, installer.busy(false)) is FrameUpdateModel.Begin.Started)
    }

    @Test fun aRejectedBundleWithNoWhyStillSaysSoAndANoneOneDoesnt() {
        model.onLoaderRecord(FrameBundleState.parse("bad - 1000000 -"))
        assertEquals("", model.rejected)
        assertEquals("1.0.0 (boot image). Bundle rejected", model.detail())
        assertEquals("The frame bundle was rejected at boot, so the panel runs its boot image's copies.", model.view().releaseSummary)
        // A property that says bad while the record says none: the record decides.
        model.onLoaderRecord(FrameBundleState.parse("none - 1000000 -"), "forged")
        assertNull(model.rejected)
        assertEquals("1.0.0 (boot image)", model.detail())
    }

    @Test fun theStatePropertysWhy() {
        assertEquals("sisdk/NOTICE.txt does not match the manifest", BundleAgent.rejectedWhy("bad: sisdk/NOTICE.txt does not match the manifest\n"))
        assertEquals("", BundleAgent.rejectedWhy("bad"))
        assertNull(BundleAgent.rejectedWhy("ok 1.0.0"))
        assertNull(BundleAgent.rejectedWhy("none"))
        assertNull(BundleAgent.rejectedWhy("badger"))
        assertNull(BundleAgent.rejectedWhy(""))
    }

    @Test fun aBadBundleCountsAsNoneAndAStagedOneIsSaidEvenAtTheSameVersion() {
        model.onLoaderRecord(FrameBundleState.parse("bad - 1000000 1.0.0"))
        assertEquals("1.0.0 (boot image)", model.installed.shown)
        assertEquals("Frame 1.0.0 is staged. It loads at the next restart.", model.installLine())
    }

    private val staged get() = File(files, "${loader.stageDir}/manifest")

    @Test fun anInstallCutShortWhileTheLoaderCopiesLeavesItsFilesAndHoldsAppUpdates() {
        loader.busy = true
        val stopping = FrameInstaller("aqara-s1-plus", loader, files, model, net, onChange = {}, now = { clock }, sleep = {
            if ("request" in loader.calls) throw InterruptedException("the update service stopped")
            clock += it
        })
        model.onChecked(FrameOffer.newest(listOf(release()), "aqara-s1-plus"))
        stopping.run((model.begin(clock, null) as FrameUpdateModel.Begin.Started).attempt)
        assertTrue("the loader may still read it", staged.exists())
        assertTrue("an app update waits for the loader", stopping.loaderHolds())
        assertEquals(listOf("request"), loader.calls)
        loader.running = false
        assertFalse(stopping.loaderHolds())
    }

    @Test fun aStatusThatStillSaysRunningIsInProgressEvenWhenOneReadMissesTheService() {
        loader.busy = true
        var polls = 0
        val i = FrameInstaller("aqara-s1-plus", loader, files, model, net, onChange = {}, now = { clock }, sleep = {
            clock += it
            if ("request" in loader.calls) {
                polls++
                // One read that misses the running service, then it runs on, then it stages and stops.
                loader.running = polls != 1
                if (polls == 6) { loader.running = false; loader.state = "none - 1000000 1.0.1"; loader.status = "ok: frame bundle 1.0.1 staged (3 files); it loads at the next restart" }
            }
        })
        model.onChecked(FrameOffer.newest(listOf(release()), "aqara-s1-plus"))
        i.run((model.begin(clock, null) as FrameUpdateModel.Begin.Started).attempt)
        assertTrue("waited for the end, not the missed read", polls >= 6)
        assertEquals(listOf("request", "restart"), loader.calls)
    }

    @Test fun aServiceThatDiesHalfWayIsSaidAndItsFilesGo() {
        loader.busy = true
        val i = FrameInstaller("aqara-s1-plus", loader, files, model, net, onChange = {}, now = { clock }, sleep = {
            clock += it
            if ("request" in loader.calls) loader.running = false // died, status still "running: …"
        })
        model.onChecked(FrameOffer.newest(listOf(release()), "aqara-s1-plus"))
        i.run((model.begin(clock, null) as FrameUpdateModel.Begin.Started).attempt)
        assertTrue(last().releaseSummary, last().releaseSummary.contains("the panel didn't stage it (its bundle service stopped without a result)"))
        assertFalse(staged.exists())
        assertFalse(i.loaderHolds())
    }

    @Test fun aLoaderStillCopyingAtTheTimeoutKeepsItsFilesAndHoldsAppUpdates() {
        loader.busy = true
        install()
        assertTrue(last().releaseSummary, last().releaseSummary.contains("timed out while staging"))
        assertEquals(listOf("request"), loader.calls)
        assertTrue(staged.exists())
        assertTrue(installer.loaderHolds())
        assertEquals("a new install waits too", FrameInstaller.SERVICE_BUSY, installer.busy(false))
    }
}

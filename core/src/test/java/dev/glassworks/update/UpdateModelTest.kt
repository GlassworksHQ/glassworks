/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The update entity's state machine. */
class UpdateModelTest {

    private fun offer(v: String, notes: String = "* new things") = UpdateOffer(
        version = AppVersion.parse(v)!!, tag = "v$v", notes = notes,
        releaseUrl = "https://github.com/GlassworksHQ/glassworks/releases/tag/v$v",
        apk = ReleaseAsset("s1-kiosk-$v.apk", "https://github.com/o/r/releases/download/v$v/s1-kiosk-$v.apk", 100),
        sha256 = ReleaseAsset("s1-kiosk-$v.apk.sha256", "https://github.com/o/r/releases/download/v$v/s1-kiosk-$v.apk.sha256", 85),
    )

    @Test fun missingStateUntilTheFirstSuccessfulCheck() {
        val m = UpdateModel("1.2.0")
        var v = m.view()
        assertTrue(v.missingState)
        assertEquals("1.2.0", v.currentVersion)
        assertEquals("Glassworks", v.title)
        // latest = installed until a check succeeded: HA must never show "available" (or a blank version)
        assertEquals("1.2.0", v.latestVersion)
        assertEquals("not checked yet", m.statusText())

        m.onCheckFailed("network: UnknownHostException")
        assertTrue("a failed check is still no state", m.view().missingState)
        assertEquals("1.2.0", m.view().latestVersion)
        assertTrue(m.statusText().contains("UnknownHostException"))
        assertTrue("the panel can say that it got no answer", m.checkFailed)

        m.onChecked(offer("1.3.0"))
        assertFalse(m.checkFailed)
        v = m.view()
        assertFalse(v.missingState)
        assertEquals("1.3.0", v.latestVersion)
        assertEquals("* new things", v.releaseSummary) // the check error is gone
        assertEquals("https://github.com/GlassworksHQ/glassworks/releases/tag/v1.3.0", v.releaseUrl)
        assertEquals("1.3.0 available", m.statusText())
    }

    @Test fun upToDateAndNoRelease() {
        val m = UpdateModel("1.3.0")
        m.onChecked(offer("1.3.0"))
        assertEquals("1.3.0", m.view().latestVersion)
        assertFalse(m.updateAvailable)
        assertEquals("", m.view().releaseSummary)
        assertEquals("up to date (1.3.0)", m.statusText())
        assertNull("nothing to install", m.beginInstall(0))

        // A build ahead of the latest release (a test build, or a beta then Stable, #605): HA shows "up to date",
        // with the installed version as the latest, never a lower one, and no link to the lower release.
        val ahead = UpdateModel("2.0.0").apply { onChecked(offer("1.3.0")) }
        assertFalse(ahead.updateAvailable)
        assertEquals("2.0.0", ahead.view().latestVersion)
        assertEquals("", ahead.view().releaseUrl)
        assertEquals("up to date (2.0.0)", ahead.statusText())
        assertNull(ahead.beginInstall(0))

        // No usable release published: latest = installed.
        val none = UpdateModel("0.1.0").apply { onChecked(null) }
        assertFalse(none.view().missingState)
        assertEquals("0.1.0", none.view().latestVersion)
    }

    @Test fun installProgressThenFailure() {
        val m = UpdateModel("1.2.0")
        m.onChecked(offer("1.3.0"))
        val a = m.beginInstall(1_000)
        assertNotNull(a)
        assertNull("only one install at a time", m.beginInstall(1_001))
        var v = m.view()
        assertTrue(v.inProgress)
        assertTrue(v.hasProgress)
        assertEquals(0f, v.progress)

        assertTrue(m.onProgress(a!!, 0.421))
        assertFalse("same whole percent: nothing to publish", m.onProgress(a, 0.4215))
        assertEquals(42f, m.view().progress)
        assertEquals("Downloading 1.3.0: 42%", m.statusText())

        m.onVerifying(a, 2_000)
        v = m.view()
        assertTrue(v.inProgress)
        assertFalse("verifying/installing: indeterminate", v.hasProgress)
        m.onInstalling(a, 3_000, "Installing 1.3.0 (root update service)")
        assertEquals("Installing 1.3.0 (root update service)", m.statusText())

        assertTrue(m.onFailed(a, "root update service: pm install failed"))
        v = m.view()
        assertFalse("never stuck in progress", v.inProgress)
        assertFalse(v.hasProgress)
        assertTrue(v.releaseSummary.startsWith("Install of 1.3.0 failed: root update service: pm install failed"))
        assertTrue(v.releaseSummary.endsWith("* new things"))
        assertEquals(UpdateModel.Phase.IDLE, m.currentPhase)

        // Late callbacks of the dead attempt change nothing.
        assertFalse(m.onProgress(a, 0.9))
        m.onInstalling(a, 4_000, "zombie")
        assertFalse(m.view().inProgress)
        assertFalse(m.onFailed(a, "again"))

        // A later check keeps the install error visible; a retry is possible.
        m.onCheckFailed("HTTP 500")
        assertTrue(m.statusText().startsWith("Install of 1.3.0 failed"))
        val b = m.beginInstall(5_000)
        assertNotNull(b)
        assertEquals("Downloading 1.3.0: 0%", m.statusText())
    }

    @Test fun stuckPhasesExpire() {
        val m = UpdateModel("1.2.0")
        m.onChecked(offer("1.3.0"))
        val a = m.beginInstall(0)!!
        assertNull(m.expire(UpdateModel.DOWNLOAD_TIMEOUT_MS - 1))
        m.onInstalling(a, 10_000, "Installing 1.3.0: confirm on the panel's screen")
        assertNull(m.expire(10_000 + UpdateModel.INSTALL_TIMEOUT_MS - 1))
        assertEquals("timed out while installing", m.expire(10_000 + UpdateModel.INSTALL_TIMEOUT_MS))
        assertFalse(m.view().inProgress)
        assertFalse(m.isActive(a))
        assertNull("nothing left to expire", m.expire(Long.MAX_VALUE))

        val d = UpdateModel("1.2.0").apply { onChecked(offer("1.3.0")) }
        d.beginInstall(0)
        assertEquals("timed out while downloading", d.expire(UpdateModel.DOWNLOAD_TIMEOUT_MS))
    }

    @Test fun packageInstallerFailureEndsWhicheverAttemptRuns() {
        val m = UpdateModel("1.2.0")
        m.onChecked(offer("1.3.0"))
        assertFalse(m.failActive("cancelled"))
        m.beginInstall(0)
        assertTrue(m.failActive("package installer: cancelled"))
        assertFalse(m.view().inProgress)
        assertTrue(m.statusText().contains("cancelled"))
    }

    @Test fun waitingForTapOnlyWhileInstallingAndOnlyOnce() {
        val m = UpdateModel("1.2.0")
        assertFalse("no attempt", m.onWaitingForTap())
        m.onChecked(offer("1.3.0"))
        val a = m.beginInstall(0)!!
        assertFalse("still downloading", m.onWaitingForTap())
        assertEquals("Downloading 1.3.0: 0%", m.statusText())
        m.onVerifying(a, 1_000)
        assertFalse("still verifying", m.onWaitingForTap())
        assertEquals("Verifying 1.3.0", m.statusText())

        assertTrue("a restart would cut it off", m.working)
        assertFalse("but nothing is written yet", m.writing)

        m.onInstalling(a, 2_000, "Installing 1.3.0")
        assertTrue(m.working && m.writing)
        assertTrue(m.onWaitingForTap())
        assertFalse("the question can wait for hours, so nothing waits for it", m.working || m.writing)
        assertEquals("Installing 1.3.0: waiting for a tap on the screen", m.statusText())
        assertFalse("same text again: nothing to publish", m.onWaitingForTap())
        assertEquals("Installing 1.3.0: waiting for a tap on the screen", m.statusText())

        assertTrue(m.onFailed(a, "package installer: cancelled"))
        assertFalse("the attempt ended", m.onWaitingForTap())
        assertTrue(m.statusText().startsWith("Install of 1.3.0 failed"))
    }

    @Test fun installNoteOnlyWhileAnUpdateWaits() {
        val m = UpdateModel("1.2.0")
        m.installNote = UpdateManager.NO_HELPER_NOTE
        m.onChecked(offer("1.3.0", notes = ""))
        assertEquals(UpdateManager.NO_HELPER_NOTE, m.view().releaseSummary)
        val a = m.beginInstall(0)!!
        assertEquals("Downloading 1.3.0", m.view().releaseSummary)
        m.onFailed(a, "x")
        assertTrue(m.view().releaseSummary.startsWith("Install of 1.3.0 failed"))

        val upToDate = UpdateModel("1.3.0").apply { installNote = "note"; onChecked(offer("1.3.0")) }
        assertEquals("", upToDate.view().releaseSummary)
    }

    @Test fun previousInstallResultIsShown() {
        val m = UpdateModel("1.3.0")
        m.onInfo("Last update: 10200 -> 10300")
        m.onChecked(offer("1.3.0"))
        assertEquals("up to date (1.3.0); Last update: 10200 -> 10300", m.statusText())
    }

    // ---------------------------------------------------------------- update channel (#605)

    @Test fun aBetaOfferSaysSoOnTheCard() {
        val m = UpdateModel("1.3.0")
        m.onChecked(offer("1.4.0").copy(prerelease = true))
        val v = m.view()
        assertEquals("1.4.0", v.latestVersion)
        assertTrue(v.releaseSummary, v.releaseSummary.startsWith(UpdateModel.BETA_NOTE + "\n\n* new things"))
        assertEquals("1.4.0 beta available", m.statusText())
    }

    @Test fun theBetaNoteAndTheInstallNoteBothShow() {
        val m = UpdateModel("1.3.0").apply { installNote = UpdateManager.CONFIRM_NOTE }
        m.onChecked(offer("1.4.0").copy(prerelease = true))
        assertTrue(m.view().releaseSummary.startsWith(UpdateModel.BETA_NOTE + "\n" + UpdateManager.CONFIRM_NOTE + "\n\n"))
    }

    @Test fun aSemverBetaThenItsRelease() {
        val m = UpdateModel("1.3.0")
        m.onChecked(offer("1.4.0-beta.1").copy(prerelease = true))
        assertEquals("1.4.0-beta.1", m.view().latestVersion)
        assertEquals("the version says beta already", "1.4.0-beta.1 available", m.statusText())
        // Installed 1.4.0-beta.1: 1.4.0 is newer, on Beta and on Stable.
        val onBeta = UpdateModel("1.4.0-beta.1").apply { onChecked(offer("1.4.0")) }
        assertTrue(onBeta.updateAvailable)
        assertEquals("1.4.0", onBeta.view().latestVersion)
        // Back on Stable before 1.4.0 is out: 1.3.0 is lower than the beta, so nothing is offered.
        val back = UpdateModel("1.4.0-beta.1").apply { onChecked(offer("1.3.0")) }
        assertFalse(back.updateAvailable)
        assertEquals("1.4.0-beta.1", back.view().latestVersion)
    }

    @Test fun aStableOfferHasNoBetaNote() {
        val m = UpdateModel("1.3.0").apply { onChecked(offer("1.4.0")) }
        assertFalse(m.view().releaseSummary.contains("Beta"))
    }

    @Test fun backOnStableAfterABetaNothingLowerIsOffered() {
        // On beta 1.4.0; Stable's newest is 1.3.0. Not an update, and HA keeps 1.4.0 as the latest.
        val m = UpdateModel("1.4.0").apply { onChecked(offer("1.3.0")) }
        assertFalse(m.updateAvailable)
        assertEquals("1.4.0", m.view().latestVersion)
        assertEquals("", m.view().releaseSummary)
        assertNull(m.beginInstall(0))
        // A stable 1.5.0 later is offered.
        m.onChecked(offer("1.5.0"))
        assertTrue(m.updateAvailable)
        assertEquals("1.5.0", m.view().latestVersion)
    }
}

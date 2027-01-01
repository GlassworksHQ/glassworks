/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.conformance

import android.Manifest
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** A Vitro iframe card on the island origin, with capture in the document it embeds (#5043). */
@RunWith(AndroidJUnit4::class)
class CrossOriginCaptureTest : EngineHarness() {
    override fun subject(ha: FakeHomeAssistant) = Subjects.vitro(ha, fakeMedia = true)

    @Test fun aCrossOriginFrameCannotKeepTheMicrophoneUnderACover() {
        // Cross-site on current Gecko. On legacy even the HA origin is off limits to an island.
        val frame = if (Subjects.legacyGecko) ha.origin else ha.origin.replace("127.0.0.1", "localhost")
        host.trust = { it.startsWith(ha.origin) || it.startsWith(frame) }
        ha.dashboard = """{"views":[{"path":"home","cards":[{"type":"iframe","url":"$frame/capture","allow":"microphone *"}]}]}"""
        val page = open()
        load(page, Subjects.dashboard(ha))
        if (subject.capabilities.lockedDown) {
            await("the island opened", FIRST_LOAD_MS) { subject.fallback!!.pages.isNotEmpty() }
            SystemClock.sleep(REFUSAL_MS)
            assertEquals("lockdown blocks the frame itself", 0, ha.pages.count { it == "/capture" })
            return
        }
        await("cross-origin frame loaded", FIRST_LOAD_MS) { "/mic/ready" in ha.pages }
        // The microphone is synthetic, but the engine still checks Android's grant at MediaPermission.
        val mic = Manifest.permission.RECORD_AUDIO
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand("pm grant ${context.packageName} $mic"),
        ).use { it.readBytes() }
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(mic))
        // The script runs before the first composite can deliver a tap to this frame.
        await("a tap reached the frame") {
            if ("/mic/tapped" in ha.pages) return@await true
            onMain {
                val card = subject.fallback!!.pages.last().view
                val down = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val touch = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, card.width / 2f, card.height / 2f, 0)
                    try { card.dispatchTouchEvent(touch) } finally { touch.recycle() }
                }
            }
            false
        }
        await("frame has three live tracks") {
            check("/mic/denied" !in ha.pages) { "The frame couldn't open the synthetic microphone" }
            "/mic/live" in ha.pages
        }
        val loads = ha.pages.count { it == "/capture" }
        onMain { page.setCovered(true) }
        await("all three tracks ended in the original frame") { "/mic/ended" in ha.pages }
        // Wait past both stop timeouts. A missing acknowledgement mustn't go unnoticed here.
        SystemClock.sleep(REFUSAL_MS)
        onMain { page.setCovered(false) }
        assertEquals(loads, ha.pages.count { it == "/capture" })
    }

    companion object {
        const val FRAME = """<!doctype html><body><script>
          try { void parent.location.href; } catch (e) {
            if (e.name === "SecurityError") fetch("/mic/ready");
          }
          addEventListener("pointerdown", async () => {
            fetch("/mic/tapped");
            let stream;
            try { stream = await navigator.mediaDevices.getUserMedia({audio:true}); }
            catch { fetch("/mic/denied"); return; }
            const [mic] = stream.getAudioTracks();
            const tracks = [mic, mic.clone(), ...stream.clone().getAudioTracks()];
            window.tracks = tracks;
            for (const track of tracks) track.onended = () => {
              if (tracks.every(t => t.readyState === "ended")) fetch("/mic/ended");
            };
            if (tracks.every(t => t.readyState === "live")) fetch("/mic/live");
          }, {once:true});
        </script>"""
    }
}

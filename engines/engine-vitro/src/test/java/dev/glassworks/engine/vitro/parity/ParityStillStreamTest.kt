/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.app.Application
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.camera.CameraStreamVideoSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * The host harness's HLS player plays a camera's still only when the fake serves the host capture a rendition its
 * browser plays, a committed VP9 video of that still (#2967): HA's side plays then, and only then.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ParityStillStreamTest {
    @get:Rule val tmp = TemporaryFolder()

    private val fixtures = File(ParityFiles.committed, "fixtures")
    private val still = File(fixtures, "images/camera.png").readBytes()

    @Test fun theCommittedStillPlaysAtItsVp9RenditionsSize() {
        assertEquals(512 to 288, ParityStillStream.playable(fixtures, still))
        val ctx = RuntimeEnvironment.getApplication()
        val f = ParityStillStream.factory(ctx, fixtures) { "${ParityCase.FIXTURE_PREFIX}images/camera.png?v=1" }
        val stream = f.create("camera.porch", CameraStreamKind.HLS)
        assertNotNull(stream)
        assertEquals(512 to 288, (stream as CameraStreamVideoSize).videoWidth to stream.videoHeight)
    }

    @Test fun aStillWithOnlyAnH264VideoOrNoneDoesntPlay() {
        // The host browser plays no H.264: HA's side stays connecting, so Vitro's does too.
        val dir = tmp.newFolder("fixtures")
        assertNull("no videos", ParityStillStream.playable(dir, still))
        File(dir, "videos/camera-still").mkdirs()
        File(fixtures, "videos/camera-still/source.json").copyTo(File(dir, "videos/camera-still/source.json"))
        assertNull("H.264 only", ParityStillStream.playable(dir, still))
        // Another picture's VP9 video isn't this still's.
        assertNull("another picture", ParityStillStream.playable(fixtures, still + byteArrayOf(0)))
    }

    @Test fun onlyHlsOfACorpusStillIsPlayed() {
        val ctx = RuntimeEnvironment.getApplication()
        val f = ParityStillStream.factory(ctx, fixtures) { id -> if (id == "camera.porch") "${ParityCase.FIXTURE_PREFIX}images/camera.png" else "/api/camera_proxy/$id" }
        assertNull("WebRTC", f.create("camera.porch", CameraStreamKind.WEB_RTC))
        assertNull("MJPEG", f.create("camera.porch", CameraStreamKind.MJPEG))
    }

    @Test fun aPictureOutsideTheFixturesIsNeverReadAndTheDefaultStillPlays() {
        // As fakehome.camera_still: a picture that resolves outside fixtures/ (a `../`) or isn't a corpus still is the
        // corpus's default still, images/camera.png, which the fake streams, never the file it names (#2968 review).
        val ctx = RuntimeEnvironment.getApplication()
        for (pic in listOf("${ParityCase.FIXTURE_PREFIX}../corpus/more-info-camera-talk-hls.json", "/api/camera_proxy/camera.yard", null)) {
            val stream = ParityStillStream.factory(ctx, fixtures) { pic }.create("camera.yard", CameraStreamKind.HLS)
            assertNotNull("$pic: the default still", stream)
            assertEquals(512 to 288, (stream as CameraStreamVideoSize).videoWidth to stream.videoHeight)
        }
        assertEquals(File(fixtures, "images/camera.png").canonicalFile, ParityStillStream.still(fixtures, "${ParityCase.FIXTURE_PREFIX}../corpus/more-info-camera-talk-hls.json"))
        // No default still either: nothing plays.
        assertNull(ParityStillStream.still(tmp.newFolder("empty"), null))
    }
}

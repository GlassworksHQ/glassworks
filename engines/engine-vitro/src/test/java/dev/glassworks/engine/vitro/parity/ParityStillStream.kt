/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.widget.ImageView
import dev.glassworks.engine.vitro.camera.CameraStream
import dev.glassworks.engine.vitro.camera.CameraStreamFactory
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.camera.CameraStreamVideoSize
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * The host harness's HLS player (#2967): a camera's still, playing as the fake HA's stream of it plays in the host
 * capture's browser. The fake serves that browser a still's VP9 rendition (fakehome.camera_video, #2943), so HA's side
 * plays it and its controls are held hidden; Robolectric decodes no video, so this shows the picture the video is of,
 * at the video's size, connected at once (its first frame). The still is the one fakehome streams ([still], as
 * fakehome.camera_still finds it), and only one with such a rendition committed plays (as fakehome.still_video finds it:
 * the picture's SHA-256 and codec `vp9` in a `fixtures/videos/<name>/source.json`): without one HA's side never plays
 * either, and Vitro's stays connecting, as before. Test code only.
 */
internal object ParityStillStream {
    /** HLS of the still fakehome streams for a camera with that [picture] (its `entity_picture`), when it has a VP9 rendition. */
    fun factory(context: Context, fixtures: File, picture: (String) -> String?): CameraStreamFactory = object : CameraStreamFactory {
        override fun create(entityId: String, kind: CameraStreamKind): CameraStream? {
            if (kind != CameraStreamKind.HLS) return null
            val bytes = still(fixtures, picture(entityId))?.readBytes() ?: return null
            val (w, h) = playable(fixtures, bytes) ?: return null
            return Stream(context, bytes, w, h)
        }
    }

    /** The corpus's default camera still (fakehome.CAMERA_STILL). */
    private const val CAMERA_STILL = "images/camera.png"

    /**
     * The still fakehome streams for a camera whose `entity_picture` is [picture] (fakehome.camera_still): the corpus
     * file it names under [ParityCase.FIXTURE_PREFIX], else (none, another URL, or one outside the fixtures) the default
     * [CAMERA_STILL]; null when that's missing too.
     */
    fun still(fixtures: File, picture: String?): File? {
        val pic = picture?.substringBefore('?').orEmpty()
        val own = if (pic.startsWith(ParityCase.FIXTURE_PREFIX)) fixtureFile(fixtures, pic.removePrefix(ParityCase.FIXTURE_PREFIX)) else null
        return own ?: fixtureFile(fixtures, CAMERA_STILL)
    }

    /** The file at [rel] under [fixtures], or null: one that resolves outside it, or is missing (fakehome.fixture_file). */
    private fun fixtureFile(fixtures: File, rel: String): File? {
        val base = fixtures.canonicalFile
        val full = File(base, rel).canonicalFile
        return full.takeIf { it.path.startsWith(base.path + File.separator) && it.isFile }
    }

    /** The (width, height) of the committed VP9 rendition of the still [bytes] under [fixtures]' videos, or null. */
    fun playable(fixtures: File, bytes: ByteArray): Pair<Int, Int>? {
        val key = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        for (dir in File(fixtures, "videos").listFiles().orEmpty().sortedBy { it.name }) {
            val source = runCatching { JSONObject(File(dir, "source.json").readText()) }.getOrNull() ?: continue
            if (source.optString("sha256") != key || source.optString("codec", "h264") != "vp9") continue
            val (w, h) = source.optString("size").split('x').mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 } ?: continue
            return w to h
        }
        return null
    }

    private class Stream(context: Context, bytes: ByteArray, w: Int, h: Int) : CameraStream, CameraStreamVideoSize {
        override val view = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setImageBitmap(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        }
        override val videoWidth = w
        override val videoHeight = h
        override var listener: CameraStream.Listener? = null
        private val main = Handler(Looper.getMainLooper())

        override fun start() {
            main.post { listener?.onFirstFrame(0); listener?.onFrameRendered() }
        }

        override fun setActive(active: Boolean) = Unit

        override fun close() {
            listener = null
        }
    }
}

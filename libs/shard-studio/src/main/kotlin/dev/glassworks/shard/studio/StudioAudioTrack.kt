/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.studio

import android.media.AudioTrack
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAudioTrack
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Robolectric's [AudioTrack] with the two writes it leaves out, 16-bit and float samples: without them each returns 0, and
 * a shard that plays its own sound looks broken here and works on a panel. Robolectric calls it by name.
 */
@Implements(AudioTrack::class)
public class StudioAudioTrack : ShadowAudioTrack() {
    /** `write(short[], …)`: how many samples it took. */
    @Implementation
    @Suppress("FunctionName", "UNUSED_PARAMETER") // Android's own names
    protected fun native_write_short(samples: ShortArray, from: Int, count: Int, format: Int, blocking: Boolean): Int {
        val bytes = ByteBuffer.allocate(count * Short.SIZE_BYTES).order(ByteOrder.nativeOrder())
        bytes.asShortBuffer().put(samples, from, count)
        return written(bytes, format, blocking, Short.SIZE_BYTES)
    }

    /** `write(float[], …)`: how many samples it took. */
    @Implementation
    @Suppress("FunctionName", "UNUSED_PARAMETER") // Android's own names
    protected fun native_write_float(samples: FloatArray, from: Int, count: Int, format: Int, blocking: Boolean): Int {
        val bytes = ByteBuffer.allocate(count * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        bytes.asFloatBuffer().put(samples, from, count)
        return written(bytes, format, blocking, Float.SIZE_BYTES)
    }

    private fun written(bytes: ByteBuffer, format: Int, blocking: Boolean, each: Int): Int =
        native_write_byte(bytes.array(), 0, bytes.capacity(), format, blocking).let { if (it < 0) it else it / each }
}

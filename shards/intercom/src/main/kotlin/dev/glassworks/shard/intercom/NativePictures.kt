/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import java.nio.ByteBuffer

/** The bridge's picture copy (native/jni/turn.c). [NativeBaresip.load] loads its library. */
internal object NativePictures {
    /**
     * One plane from [from] into the direct buffer [to], turned [degrees] clockwise and shrunk [shrink] times each
     * way, without its first [left] and [top] samples. 0, or an errno with nothing written.
     */
    @Suppress("LongParameterList") // a plane on each side, as Android describes them
    external fun turn(
        from: ByteArray, stride: Int, pixel: Int, width: Int, height: Int, degrees: Int, shrink: Int, left: Int, top: Int,
        to: ByteBuffer, toStride: Int, toPixel: Int, toWidth: Int, toHeight: Int,
    ): Int
}

/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Bundle

/**
 * Android's own H.264 encoder for a call: Constrained Baseline, which every door station and panel takes. Pictures
 * leave on its own thread, each keyframe behind its parameter sets, so the other side can start at any of them.
 *
 * [send] says when it wants a keyframe (the other side lost a picture). [failed]: the codec stopped by itself.
 */
internal class AvcEncoder(
    private val size: SendSize,
    private val send: (Picture) -> Boolean,
    private val failed: () -> Unit,
    log: (String) -> Unit,
) : PictureEncoder {
    private val codec: MediaCodec = open(size, log)
    private val stride: Int
    private val rows: Int
    @Volatile private var closed = false
    private val sender: Thread

    init {
        val input = runCatching { codec.inputFormat }.getOrNull()
        stride = input.int(MediaFormat.KEY_STRIDE, size.width)
        rows = input.int("slice-height", size.height)
        sender = Thread(::drain, "intercom-encoder").apply { start() }
    }

    private fun MediaFormat?.int(key: String, least: Int) =
        maxOf(least, runCatching { this?.takeIf { it.containsKey(key) }?.getInteger(key) }.getOrNull() ?: 0)

    override fun encode(picture: CameraPicture, ptsUs: Long) {
        // A busy encoder skips the frame: the next one is newer.
        val i = codec.dequeueInputBuffer(0)
        if (i < 0) return
        val capacity = codec.getInputBuffer(i)?.capacity() ?: 0
        val image = codec.getInputImage(i) ?: error("no input image")
        val planes = image.planes
        val sources = listOf(picture.y, picture.u, picture.v)
        for (p in 0..2) {
            val half = if (p == 0) 1 else 2
            val from = sources[p]
            val to = planes[p]
            val err = NativePictures.turn(
                from.bytes, from.stride, from.pixel, picture.width / half, picture.height / half, picture.degrees,
                size.shrink, size.left / half, size.top / half,
                to.buffer, to.rowStride, to.pixelStride, size.width / half, size.height / half,
            )
            if (err != 0) error("a plane didn't fit ($err)")
        }
        codec.queueInputBuffer(i, 0, minOf(capacity, stride * rows * 3 / 2), ptsUs, 0)
    }

    override fun close() {
        closed = true
        if (Thread.currentThread() !== sender) sender.join(CLOSE_WAIT_MS)
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }

    // A codec being released throws whatever it likes: only one that failed while in use matters.
    @Suppress("TooGenericExceptionCaught")
    private fun drain() {
        val info = MediaCodec.BufferInfo()
        val sets = ParameterSets()
        try {
            while (!closed) {
                val i = codec.dequeueOutputBuffer(info, DRAIN_WAIT_US)
                if (i < 0) continue
                val bytes = ByteArray(info.size)
                codec.getOutputBuffer(i)?.apply { position(info.offset) }?.get(bytes)
                codec.releaseOutputBuffer(i, false)
                val picture = sets.picture(bytes, info.flags, info.presentationTimeUs) ?: continue
                if (!closed && send(picture)) keyframe()
            }
        } catch (e: Exception) {
            if (!closed) failed()
        }
    }

    private fun keyframe() = codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })

    /** Keeps the encoder's SPS and PPS, which most give once, and puts them before every keyframe. */
    class ParameterSets {
        private var sets = ByteArray(0)

        fun picture(bytes: ByteArray, flags: Int, ptsUs: Long): Picture? {
            if (flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                sets = bytes
                return null
            }
            if (bytes.isEmpty()) return null
            val key = flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
            val data = if (key) sets + bytes else bytes
            return Picture(data, data.size, key, ptsUs)
        }
    }

    companion object {
        private const val CLOSE_WAIT_MS = 500L
        private const val DRAIN_WAIT_US = 50_000L
        /** A door station that never asks for a keyframe recovers from a loss within this. */
        private const val KEYFRAME_S = 2

        /** About 0.1 bit a pixel at the camera's rate: 1.4 Mbit/s at 1280x720. */
        fun bitrate(width: Int, height: Int): Int = (width * height * PanelCamera.FPS.toInt() / 10).coerceAtLeast(400_000)

        /** AOSP's test for a codec that runs on the CPU (`MediaCodecList::isSoftwareCodec`). */
        fun software(name: String): Boolean {
            val n = name.lowercase()
            return n.startsWith("omx.google.") || n.startsWith("c2.android.") || (!n.startsWith("omx.") && !n.startsWith("c2."))
        }

        /** The device's own encoder first, then Android's, whichever takes [size]. */
        @Suppress("TooGenericExceptionCaught") // configure and start throw whatever the vendor's codec does
        private fun open(size: SendSize, log: (String) -> Unit): MediaCodec {
            val names = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { it.isEncoder && MediaFormat.MIMETYPE_VIDEO_AVC in it.supportedTypes.map(String::lowercase) }
                .filter { COLOR_FormatYUV420Flexible in it.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).colorFormats }
                .map { it.name }.sortedBy(::software)
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size.width, size.height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate(size.width, size.height))
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                setInteger(MediaFormat.KEY_FRAME_RATE, PanelCamera.FPS.toInt())
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, KEYFRAME_S)
                setInteger(MediaFormat.KEY_PROFILE, CodecProfileLevel.AVCProfileBaseline)
                setInteger(MediaFormat.KEY_LEVEL, CodecProfileLevel.AVCLevel31)
            }
            for (name in names) {
                var codec: MediaCodec? = null
                try {
                    codec = MediaCodec.createByCodecName(name)
                    codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    codec.start()
                    log("camera on: ${size.width}x${size.height} with $name")
                    return codec
                } catch (e: Exception) {
                    log("$name refused ${size.width}x${size.height}: ${e.javaClass.simpleName}")
                    codec?.release()
                }
            }
            error("no H.264 encoder takes ${size.width}x${size.height}")
        }
    }
}

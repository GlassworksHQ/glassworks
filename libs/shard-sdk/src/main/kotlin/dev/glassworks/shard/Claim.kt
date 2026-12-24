/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

/**
 * A claim on one of the panel's shared devices: the speaker, the microphone or the camera ([ShardContext.speaker],
 * [ShardContext.microphone], [ShardContext.camera]). The panel and shard-sdk-testing implement it; later SDKs may add
 * members, abstract ones included.
 *
 * Holding the speaker quiets the panel's other audio, the way voice and video do. Holding the microphone makes voice's
 * wake word let go of it; open the microphone only while you hold it. Release a claim as soon as you're done, and
 * always in [Shard.stop]. Any thread.
 */
public interface Claim {
    /** Whether this shard holds the claim now. */
    public val isHeld: Boolean

    /**
     * True once the shard holds the claim. Taking a claim you hold is a no-op that returns true.
     * Take the microphone off the UI thread. A conversation refuses it immediately. Otherwise Core waits
     * up to two seconds for voice to release its recorder. On false (busy, unavailable or timed out),
     * nothing is queued and the shard must not open its recorder.
     *
     * The speaker isn't refused, even while a call or a conversation uses it. Before you start a sound, know whether
     * something else holds it: [ShardEvent.ClaimHeld] says so, both ways.
     */
    public fun take(): Boolean

    /** Lets go of the claim. Releasing one you don't hold does nothing. */
    public fun release()

    /**
     * Which of the panel's shared devices a claim is on ([ShardEvent.ClaimHeld]). Later SDKs may add kinds: keep an
     * `else` branch in a `when` over it.
     */
    public enum class Kind {
        /** The panel's speaker ([ShardContext.speaker]). */
        SPEAKER,

        /** The panel's microphone ([ShardContext.microphone]). */
        MICROPHONE,

        /** The panel's camera ([ShardContext.camera]). */
        CAMERA,
    }
}

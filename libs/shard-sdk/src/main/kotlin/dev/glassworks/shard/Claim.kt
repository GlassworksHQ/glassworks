/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

/**
 * A claim on one of the panel's shared devices, the speaker or the microphone ([ShardContext.speaker],
 * [ShardContext.microphone]). The panel implements it.
 *
 * Holding the speaker quiets the panel's other audio, the way voice and video do. Holding the microphone makes voice's
 * wake word let go of it; open the microphone only while you hold it. Release a claim as soon as you're done, and
 * always in [Shard.stop]. Any thread.
 */
public interface Claim {
    /** Whether this shard holds the claim now. */
    public val isHeld: Boolean

    /**
     * Takes the claim. Returns true when the shard holds it now, false when it can't (a voice conversation has the
     * microphone): try again later. Taking a claim you hold is a no-op that returns true.
     */
    public fun take(): Boolean

    /** Lets go of the claim. Releasing one you don't hold does nothing. */
    public fun release()
}

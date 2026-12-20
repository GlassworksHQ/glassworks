/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

/**
 * One short line about how the shard is doing, under its name on the Shards page, on the panel and on Manage
 * ([ShardContext.status]): "Connected to 2 panels", "Couldn't reach Immich". The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.
 *
 * Plain text in the shard's own words ([Words]), one line: a newline becomes a space, and a line longer than
 * [MAX_LENGTH] characters is cut with "…". The panel shows at most one change a second; a burst of changes shows the
 * last. It clears the line when the shard stops.
 */
public interface ShardStatus {
    /** How the line reads: fine, busy, or something the owner may need to fix. */
    public enum class State {
        /** It works: shown plainly. */
        OK,

        /** It's busy connecting, loading or retrying: shown as in progress. */
        WORKING,

        /** Something's wrong that the owner may fix (a password, an address): shown as a problem. */
        PROBLEM,
    }

    /** Shows [text] as the shard's line, in [state], in place of the one before. Safe from any thread. */
    public fun show(text: String, state: State)

    /** Takes the line away. Safe from any thread. */
    public fun clear()

    /** The limit. */
    public companion object {
        /** The longest line shown, in characters; a longer one is cut with "…". */
        public const val MAX_LENGTH: Int = 80
    }
}

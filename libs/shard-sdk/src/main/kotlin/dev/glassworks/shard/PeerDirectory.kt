/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

/**
 * This same shard's published peer value on the other Glassworks panels in this Home Assistant
 * ([ShardContext.peers]), and nothing else. The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.
 *
 * Publish yours as an enabled text sensor entity whose state starts with [prefix] (`<your shard id>-peer/`), at most
 * 255 characters (Home Assistant's limit for a state). Each other panel running the same shard does the same, and
 * [list] gives the current states of the Home Assistant sensors **from ESPHome devices** whose state starts with that
 * prefix: yours among them, so tell yours apart by what you put in it. Sensors from any other integration never count,
 * so another integration can't pose as a panel. The panel
 * reads them through its own Home Assistant sign-in, so they're as trustworthy as that Home Assistant; it never reads
 * any other state for you, and a panel not signed in to Home Assistant lists none. A panel that's off, or whose shard
 * stopped, drops out once Home Assistant shows its entity as unavailable. Ask again when you need it fresh (once a
 * minute, and on [ShardEvent.HomeAssistantConnected]): the panel allows 12 asks a minute. Off the main thread: [list]
 * asks Home Assistant.
 */
public interface PeerDirectory {
    /** What a published value must start with: `<your shard id>-peer/`. */
    public val prefix: String

    /**
     * The published values, now: each starts with [prefix]. Empty when there are none, or when the panel isn't signed in
     * to Home Assistant at all.
     *
     * @throws java.io.IOException when Home Assistant couldn't be asked just now (no answer, a read that failed, asked too
     *   often). Keep what you last read then: a moment's outage isn't "no panels".
     * @throws IllegalStateException on the main thread.
     */
    public fun list(): List<Peer>
}

/**
 * One published value ([PeerDirectory.list]).
 *
 * @property value The state of the panel's peer entity, as that panel published it, starting with
 *   [PeerDirectory.prefix].
 */
public class Peer(public val value: String) {
    /** A short description, for logs. */
    override fun toString(): String = "Peer(${value.substringBefore(' ')})"
}

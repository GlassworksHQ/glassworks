/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

/**
 * The panel's master volume ([ShardContext.volume]): the one level for everything the panel plays, the same one the
 * panel's Sound page, the Manage page and Home Assistant's speaker entity set. The panel and shard-sdk-testing implement it; later SDKs may add members, abstract ones included.
 *
 * Changing it changes the panel's volume for everyone, not only your shard's sound: offer it where a person asked
 * for it (a call's volume buttons), never on your own. [ShardEvent.VolumeGain] tells you each change, from here or
 * elsewhere. Any thread.
 */
public interface PanelVolume {
    /** The level, 0 to 1. 0 while the panel is muted. */
    public val level: Float

    /** Sets the level, 0 to 1. */
    public fun set(level: Float)

    /** One step up, as Home Assistant's volume button: a step of Android's media volume, or a tenth. */
    public fun stepUp()

    /** One step down, as Home Assistant's volume button: a step of Android's media volume, or a tenth. */
    public fun stepDown()
}

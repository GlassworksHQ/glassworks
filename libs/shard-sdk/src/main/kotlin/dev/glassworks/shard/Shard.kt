/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

import dev.glassworks.esphome.ApiEntity

/**
 * A shard: an add-on a panel owner installs, which runs inside Glassworks. Implement it in the class your manifest's
 * `main` names, with a public no-argument constructor.
 *
 * The panel makes one instance when the owner turns the shard on, calls [start], and calls [stop] when they turn it
 * off, when the panel's device restarts, or before an update or removal. A stopped instance is never started again:
 * the next start gets a new one. A shard that throws from any of these is logged and skipped; the panel and the other
 * shards carry on.
 *
 * **Binary stability.** Glassworks loads shards built against older SDKs. Members added to this interface in later
 * SDKs always have a body, compiled as a JVM default method, so a shard built today never meets an
 * `AbstractMethodError`.
 */
public interface Shard {
    /**
     * Starts the shard with what the panel gives it. Called on the main thread; return quickly and do slow work on a
     * thread of your own. [entities] is read after this returns.
     */
    public fun start(context: ShardContext)

    /** Stops the shard: release the speaker and microphone, dismiss overlays, end threads. Called on the main thread. */
    public fun stop()

    /**
     * The entities the shard adds to the panel's ESPHome device, which Home Assistant sees. Each object id must start
     * with the shard's prefix, `shard_<id>_` ([ShardContext.objectId] makes one): the panel leaves out any other.
     * Read after [start] and after each [ShardContext.entitiesChanged]. Their getters and setters run on the API's
     * threads, so make them thread-safe.
     */
    public fun entities(): List<ApiEntity> = emptyList()

    /** Something happened on the panel ([ShardEvent]). Called on any thread. Ignore events you don't know. */
    public fun onEvent(event: ShardEvent) {}
}

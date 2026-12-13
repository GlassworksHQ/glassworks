/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

/** The SDK itself. */
public object ShardSdk {
    /**
     * This SDK's `apiVersion`. Each SDK release that adds API raises it. A shard's manifest names the one it needs, and
     * a panel whose SDK is older refuses to install it, with a clear message instead of a crash.
     */
    public const val API_VERSION: Int = 1
}

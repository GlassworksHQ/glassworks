/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard

/** The SDK itself. */
public object ShardSdk {
    /**
     * The `apiVersion` of the SDK the panel provides: at run time, the panel's own, not the one a shard was built
     * against. Each SDK release that adds API raises it. A shard's manifest names the one it needs, and a panel whose
     * SDK is older refuses to install it, with a clear message instead of a crash. In a running shard,
     * [ShardContext.apiVersion] says the same.
     *
     * Not a `const`: a constant would be copied into each shard when it's built, and then say the shard's SDK.
     */
    public val API_VERSION: Int = 2
}

# Shards link against the SDK by name from their own dex, loaded at run time (core's ShardLoader), so a host that
# shrinks keeps its public API as is: names, members and signatures. Only dev.glassworks.shard itself (a single `*`),
# the package shards see; sub-packages stay shrinkable. A host also has to keep the parts of esphome-api and the Kotlin
# standard library that shards link against (docs/design/shards/README.md): that belongs with the host, not here.
# The Google Play build has no shard host (#2286), so none of this applies there.
-keep public class dev.glassworks.shard.* {
    public protected *;
}

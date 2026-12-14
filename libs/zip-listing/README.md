# zip-listing

A Kotlin/JVM reader for the ZIP central directory shared by [shard packages](../shard-format/README.md)
and frame bundles. `dev.glassworks.archive.ZipListing.read(file, maxBytes, maxEntries)` checks the
directory and returns the entries and their attributes. Each caller enforces its own entry and signature rules.

For example, list the regular files in an archive up to 1 MiB with at most 32 entries.

```kotlin
val entries = ZipListing.read(file, maxBytes = 1_048_576L, maxEntries = 32)
val names = entries.filter { it.isRegularFile }.map { it.name }
```

The size limit applies to the archive itself. Limit the bytes read from each entry separately when extracting.

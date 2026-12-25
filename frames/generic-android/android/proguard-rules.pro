# The Google Play build's own R8 rules (#2287). What each library reaches by name, its library keeps in its own
# consumer-rules.pro; this file has only what's the app's.

# Line numbers and source files stay, so Play's crash reports deobfuscate with the mapping file the Play upload carries.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Every class stays in its own package (its name in it is still obfuscated). AGP's optimize rules allow access
# modification, which lets R8 move any class it renames into one package with no name, and code that reads a class's
# package (snakeyaml's TypeDescription, VitroSentinel's stack check) or names a class by its package breaks only at run
# time, one path at a time. Measured on the Play bundle (#2287): about 3,500 classes moved without this, none with it,
# at no measurable size cost. The Play bundle check fails if any class lands in no package again.
-keeppackagenames **

# The shard host's classes keep their names (#2483): the Play bundle's check (tools/release/check_shard_dex.py) fails
# on any of the GitHub builds' loader, store or link classes by name, so one that ever came in must still be found.
-keepnames class dev.glassworks.shards.**

# The official shards compiled into this build (#2483). Intercom's native bridge (shards/intercom/native/jni) is bound
# to NativeBaresip by its JNI names, and calls back its onEvent and panelProof by name.
-keep class dev.glassworks.shard.intercom.NativeBaresip { *; }
-keep class dev.glassworks.shard.intercom.NativePictures { *; }

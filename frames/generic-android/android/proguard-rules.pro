# The Google Play build's own R8 rules (#2287). What each library reaches by name, its library keeps in its own
# consumer-rules.pro; this file has only what's the app's.

# Line numbers and source files stay, so Play's crash reports deobfuscate with the mapping file the Play upload carries.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

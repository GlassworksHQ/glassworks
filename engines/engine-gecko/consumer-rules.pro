# GeckoView's WebAuthn reaches Google Play services' FIDO API when it's there, and the AAR doesn't bring it (it's a
# compile-only dependency of GeckoView's). Without it R8 stops on the missing classes; the panel has no Play services
# FIDO, as an unshrunk build doesn't either, so they're absent at run time the same way.
-dontwarn com.google.android.gms.fido.**
-dontwarn com.google.android.gms.tasks.**

# Every GeckoRuntime start reads GeckoView's debug config (DebugConfig.fromFile) with snakeyaml, which GeckoView brings
# without rules: snakeyaml's TypeDescription reads its own package name in a static initializer (R8 moved it to no
# package, and the Play build crashed opening its first web page, #2287), and snakeyaml fills DebugConfig's fields by
# reflection.
-keep class org.yaml.snakeyaml.** { *; }
-keep class org.mozilla.gecko.util.DebugConfig { *; }

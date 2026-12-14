# GeckoView's WebAuthn reaches Google Play services' FIDO API when it's there, and the AAR doesn't bring it (it's a
# compile-only dependency of GeckoView's). Without it R8 stops on the missing classes; the panel has no Play services
# FIDO, as an unshrunk build doesn't either, so they're absent at run time the same way.
-dontwarn com.google.android.gms.fido.**
-dontwarn com.google.android.gms.tasks.**

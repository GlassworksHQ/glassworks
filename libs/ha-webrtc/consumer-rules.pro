# libwebrtc's native code calls its Java classes (and their members) by name through JNI. The prefixed build keeps
# them under livekit.org (webrtc-sdk/android's android-prefixed artifact).
-keep class livekit.org.webrtc.** { *; }
-keep class livekit.org.jni_zero.** { *; }
-dontwarn livekit.org.webrtc.**
# JniZero.setJniClassLoader names JniZeroJni, a class the prebuilt jar doesn't have (an unshrunk build lacks it too).
-dontwarn livekit.org.jni_zero.JniZeroJni

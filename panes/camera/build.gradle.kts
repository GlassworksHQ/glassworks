// The camera pane: presence, snapshots and the opt-in ONVIF/RTSP stream, with its page, pill and setup step (#117).
plugins {
    id("com.android.library")
    id("glassworks.android")
}

android {
    namespace = "dev.glassworks.panes.camera"
    // SharedCameraOnDeviceTest (src/androidTest): the hub and a shard's claim on a real camera, run by hand on a device or
    // an emulator with one (#2493).
    defaultConfig.testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
}

dependencies {
    implementation(project(":glassworks-pane-api"))
    implementation(project(":glassworks-core"))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("org.robolectric:robolectric:4.17")

    // The claim a shard holds (core's ShardCameraClaim) implements the SDK's ShardCamera.
    androidTestImplementation(project(":shard-sdk"))
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}

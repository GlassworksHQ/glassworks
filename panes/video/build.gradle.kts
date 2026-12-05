// The video pane: a full-screen player for a URL Home Assistant sends.
plugins {
    id("com.android.library")
    id("glassworks.android")
}

android {
    namespace = "dev.glassworks.panes.video"
}

dependencies {
    implementation(project(":glassworks-pane-api"))
    implementation(project(":glassworks-core"))
    // FCast: phones cast a link to the player (libs/urlcast, MIT).
    implementation(project(":urlcast"))
    // The same Media3 as the core's audio player (and GeckoView's): HLS adds live streams and Home Assistant's cameras.
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.11.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("org.robolectric:robolectric:4.17")
}

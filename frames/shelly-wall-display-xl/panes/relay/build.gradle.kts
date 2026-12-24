// The Shelly Wall Display XL's relay pane: its latching mains relay, the wall switch (SW) input and the four bezel
// buttons, as Home Assistant entities (frames/shelly-wall-display-xl/README.md, "Relay pane"). The drivers are small
// seams (RelayDriver, InputEventSource) so another Shelly panel with a relay can share the pane under the same entities.
plugins {
    id("com.android.library")
    id("glassworks.android")
}

android {
    namespace = "dev.glassworks.frames.shellyxl.relay"
}

dependencies {
    implementation(project(":glassworks-pane-api"))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("org.robolectric:robolectric:4.17")
}

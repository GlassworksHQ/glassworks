// Shared composition of the standard panes and dashboard engines for touchscreen panels.
plugins {
    id("com.android.library")
    id("glassworks.android")
}

android { namespace = "dev.glassworks.panel" }

dependencies {
    api(project(":glassworks-pane-api"))
    api(project(":glassworks-core"))
    implementation(project(":engine-gecko"))
    // Vitro (Settings → Labs), as in the generic app: it wraps GeckoView when it's on at the app's start.
    implementation(project(":engine-vitro"))
    // Vitro's cameras over WebRTC (libs/ha-webrtc on libwebrtc), registered when Vitro is on.
    implementation(project(":engine-vitro-webrtc"))
    // JavaScript in its cards, in a process without rights. Nothing of it is loaded until the setting is on and a card has some.
    implementation(project(":engine-vitro-scripts"))
    implementation(project(":pane-assist"))
    implementation(project(":pane-timers"))
    implementation(project(":pane-sendspin"))
    implementation(project(":pane-notifications"))
    implementation(project(":pane-video"))
    implementation(project(":pane-bluetooth-proxy"))
    implementation(project(":pane-diagnostics"))
    implementation(project(":esphome-api-android"))
    implementation(project(":improv"))
}

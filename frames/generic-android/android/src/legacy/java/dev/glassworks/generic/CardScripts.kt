package dev.glassworks.generic

/** The legacy build, for Android 6 and 7, has no script engine: cards with JavaScript stay in the web view. */
internal object CardScripts {
    fun register() = Unit
}

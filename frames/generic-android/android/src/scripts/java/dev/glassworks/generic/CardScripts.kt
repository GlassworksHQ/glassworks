package dev.glassworks.generic

import dev.glassworks.engine.vitro.scripts.engine.VitroScripts

/** The JavaScript in Vitro's cards, once the setting is on. Every build for Android 8 and newer has the engine for it. */
internal object CardScripts {
    fun register() = VitroScripts.register()
}

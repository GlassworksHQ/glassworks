/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko

import android.util.Log
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.util.concurrent.atomic.AtomicBoolean

/** The built-in extension Gecko answered with ([ensureRunning]). */
internal class BuiltIn(val extension: WebExtension?, private val installed: AtomicBoolean) {
    /**
     * True when it started only now, not with Gecko: installed for the first time, upgraded with the app, or installed
     * again to start. A page that began before that has none of its scripts, or the old version's, which are cut off.
     */
    val startedLate: Boolean get() = installed.get()
}

/**
 * [WebExtensionController.ensureBuiltIn], then a check that the extension is actually running (#1890).
 *
 * Gecko starts a built-in extension at launch only if `addonStartup.json.lz4` in the profile lists it. It writes that
 * file lazily (a second or so after an install). When the file is lost or never written, `extensions.json` still holds
 * the extension as installed and active, at the same version. `ensureBuiltIn` then sees nothing to install and answers
 * with an extension that never started: no content script on any page, so no `window.externalApp` and no sign-in.
 * Nothing in Gecko writes the startup file again, so every launch stays that way.
 *
 * Gecko answers with an empty `baseUrl` when the extension has no running policy. A healthy one has a policy from
 * Gecko's start, before `ensureBuiltIn` can answer. For that case [WebExtensionController.installBuiltIn] installs it
 * over itself: Gecko starts it and writes the startup file again.
 *
 * `ensureBuiltIn` doesn't say whether it installed anything: it does when the version differs from the installed one,
 * after an app update too. Gecko's add-on manager tells its delegate, and before that answer: `onInstalling` goes out
 * before the old version is stopped (XPIInstall's _activateAddon). At the same version neither is called.
 */
internal fun ensureRunning(controller: WebExtensionController, location: String, id: String, tag: String): GeckoResult<BuiltIn> {
    val installed = AtomicBoolean()
    controller.setAddonManagerDelegate(object : WebExtensionController.AddonManagerDelegate {
        override fun onInstalling(extension: WebExtension) = saw(extension)
        override fun onInstalled(extension: WebExtension) = saw(extension)
        private fun saw(extension: WebExtension) { if (extension.id == id) installed.set(true) }
    })
    return controller.ensureBuiltIn(location, id).then { ext ->
        if (ext == null || !notRunning(ext)) return@then GeckoResult.fromValue(BuiltIn(ext, installed))
        Log.w(tag, "Built-in extension $id is installed but not running; installing it again to start it (#1890)")
        installed.set(true)
        controller.installBuiltIn(location).map { started ->
            if (started != null && notRunning(started)) Log.e(tag, "Built-in extension $id still isn't running after installing it again")
            BuiltIn(started, installed)
        }
    }
}

/** Gecko's `baseURL` is empty when the extension has no running policy. A test's extension has no metadata: running. */
internal fun notRunning(ext: WebExtension): Boolean {
    val meta: WebExtension.MetaData? = ext.metaData
    return meta != null && meta.baseUrl.isNullOrEmpty()
}

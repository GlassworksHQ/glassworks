/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.gecko

import android.util.Log
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController

/** The built-in extension Gecko answered with, and whether it had to be installed again to start ([ensureRunning]). */
internal class BuiltIn(val extension: WebExtension?, val restarted: Boolean)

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
 */
internal fun ensureRunning(controller: WebExtensionController, location: String, id: String, tag: String): GeckoResult<BuiltIn> =
    controller.ensureBuiltIn(location, id).then { ext ->
        if (ext == null || !notRunning(ext)) return@then GeckoResult.fromValue(BuiltIn(ext, restarted = false))
        Log.w(tag, "Built-in extension $id is installed but not running; installing it again to start it (#1890)")
        controller.installBuiltIn(location).map { started ->
            if (started != null && notRunning(started)) Log.e(tag, "Built-in extension $id still isn't running after installing it again")
            BuiltIn(started, restarted = true)
        }
    }

/** Gecko's `baseURL` is empty when the extension has no running policy. A test's extension has no metadata: running. */
internal fun notRunning(ext: WebExtension): Boolean {
    val meta: WebExtension.MetaData? = ext.metaData
    return meta != null && meta.baseUrl.isNullOrEmpty()
}

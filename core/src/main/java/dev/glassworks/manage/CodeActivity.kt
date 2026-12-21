/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager

/**
 * Shows the panel's access code ([AccessCode]) full screen, as an ordinary activity: no overlay permission. Back
 * closes it. The manifest lets only adb's shell start it (WRITE_SECURE_SETTINGS, as for the main activity):
 * `adb shell am start -n <package>/dev.glassworks.manage.CodeActivity`, and with `--ez new true` for a new code.
 */
class CodeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val access = AccessCode.forApp(this)
        // Only on the first create: a turn of the screen must not make another new code.
        val code = if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_NEW, false)) access.regenerate() else access.current()
        val shown = PanelCode.Shown(code, PURPOSE, accessText("access.code.title"), Long.MAX_VALUE)
        setContentView(CodeOverlay.build(this, shown, { finish() }, touch = true))
    }

    companion object {
        const val EXTRA_NEW = "new"
        private const val PURPOSE = "access"
    }
}

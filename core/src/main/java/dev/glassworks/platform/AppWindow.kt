/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.platform

import android.animation.ValueAnimator
import android.annotation.TargetApi
import android.app.Activity
import android.graphics.Matrix
import android.os.Build
import android.view.RoundedCorner
import android.view.View

/** What newer Androids can do with an ordinary app's window (Glassworks Pocket's, #1878). */
internal object AppWindow {
    /**
     * Android 12 and later start an app with a splash of its icon, and leave it up until the app has drawn once. [gone]
     * is told then, with the view the icon is in while it's still there. False on an older Android, which has none.
     */
    fun onSplashEnd(activity: Activity, gone: (icon: View?) -> Unit): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        Api31.onSplashEnd(activity, gone)
        return true
    }

    /** Android's launch picture has the app's icon in its middle (Android 12), and isn't only the window's background. */
    val launchesWithIcon: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    /** The radius of the screen's own corners in pixels, 0 where Android doesn't say (before 12). */
    fun corner(view: View): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return 0f
        return Api31.corner(view)
    }

    /**
     * Animations run in this process now. A battery saver may end them all while the setting says they're on: Android 8's
     * own does. Cheap enough for every frame.
     */
    val animates: Boolean get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled()

    /** The process's animator duration scale on Android 13+, or 1f before that (read from Settings instead). */
    val durationScale: Float get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Api33.durationScale() else 1f

    /** ComposeShader checks for new native children after a local matrix change from Android 8 on. */
    val movingShaders: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

    /** Android 8's window renderer dithers gradients even where a path has zero coverage (#4709). */
    val dithersOutsidePaths: Boolean get() = Build.VERSION.SDK_INT in Build.VERSION_CODES.O..Build.VERSION_CODES.O_MR1

    /** The old window renderer can move a path mask by part of a pixel. Skia can snap it to a whole pixel (#4726). */
    val subpixelPathMasks: Boolean get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.P

    /** [turn] can move a view: Android 10 and later. */
    val turns: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /** Draws [view] through [matrix], with nothing laid out again; null puts it back. Nothing where it can't ([turns]). */
    fun turn(view: View, matrix: Matrix?) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) view.setAnimationMatrix(matrix)
    }

    /** Loaded only where these calls exist: a class that names them fails verification on an older Android. */
    @TargetApi(Build.VERSION_CODES.S)
    private object Api31 {
        fun onSplashEnd(activity: Activity, gone: (View?) -> Unit) = activity.splashScreen.setOnExitAnimationListener { splash ->
            gone(splash.iconView)
            splash.remove()
        }

        fun corner(view: View): Float = view.rootWindowInsets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius?.toFloat() ?: 0f
    }

    @TargetApi(Build.VERSION_CODES.TIRAMISU)
    private object Api33 {
        fun durationScale(): Float = ValueAnimator.getDurationScale()
    }
}

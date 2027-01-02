/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.testing

import android.app.Activity
import android.app.Application
import android.os.Bundle
import org.junit.rules.ExternalResource
import org.robolectric.RuntimeEnvironment
import org.robolectric.util.ReflectionHelpers

/**
 * Takes every activity a test made off the screen after it, with its window, so that nothing keeps it: what hears of the language
 * only while it's on the screen (the overlays) lets go of that then. Without, `Language`'s list keeps each overlay with its activity
 * until the test process ends, and Robolectric's themes of each are a megabyte and more. A test that goes through many screens
 * [end]s the last one before the next. Goes before what makes an activity as the test class is made.
 */
class EndsScreens : ExternalResource() {
    private val made = ArrayList<Activity>()

    init {
        RuntimeEnvironment.getApplication().registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) { made += activity }
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) { made -= activity }
        })
    }

    /** Takes what's open now away. */
    fun end() {
        for (a in made) {
            a.window.peekDecorView()?.takeIf { it.isAttachedToWindow }?.let(a.windowManager::removeViewImmediate)
            // Android's own list of activities, which only a whole destroy takes it off.
            val token = ReflectionHelpers.getField<Any?>(a, "mToken")
            ReflectionHelpers.getField<MutableMap<Any?, *>>(ReflectionHelpers.getField(a, "mMainThread"), "mActivities").remove(token)
        }
        made.clear()
    }

    public override fun after() = end()
}

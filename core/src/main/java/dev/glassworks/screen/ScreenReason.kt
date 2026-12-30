/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

/**
 * Why the screen wakes, goes off or stays on ([ScreenPolicy]). [log] is what logcat says, and what a hold is kept and let go
 * by; [why] is the kind, all that Manage's *Screen history* tells ([ScreenHistory], #5421): never a name.
 */
class ScreenReason private constructor(val log: String, val why: Why, val seconds: Int = 0) {
    /** Each has its words in every language (`ScreenDid`), or the app doesn't compile. */
    enum class Why {
        NEAR, TOUCH, KEY, BUTTON, POWER, IDLE, SLEEP_MODE, SETTINGS, HOME_ASSISTANT, MANAGE, CODE, APP,
        NOTIFICATION, TIMER, VOICE, CALL, SHARD, SETUP, NOT_READY, UPDATE, TEST,
    }

    override fun equals(other: Any?) = other is ScreenReason && other.log == log
    override fun hashCode() = log.hashCode()
    override fun toString() = log

    companion object {
        val TOUCH = ScreenReason("touch", Why.TOUCH)
        val KEY = ScreenReason("key", Why.KEY)
        val INTENT = ScreenReason("intent", Why.APP)
        val HOME_ASSISTANT = ScreenReason("home assistant", Why.HOME_ASSISTANT)
        /** Home Assistant's *Screen mode* went to "always" with the screen off. */
        val SCREEN_MODE = ScreenReason("screen mode", Why.HOME_ASSISTANT)
        val SETTINGS = ScreenReason("settings", Why.SETTINGS)
        val REMOTE_CONTROL = ScreenReason("remote_control", Why.MANAGE)
        val IDENTIFY = ScreenReason("identify", Why.MANAGE)
        val PANEL_CODE = ScreenReason("panel code", Why.CODE)
        val PANEL_CODE_SHOWN = ScreenReason("panel_code", Why.CODE)
        val NOTIFICATION = ScreenReason("notification", Why.NOTIFICATION)
        val TIMER = ScreenReason("timer", Why.TIMER)
        val VOICE = ScreenReason("voice", Why.VOICE)
        val VIDEO = ScreenReason("video", Why.CALL)
        val INTERCOM = ScreenReason("intercom", Why.CALL)
        val UPDATE = ScreenReason("update", Why.UPDATE)
        val SETUP = ScreenReason("setup", Why.SETUP)
        val SETUP_NO_TOUCH = ScreenReason("setup without touch", Why.SETUP)
        val SETUP_HOTSPOT = ScreenReason("setup-hotspot", Why.SETUP)
        val INSTALLER_WIFI = ScreenReason("installer wifi", Why.SETUP)
        val IMPROV = ScreenReason("improv", Why.SETUP)
        val IMPROV_IDENTIFY = ScreenReason("improv identify", Why.SETUP)
        /** Setup or the connecting screen is up, with no dashboard yet (#449). */
        val NOT_READY = ScreenReason("not ready", Why.NOT_READY)
        val SHARD = ScreenReason("shard", Why.SHARD)

        /** A shard's own, by what it passes. */
        fun shard(log: String) = ScreenReason(log, Why.SHARD)

        internal val VOICE_RUN = ScreenReason("voice run", Why.VOICE)
        internal val VOICE_SHOWN = ScreenReason("voice on screen", Why.VOICE)
        internal val TEST_HOLD = ScreenReason("test hold", Why.TEST)
        internal val BUTTON = ScreenReason("screen button", Why.BUTTON)
        /** Android lit the display or turned it off, for its power button or by itself: the app can't tell which. */
        val POWER = ScreenReason("screen on", Why.POWER)
        val APPROACH = ScreenReason("approach", Why.NEAR)
        internal val MODE = ScreenReason("mode", Why.SLEEP_MODE)
        fun idle(seconds: Int) = ScreenReason("idle ${seconds}s", Why.IDLE, seconds)
    }
}

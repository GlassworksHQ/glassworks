/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.gestures

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.EventEntity
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.shard.PanelEventKind
import dev.glassworks.shard.ScreenCorner
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.Shard
import dev.glassworks.shard.ShardContext
import dev.glassworks.shard.ShardEvent
import dev.glassworks.shard.ShardStatus
import dev.glassworks.shard.TouchGesture

/**
 * Touch gestures (#3919): each one the panel recognizes fires the "Gesture" event in Home Assistant, and can also
 * change the view, start Assist or keep the screen on. Anything more belongs in an automation. The panel recognizes
 * them and the dashboard gets every touch too.
 */
class GesturesShard : Shard {
    private lateinit var shard: ShardContext
    private lateinit var choices: Choices
    private lateinit var event: EventEntity
    private lateinit var offered: List<String>
    private val main = Handler(Looper.getMainLooper())
    private var stopped = false

    /** The view the dashboard shows, while something needs to know. Main thread. */
    private var view: String? = null

    /** The views asked for that the dashboard hasn't said it shows yet, oldest first. Main thread. */
    private val asked = ArrayDeque<String>()

    override fun start(context: ShardContext) {
        shard = context
        choices = Choices(context.prefs)
        val fingers = fingers(context.appContext)
        offered = if (fingers == 0) emptyList() else Gestures.offered(fingers)
        event = EventEntity(context.objectId("gesture"), context.words("gestures.event"), icon = "mdi:gesture-tap", eventTypes = Gestures.offered(maxOf(fingers, 1)))
        refresh()
    }

    override fun stop() {
        stopped = true
        main.removeCallbacksAndMessages(null)
        card?.dismiss()
    }

    override fun entities(): List<ApiEntity> = if (offered.isEmpty()) emptyList() else listOf(event)

    override fun onEvent(event: ShardEvent) {
        when (event) {
            is ShardEvent.GestureMade -> onMain { made(event.gesture) }
            is ShardEvent.ViewChanged -> onMain { arrived(event.path); settings() }
            is ShardEvent.SettingChanged, is ShardEvent.LanguageChanged -> onMain(::refresh)
            else -> {}
        }
    }

    /** Now when it's the main thread, so an answer comes right after its gesture. */
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == main.looper) { if (!stopped) block() } else main.post { if (!stopped) block() }
    }

    private fun made(gesture: TouchGesture) {
        val id = Gestures.idOf(gesture, if (choices.sequenceOn) choices.sequence() else null)?.takeIf { it in offered } ?: return
        shard.sendEvent(event, id)
        val problem = when (choices.does(id)) {
            Does.EVENT -> null
            Does.NEXT -> show(Views.next(choices.views(), headedFor(), 1), NO_VIEWS)
            Does.PREVIOUS -> show(Views.next(choices.views(), headedFor(), -1), NO_VIEWS)
            Does.VIEW -> show(choices.view(id).takeIf { it.isNotEmpty() }, "gestures.noView")
            Does.ASSIST -> if (shard.panel.startVoiceTurn()) null else shard.words("gestures.noAssist")
            Does.AWAKE -> if (shard.panel.wakeScreen()) null else shard.words("gestures.notAwake")
        }
        // Whoever made the gesture sees at once why nothing happened. The owner also finds it on the Shards page and on
        // top of this page, until a gesture works.
        if (problem == null) settled() else {
            shard.status.show(problem, ShardStatus.State.PROBLEM)
            card = shard.overlays.showText(shard.words("gestures.name.$id"), problem, OverlayOptions(timeoutMs = PROBLEM_MS))
        }
        if (problem != lastProblem) {
            lastProblem = problem
            settings()
        }
    }

    /** Nothing is wrong any more: the card and the status say so at once, too. */
    private fun settled() {
        card?.dismiss()
        card = null
        shard.status.clear()
    }

    /** Says why the last gesture did nothing, for a moment. */
    private var card: Overlay? = null

    /** What went wrong with the last gesture, in words, or null. */
    private var lastProblem: String? = null

    /** Shows [path]; what went wrong, or null. [missing] says there is none. */
    private fun show(path: String?, missing: String): String? = when {
        path == null -> shard.words(missing)
        // Also when it's the last view heard of: the panel doesn't say when the page leaves the dashboards.
        shard.panel.showView(path) -> { ask(path); null }
        else -> shard.words("gestures.cantShow", "path" to path)
    }

    /** The view the dashboard shows once it's done with what was asked: two quick flips are two steps. */
    private fun headedFor(): String? = asked.lastOrNull() ?: view

    private fun ask(path: String) {
        // The view it's at or going to already: the panel has nothing to say of it.
        if (path == headedFor()) return
        asked += path
        if (asked.size > MAX_VIEWS) asked.removeFirst()
    }

    /** The dashboard shows [path]: one asked for, and so those before it are done, or one the person opened. */
    private fun arrived(path: String) {
        val before = view
        view = path
        val at = asked.indexOf(path).takeIf { it >= 0 } ?: asked.indexOfFirst { Views.opens(it, path) }
        if (at >= 0) repeat(at + 1) { asked.removeFirst() }
        // From a dashboard's own address to the view Home Assistant picks there is still the same step.
        else if (before == null || !Views.opens(before, path)) asked.clear()
    }

    /** The settings as they are now, and only the panel's events they need. */
    private fun refresh() {
        if (choices.sequenceOn) choices.settleSequence()
        val kinds = when {
            offered.isEmpty() -> emptySet()
            usesViews() -> setOf(PanelEventKind.GESTURES, PanelEventKind.VIEW)
            else -> setOf(PanelEventKind.GESTURES)
        }
        if (PanelEventKind.VIEW !in kinds) { view = null; asked.clear() }
        // Said about the settings as they were, and in another language maybe.
        if (lastProblem != null) settled()
        lastProblem = null
        shard.panel.listen(kinds)
        settings()
    }

    private fun shown() = offered.filter { it != Gestures.SEQUENCE || choices.sequenceOn }
    private fun flips() = shown().any { choices.does(it) == Does.NEXT || choices.does(it) == Does.PREVIOUS }
    private fun usesViews() = flips() || shown().any { choices.does(it) == Does.VIEW }

    private fun settings() {
        val words = shard.words
        if (offered.isEmpty()) return shard.settings.show(listOf(Setting.Note(words("gestures.noTouch"))))
        shard.settings.show(buildList {
            add(Setting.Note(words("gestures.intro")))
            lastProblem?.let { add(Setting.Note(it)) }
            // Where the owner just chose it: on top of this long page nobody would see it come.
            var views = flips()
            if (usesViews()) view?.let { add(Setting.Note(words("gestures.now", "path" to it))) }
            for (id in offered) {
                if (id == Gestures.SEQUENCE) {
                    add(Setting.Switch(Choices.SEQUENCE_ON, words("gestures.sequence"), words("gestures.sequenceHint"), false, SettingEntity.NONE))
                    if (!choices.sequenceOn) continue
                    choices.sequence().let { corners -> corners.forEachIndexed { n, corner -> add(cornerRow(n, corners.getOrNull(n - 1), corner)) } }
                }
                add(Setting.Choice(id, words("gestures.name.$id"), "", Does.entries.map { Setting.Option(it.value, words("gestures.does.${it.value}")) },
                    Does.EVENT.value, SettingEntity.NONE))
                if (choices.does(id) == Does.VIEW) {
                    add(Setting.Text(Choices.viewKey(id), words("gestures.view"), words("gestures.viewHint"), "", SettingEntity.NONE))
                }
                if (views && (choices.does(id) == Does.NEXT || choices.does(id) == Does.PREVIOUS)) {
                    views = false
                    add(Setting.TextList(Choices.VIEWS, words("gestures.views"), words("gestures.viewsHint"), emptyList(), MAX_VIEWS))
                }
                // After the gesture's own fields, which belong right under it.
                if (id == "top_left_hold") add(Setting.Note(words("gestures.topLeft")))
            }
        })
    }

    private fun cornerRow(n: Int, before: ScreenCorner?, now: ScreenCorner) = Setting.Choice(
        Choices.cornerKey(n), shard.words("gestures.corner", "n" to n + 1), "",
        Choices.cornersAfter(before).map { Setting.Option(it.id, shard.words("gestures.at.${it.id}")) }, now.id, SettingEntity.NONE,
    )

    internal companion object {
        const val MAX_VIEWS = 20
        private const val PROBLEM_MS = 6_000L
        private const val NO_VIEWS = "gestures.noViews"

        /** How many fingers the touchscreen follows at once, up to three, as Android says; 0 without a touchscreen. */
        fun fingers(context: Context): Int = when {
            context.resources.configuration.touchscreen == Configuration.TOUCHSCREEN_NOTOUCH -> 0
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN_MULTITOUCH_JAZZHAND) -> 3
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN_MULTITOUCH_DISTINCT) -> 2
            else -> 1
        }
    }
}

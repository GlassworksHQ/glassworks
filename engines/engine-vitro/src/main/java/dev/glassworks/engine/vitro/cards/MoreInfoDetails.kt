/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.engine.ShowsPrivate
import dev.glassworks.engine.vitro.VitroFailures
import dev.glassworks.engine.vitro.compat.AttributeValues
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFeatures
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaYaml
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.HaStringCompare
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.OpenWindows
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.platform.Platform
import dev.glassworks.ui.Inter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** Home Assistant's details view of an entity (`ha-more-info-details.ts`, the same in 2026.10 to 2026.12), a child view of its dialog. */
internal object MoreInfoDetails {
    /** Where a long text is written and cut. Tests put their own. */
    internal var worker: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "vitro-details").apply { isDaemon = true } }

    fun open(host: MoreInfoHost, entityId: String, yamlMode: Boolean = false) {
        val ctx = host.ctx
        val view = MoreInfoDetailsView(ctx, entityId)
        val braces = FrameLayout(ctx.context).apply {
            addView(MdiIconView(ctx.context).apply { setIcon("mdi:code-braces", ctx.theme.primaryTextColor) }, FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
            applyHaRipple(this, 999f, ctx.theme.dark)
            VitroAccess.role(this, A11yRole.BUTTON, HaText.ui("ui.dialogs.more_info_control.toggle_yaml_mode"))
            setGuardedClickListener { view.toggleYaml() }
        }
        host.showChild(MoreInfoChild(
            title = HaText.ui("ui.dialogs.more_info_control.details"),
            content = view, headerAction = braces, bind = view::bind, release = view::release,
            rebuild = { open(host, entityId, view.showingYaml) },
        ))
        host.rebind()
        if (yamlMode) view.toggleYaml()
    }

    /** `new Date(seconds * 1000).toISOString()`, as Home Assistant's frontend keeps a state's times. */
    internal fun isoTime(seconds: Double): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date((seconds * 1000).toLong()))

    /** The whole entity as the view's editor has it. */
    internal fun yaml(s: EntityState): String = HaYaml.dump(linkedMapOf(
        "entity_id" to s.entityId, "state" to s.state, "last_changed" to isoTime(s.lastChanged), "last_updated" to isoTime(s.lastUpdated),
        "attributes" to s.attributes,
    ), HaYaml.Schema.YAML11)

    /** Whether [v]'s text is long enough to be written away from the main thread: more than [LONG] characters, about. */
    internal fun isLong(v: Any?): Boolean {
        var left = LONG
        fun take(x: Any?) {
            if (left < 0) return
            left -= if (x is String) x.length else 8
            when (x) {
                is Map<*, *> -> for ((k, y) in x) { if (left < 0) return; take(k); take(y) }
                is List<*> -> for (y in x) { if (left < 0) return; take(y) }
            }
        }
        take(v)
        return left < 0
    }

    private const val LONG = 2_000
}

/**
 * The entity's id, state and times, then its attributes by name, or all of it as YAML ([toggleYaml]).
 *
 * An attribute can hold a token or an address with a signature. While this is on screen nobody takes a picture of the page
 * ([ShowsPrivate]) nor do the recent apps, and no value of it is ever in a message: what fails here is reported by its kind.
 */
@SuppressLint("ViewConstructor")
internal class MoreInfoDetailsView(override val ctx: VitroCardContext, private val entityId: String) : FractionalColumn(ctx.context), GroupedRows, ShowsPrivate {
    private val theme = ctx.theme
    private var state: EntityState? = null
    private var yaml: YamlView? = null
    private var yamlText = ""

    /** Counts what was asked for. Written on the main thread, read by [made]'s worker. */
    @Volatile private var asked = 0

    /** What the lists were built of, and their values, by their place. */
    private var built: List<Any?>? = null
    private val values = ArrayList<PiecedValue>()
    private val order = HaStringCompare(Locale.forLanguageTag(HaLocale.current.language))

    private val near = Runnable { grow() }
    private val moved = ViewTreeObserver.OnScrollChangedListener { grow() }

    init {
        val pad = ctx.px(24f)
        setPadding(pad, pad, pad, pad)
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> later() }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnScrollChangedListener(moved)
        recents(false)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnScrollChangedListener(moved)
        recents(true)
        super.onDetachedFromWindow()
    }

    private fun recents(allowed: Boolean) {
        OpenWindows.activityOf(context)?.let { Platform.recentsPicture(it, allowed) }
    }

    fun release() {
        asked++
        ctx.main.removeCallbacks(copied)
        ctx.main.removeCallbacks(near)
    }

    fun bind(s: EntityState?) {
        state = s
        when {
            s == null -> clear()
            showingYaml -> {
                if (yaml == null) {
                    yaml = YamlView(ctx) { copy(yamlText, private = true) }.also { addView(it, LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
                }
                write(s)
            }
            else -> lists(s)
        }
    }

    // The choice belongs to Details even when the entity temporarily has no content to show.
    internal var showingYaml = false
        private set

    fun toggleYaml() {
        showingYaml = !showingYaml
        clear()
        bind(state)
    }

    private fun clear() {
        asked++
        removeAllViews()
        values.clear()
        built = null
        yaml = null
        yamlText = ""
        icon = null
    }

    /**
     * [make] here, or where long texts are written, then [show] what it made unless something else was asked since ([still],
     * read there too): what's out of date by the time its turn comes isn't made at all, so an entity that changes faster than
     * a small panel can write it doesn't pile up. What fails shows nothing, and is reported by its kind.
     */
    private fun <T : Any> made(long: Boolean, still: () -> Boolean, make: () -> T, show: (T) -> Unit) {
        if (!long) return contained(make)?.let(show) ?: Unit
        MoreInfoDetails.worker.execute {
            val made = if (still()) contained(make) else null
            if (made != null) ctx.main.post { if (still()) show(made) }
        }
    }

    private fun <T : Any> contained(make: () -> T): T? = runCatching(make).getOrElse { e ->
        VitroFailures.containOrThrow(e)
        VitroFailures.report("build", MoreInfoGuardFrame.TYPE, e)
        null
    }

    private fun write(s: EntityState) {
        val mine = ++asked
        val colors = YamlLines.Colors(theme)
        made(MoreInfoDetails.isLong(s.attributes), { mine == asked }, { MoreInfoDetails.yaml(s).let { it to YamlLines.pieces(it, colors) } }) { (text, pieces) ->
            yamlText = text
            yaml?.set(pieces)
            later()
        }
    }

    // ---- The lists ----

    private fun lists(s: EntityState) {
        val names = s.attributes.keys.map { it to HaDisplay.attributeName(s, it) }.sortedWith { a, b -> order.compare(a.second, b.second) }
        if (built != names) build(names)
        val facts = listOf(HaStateDisplay.formatEntityState(s), HaFormat.formatDateTimeWithSeconds((s.lastChanged * 1000).toLong()), HaFormat.formatDateTimeWithSeconds((s.lastUpdated * 1000).toLong()))
        facts.forEachIndexed { i, words -> values[i].set(TextPieces.cut(TextPieces.collapse(words, keepLines = false))) }
        names.forEachIndexed { i, (name, _) -> show(values[facts.size + i], s, name) }
        later()
    }

    private fun build(names: List<Pair<String, String>>) {
        clear()
        built = names
        heading(HaText.ui("ui.dialogs.more_info_control.entity"), on = this, top = 0f, normal = true)
        list(frame().apply {
            id()
            fact(HaText.ui("ui.dialogs.more_info_control.state"), value())
            fact(HaText.ui("ui.dialogs.more_info_control.last_changed"), value())
            fact(HaText.ui("ui.dialogs.more_info_control.last_updated"), value())
        })
        heading(HaText.ui("ui.dialogs.more_info_control.attributes"), on = this, top = 24f, normal = true)
        list(frame().apply {
            if (names.isEmpty()) {
                addView(text(ctx.pageSize(PageSize.M), theme.secondaryTextColor, Inter.REGULAR, "").apply {
                    text = HaText.ui("ui.common.none")
                    normalLineBox(this)
                    gravity = Gravity.CENTER
                    minHeight += ctx.px(24f)
                }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            names.forEachIndexed { i, (_, label) -> fact(label, value(), first = i == 0) }
        })
    }

    private fun value() = PiecedValue(ctx).also(values::add)

    /** `ha-attribute-value`, and `supported_features` by their names. */
    private fun show(view: PiecedValue, s: EntityState, name: String) {
        val v = s.attributes[name]
        if (name == "supported_features") HaFeatures.of(s.domain, v)?.let { return view.set(listOf(it.joinToString(", ").ifEmpty { HaText.ui("ui.common.none") })) }
        val link = AttributeValues.isLink(v)
        val mine = ++view.asked
        val page = asked
        val config = ctx.haConfig()
        made(MoreInfoDetails.isLong(v), { mine == view.asked && page == asked }, {
            TextPieces.cut(when {
                v == null -> HaText.ui("state.default.unknown")
                AttributeValues.isObject(v) -> TextPieces.collapse(HaYaml.dump(v), keepLines = true)
                else -> TextPieces.collapse(HaStateDisplay.attributeValue(s, name, v, config, translateOptionsList = true), keepLines = false)
            })
        }) { pieces ->
            view.set(pieces, link)
            if (link) view.setGuardedClickListener { ctx.performAction(ActionConfig("url", urlPath = v as String), null) } else view.setOnClickListener(null)
            if (!link) view.isClickable = false
            later()
        }
    }

    // ---- Copying ----

    private var icon: MdiIconView? = null
    private val copied = Runnable { icon?.setIcon("mdi:content-copy", theme.primaryTextColor) }

    /** The entity's id, a button that copies it: a check in its icon's place for 4 s. */
    private fun FractionalColumn.id() {
        val icon = MdiIconView(ctx.context).apply { setIcon("mdi:content-copy", theme.primaryTextColor); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        this@MoreInfoDetailsView.icon = icon
        val label = HaText.ui("ui.dialogs.more_info_control.entity_id")
        val value = PiecedValue(ctx).apply { set(listOf(entityId)) }
        fact(label, value, first = true, icon = icon).apply {
            applyHaRipple(this, 0f, theme.dark)
            VitroAccess.role(this, A11yRole.BUTTON, HaText.ui("ui.dialogs.more_info_control.copy_value", "label" to label, "value" to entityId))
            setGuardedClickListener {
                if (!copy(entityId, private = false)) return@setGuardedClickListener
                icon.setIcon("mdi:check", theme.color("success-color"))
                ctx.main.removeCallbacks(copied)
                ctx.main.postDelayed(copied, COPIED_MS)
            }
        }
    }

    /** [private]: Android 13 shows what was copied, but not this. False when Android didn't take it (a text of a megabyte). */
    private fun copy(words: String, private: Boolean): Boolean {
        val clip = ClipData.newPlainText("", words)
        if (private) Platform.markPrivate(clip)
        val took = runCatching { (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip) }
            .onFailure { VitroFailures.report("action", MoreInfoGuardFrame.TYPE, it) }.isSuccess
        ctx.showToast(if (took) HaToast(HaText.ui("ui.common.copied_clipboard"), durationMs = COPIED_MS) else HaToast.unsupported())
        return took
    }

    // ---- Long texts, as they're scrolled to ----

    private fun later() {
        ctx.main.removeCallbacks(near)
        ctx.main.post(near)
    }

    /** One more piece under each text that ends less than a page below what's on screen; its layout asks again. Of the YAML what's near. */
    private fun grow() {
        val scroll = generateSequence(parent) { it.parent }.firstOrNull { it is ScrollView } as? ScrollView ?: return
        if (scroll.height == 0 || isLayoutRequested) return
        yaml?.takeIf { it.isAttachedToWindow }?.let { y ->
            val at = android.graphics.Rect()
            scroll.offsetDescendantRectToMyCoords(y, at)
            y.show(scroll.scrollY - scroll.height - at.top, scroll.scrollY + 2 * scroll.height - at.top)
        }
        for (g in values) {
            if (!g.more || !g.end.isAttachedToWindow) continue
            val at = android.graphics.Rect(0, g.end.height, 0, g.end.height)
            scroll.offsetDescendantRectToMyCoords(g.end, at)
            if (at.top < scroll.scrollY + 2 * scroll.height) g.grow()
        }
    }

    private companion object {
        const val COPIED_MS = 4_000L
    }
}

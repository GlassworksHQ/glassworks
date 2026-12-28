/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.SidebarRow
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.applyHaRipple
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.SidebarPanel
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONObject
import kotlin.math.roundToInt

/** Each sidebar row's inset from the list's edge (ha-sidebar.ts `ha-md-list-item`'s 4 px margin), in CSS px. */
private const val ROW_INSET = 4
private const val ROW_STEP = (40 + 4) * 60

/** Under this height the app's rows scroll with the pages. */
private const val LOW_SCREEN_DP = 480

// The app's own rows (glassworks.dev/brand: sky #38bdf8, violet #a78bfa), over whatever the theme's sidebar is.
private const val APP_SKY = 0x1f38bdf8
private const val APP_VIOLET = 0x24a78bfa
private const val APP_EDGE = 0x33a78bfa
private const val APP_INK_DARK = 0xffc4b5fd.toInt()
private const val APP_INK_LIGHT = 0xff6d28d9.toInt()

/** ha-sidebar.ts, ha-user-badge.ts. The scrollable list and fixed footer have separate block margins. */
internal class SidebarRows(
    private val owner: VitroView, private val theme: ResolvedTheme, private val drawer: Boolean,
    private val expanded: Boolean, private val selected: String, private val safe: SafeArea = SafeArea.NONE,
) {
    private val context = owner.context
    private fun px(n: Int) = (owner.dp * n).roundToInt()
    private fun color(name: String, fallback: Int) = ThemeResolver.parseColor(theme.vars[name]) ?: fallback
    private val iconColor = color("sidebar-icon-color",
        ThemeResolver.parseColor("rgba(${theme.vars["rgb-primary-text-color"]}, 0.6)") ?: theme.secondaryTextColor)
    private val textColor = color("sidebar-text-color", theme.primaryTextColor)
    private val selectedColor = color("sidebar-selected-icon-color", theme.primaryColor)
    private val sidebarColor = color("sidebar-background-color", theme.color("card-background-color"))

    /**
     * ha-sidebar.ts: the selected row's `::before` is the selected color at `opacity: var(--dark-divider-opacity)`.
     * Over the opaque sidebar the browser blends that in float. An alpha fill premultiplies to 8 bits first, which
     * lands a channel a step off (#2198), so the opaque result is mixed here. A translucent selected color covers
     * its alpha's share of that opacity. A translucent sidebar keeps the alpha fill, as there's nothing opaque to mix
     * over. The mix assumes nothing translucent sits between the row and the sidebar column: the list and its scroll
     * have no background.
     */
    private val selectedFill = run {
        // "NaN" parses, and roundToInt() throws on it: it takes the default as other non-numbers do.
        val opacity = (theme.vars["dark-divider-opacity"]?.toFloatOrNull()?.takeUnless { it.isNaN() }?.coerceIn(0f, 1f) ?: 0.12f) *
            (selectedColor ushr 24) / 255f
        if (sidebarColor ushr 24 != 0xFF) return@run (selectedColor and 0xffffff) or ((opacity * 255).roundToInt() shl 24)
        fun mix(shift: Int): Int {
            val under = sidebarColor shr shift and 0xFF
            return (under + ((selectedColor shr shift and 0xFF) - under) * opacity).roundToInt() shl shift
        }
        (0xFF shl 24) or mix(16) or mix(8) or mix(0)
    }
    private val radius = ThemeResolver.parseDimensionDp(theme.vars["ha-border-radius-sm"], 4f) * owner.dp

    private val perPx = GeckoSnap.perPx(owner.dp)
    private val header = ThemeResolver.parseDimensionDp(theme.vars["header-height"], 56f)
    private val headerAu = (header * 60).roundToInt()
    private fun snap(au: Int) = GeckoSnap.snap(au, owner.dp)

    val labels = mutableListOf<View>()
    val controls = mutableListOf<View>()
    val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false }

    fun build(panels: List<SidebarPanel>, user: JSONObject?, notices: Int, problems: Int?, app: List<SidebarRow> = emptyList()): View {
        val list = column()
        // Anchor each list to its own edge. Rounding every 40 px row and 4 px gap separately
        // put the third label four device pixels low at 420 dpi. App rows add whole px in between.
        val start = headerAu + 8 * 60
        for ((index, panel) in panels.withIndex()) list.row(start + index * ROW_STEP, panel.path, panel.label(), panel.icon)
        // On a low screen (a phone on its side) the app's rows would leave the pages no room: with the pages then, to scroll.
        val low = context.resources.displayHeightDp < LOW_SCREEN_DP
        if (low && app.isNotEmpty()) list.appRows(app)
        val fixed = column()
        val last = -8 * 60 - ROW_STEP
        if (problems != null) fixed.row(last - 2 * ROW_STEP, "config", HaText.ui("panel.config"), "mdi:cog", problems)
        fixed.row(last - ROW_STEP, null, HaText.ui("ui.notification_drawer.title"), "mdi:bell", notices)
        if (!low && app.isNotEmpty()) fixed.appRows(app)
        fixed.row(last, "profile", (user?.opt("name") as? String).orEmpty(), null, user = user)
        // ha-sidebar.ts's safe area (#2208): the host's `padding-bottom`, the menu's height and `padding-top` from the
        // top inset, and each `ha-list-nav`'s `margin-left` from the left one (physical sides, as HA's CSS has them).
        return column().apply {
            isClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setBackgroundColor(sidebarColor)
            setPadding(0, 0, 0, safe.bottom)
            val menuHeight = (header * owner.dp).roundToInt()
            addView(menu(), LinearLayout.LayoutParams(MATCH_PARENT, menuHeight + safe.top))
            scroll.addView(list, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = snap(start) - menuHeight; bottomMargin = px(8); leftMargin = safe.left })
            addView(fixed, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(8); bottomMargin = -snap(-8 * 60); leftMargin = safe.left })
        }
    }

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun frame(w: Int, h: Int, offset: Int, align: Int = Gravity.START) =
        FrameLayout.LayoutParams(w, h, align or Gravity.CENTER_VERTICAL).apply { marginStart = px(offset) }

    private fun menu() = SidebarMenu(context) { owner.sidebar.editSidebar() }.apply {
        val name = "Home Assistant"
        // `.menu`: `padding-top` the top inset, its start padding past the left one (#2208).
        setPadding(safe.left, safe.top, 0, 0)
        setBackgroundColor(color("sidebar-menu-button-background-color", 0))
        val bar = FrameLayout(context)
        if (!drawer) {
            val button = owner.headerButton(HeaderAction.SIDEBAR, theme) { owner.sidebar.toggle() }
            button.tag = HeaderAction.SIDEBAR
            controls += button
            button.setIcon(if (expanded) "mdi:menu-open" else "mdi:menu", iconColor)
            if (owner.layoutDirection == View.LAYOUT_DIRECTION_RTL) button.scaleX = -1f
            bar.addView(button, frame(px(48), px(48), 4))
            holdFrom(button)
        } else {
            // The drawer's header has no button: it is the node TalkBack reaches for the hold, named as HA's title.
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = name
            holdFrom(this)
        }
        val rule = owner.px(1f).coerceAtLeast(1)
        if (expanded) {
            // ha-sidebar's menu clips a single line at the drawer edge, without an ellipsis.
            // From the menu's edge, drawn from its exact CSS origin (SidebarLabel, #2198).
            // `.menu` uses `box-sizing: border-box` with `border-bottom: 1px solid`, so its flex
            // content box is `header - border` tall (ha-sidebar.ts:673-685).
            val start = if (drawer) 20 else 55
            val title = label(name, theme.headerSize(true), 400,
                color("sidebar-menu-button-text-color", theme.primaryTextColor), SidebarLabel(context, owner.dp * start, 0, (headerAu - rule * perPx) / 2))
            labels += title
            title.ellipsize = null
            bar.addView(title, frame(MATCH_PARENT, MATCH_PARENT, start))
        }
        addView(bar, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(View(context).apply { setBackgroundColor(theme.dividerColor) }, FrameLayout.LayoutParams(MATCH_PARENT, rule, Gravity.BOTTOM))
    }

    private fun LinearLayout.row(topAu: Int, path: String?, name: String, icon: String?, count: Int = 0, user: JSONObject? = null) {
        val center = topAu - snap(topAu) * perPx + 20 * 60
        val active = path == selected
        val item = FrameLayout(context).apply {
            tag = path ?: "notifications"
            isFocusable = true
            isSelected = active
            contentDescription = if (count > 0) "$name, $count" else name
            if (active) background = GradientDrawable().apply {
                cornerRadius = radius
                setColor(selectedFill)
            }
            applyHaRipple(this, radius, theme.dark)
            if (user != null) addView(avatar(user, center - (px(40) - px(32)) / 2 * perPx), frame(px(32), px(32), 8))
            else if (icon != null) addView(MdiIconView(context).apply {
                setIcon(icon, if (active) selectedColor else iconColor)
            }, frame(px(24), px(24), 12))
            if (expanded) {
                val ink = if (active) selectedColor else textColor
                // From the sidebar's edge, past the row's own 4 px: one rounding of the whole offset, as two rounded parts
                // drift (148 for 147 at 2.625×), and the rest drawn as a shift (SidebarLabel, #2198).
                val start = ROW_INSET + if (user == null) 52 else 56
                val text = label(name, theme.headerSize(false), 500, ink, SidebarLabel(context, owner.dp * start, px(ROW_INSET), center))
                addView(text.also { labels += it }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.START or Gravity.CENTER_VERTICAL).apply {
                    marginStart = px(start) - px(ROW_INSET)
                    marginEnd = px(if (user != null) 0 else if (count > 0) 48 else 12)
                })
            }
            if (count > 0) badge(this, count)
            setOnClickListener {
                owner.sidebar.close()
                if (path == null) owner.sidebar.frontendAction(HeaderAction.NOTIFICATIONS)
                else owner.session?.navigate?.invoke("/$path")
            }
        }
        controls += item
        // `:host([narrow][expanded]) ha-list-item-button { width: calc(240px - var(--safe-area-inset-left)) }` (#2208),
        // at 0 where CSS clamps it: a layout width under 0 would be MATCH_PARENT (-1) or WRAP_CONTENT (-2).
        val width = if (drawer) (px(240) - safe.left).coerceAtLeast(0) else px(if (expanded) 248 else 48)
        addView(item, LinearLayout.LayoutParams(width, px(40)).apply {
            marginStart = px(ROW_INSET)
            bottomMargin = snap(topAu + ROW_STEP) - snap(topAu) - height
        })
    }

    /** The app's own rows, together on a tint of the brand's two lights: Home Assistant's rows are above and below. */
    private fun LinearLayout.appRows(rows: List<SidebarRow>) {
        val group = column().apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(APP_SKY, APP_VIOLET)).apply {
                cornerRadius = px(12).toFloat()
                setStroke(px(1).coerceAtLeast(1), APP_EDGE)
            }
        }
        for (row in rows) {
            val item = FrameLayout(context).apply {
                tag = "app:${row.key}"
                isFocusable = true
                contentDescription = row.label
                applyHaRipple(this, px(12).toFloat(), theme.dark)
                val glyph = "glassworks:${row.key}"
                if (MdiIcons.pathDataOrNull(glyph) != row.icon) MdiIcons.register(glyph, row.icon)
                addView(MdiIconView(context).apply { setIcon(glyph, if (theme.dark) APP_INK_DARK else APP_INK_LIGHT) }, frame(px(24), px(24), 12))
                if (expanded) {
                    val start = ROW_INSET + 52
                    val text = label(row.label, theme.headerSize(false), 500, textColor, SidebarLabel(context, owner.dp * start, px(ROW_INSET)))
                    addView(text.also { labels += it }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT, Gravity.START or Gravity.CENTER_VERTICAL).apply {
                        marginStart = px(start) - px(ROW_INSET)
                        marginEnd = px(40)
                    })
                    addView(MdiIconView(context).apply {
                        setIcon(if (row.leaves) "mdi:open-in-new" else "mdi:chevron-right", iconColor)
                        if (!row.leaves && owner.layoutDirection == View.LAYOUT_DIRECTION_RTL) scaleX = -1f
                    }, frame(px(18), px(18), 0, Gravity.END).apply { marginEnd = px(12) })
                }
                setOnClickListener { owner.sidebar.openAppRow(row) }
            }
            controls += item
            group.addView(item, LinearLayout.LayoutParams(MATCH_PARENT, px(44)))
        }
        val width = if (drawer) (px(240) - safe.left).coerceAtLeast(0) else px(if (expanded) 248 else 48)
        addView(group, LinearLayout.LayoutParams(width, WRAP_CONTENT).apply { marginStart = px(ROW_INSET); topMargin = px(4); bottomMargin = px(8) })
    }

    private fun label(value: String, size: Float, weight: Int, ink: Int, view: TextView = TextView(context)) = view.apply {
        text = value
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.START or Gravity.TOP
        includeFontPadding = false
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, size)
        cssTypeface = VitroFonts.typeface(context, weight, size, fontFamily = VitroFonts.familyFor(theme))
        setTextColor(ink)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun badge(item: FrameLayout, count: Int) {
        val size = theme.headerSize(false) * (if (expanded) 1f else 0.65f)
        val badge = label(count.toString(), size, 400, color("text-accent-color", theme.color("text-primary-color"))).apply {
            background = GradientDrawable().apply { cornerRadius = px(if (expanded) 16 else 8).toFloat(); setColor(theme.accentColor) }
            gravity = Gravity.CENTER
            val pad = px(if (expanded) 6 else 4)
            setPadding(pad, 0, pad, 0)
            minWidth = px(if (expanded) 20 else 16)
        }
        // Roboto normal in Gecko is 4/3 em, with 2px above and below. The compact
        // badge switches to --ha-line-height-expanded and has no block padding.
        val height = ((if (expanded) size * 4f / 3f + 4f else size * 2f) * owner.dp).roundToInt()
        val params = if (expanded) frame(WRAP_CONTENT, height, 0, Gravity.END).apply { marginEnd = px(12) }
            else FrameLayout.LayoutParams(WRAP_CONTENT, height, Gravity.TOP or Gravity.LEFT).apply {
                leftMargin = px(26)
                topMargin = px(4)
            }
        item.addView(badge, params)
    }

    private fun avatar(user: JSONObject, center: Int): View {
        val id = user.opt("id") as? String
        val pic = if (id == null) null else owner.store.all().values.firstOrNull { it.entityId.startsWith("person.") && it.attributes["user_id"] == id }?.entityPicture
        val shape = GradientDrawable().apply {
            cornerRadius = ThemeResolver.parseDimensionDp(theme.vars["ha-picture-border-radius"], 12f) * owner.dp
            setColor(theme.color("light-primary-color"))
        }
        if (pic != null) return ImageView(context).apply {
            background = shape
            clipToOutline = true
            scaleType = ImageView.ScaleType.CENTER_CROP
            owner.cardContext(theme, -1)?.let { ctx -> SmallPicture(ctx, this) { width to height }.load(pic) { it?.let(::setImageBitmap) } }
        }
        val letters = HaLogbook.initials((user.opt("name") as? String).orEmpty())
        return label(letters, if (letters.length > 2) 12f else 14f, 400,
            theme.color("text-light-primary-color"), SidebarLabel(context, centerAu = center)).apply { gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP; background = shape }
    }
}

/**
 * A sidebar label drawn from its exact CSS origin (#2198). Its view sits on the whole pixel its margin rounds to, and
 * its text is drawn [shiftX] device px over, where GeckoView starts it: the dock's 55 CSS px title is 82.5 px at 1.5×,
 * which a margin can only make 82 or 83. The shift is worked out from the laid-out position ([onLayout]: [exactStart]
 * less [containerStart] and the view's left), so drawing measures and allocates nothing, and the text keeps its own
 * glyph positions and paint ([CSS_TEXT_FLAGS]). Only left-to-right labels need the horizontal shift.
 *
 * Center text inside the row or avatar before rounding the baseline, in either direction (#4339). At 0.75x
 * Android puts a 13 px line 8 px into the 30 px row. GeckoView puts it at 8.5 and snaps its baseline down.
 * Place the line with TextView's own top inset so its bounds and baseline follow the text,
 * leaving the avatar background and the row's bounds in place.
 */
internal class SidebarLabel(
    context: Context,
    private val exactStart: Float? = null,
    private val containerStart: Int = 0,
    private val centerAu: Int? = null,
) : TextView(context) {
    var shiftX = 0f
        private set
    private var lineTop = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val dp = resources.displayMetrics.density
        val scale = 60f / (GeckoSnap.perPx(dp) * dp)
        val line = (textSize * 1.6f * 60f / dp).roundToInt()
        val center = centerAu ?: GeckoSnap.au(measuredHeight.toFloat(), dp) / 2
        val target = GeckoSnap.snap(center - line / 2 + GeckoSnap.baselineInLine(paint, line, dp, typeface, scale), dp)
        lineTop = (target - layout.getLineBaseline(0)).coerceAtLeast(0)
    }

    override fun getExtendedPaddingTop(): Int = lineTop

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        shiftX = if (exactStart == null || layoutDirection == View.LAYOUT_DIRECTION_RTL) 0f else exactStart - (containerStart + left)
    }

    override fun onDraw(canvas: Canvas) {
        if (shiftX == 0f) return super.onDraw(canvas)
        val save = canvas.save()
        canvas.translate(shiftX, 0f)
        super.onDraw(canvas)
        canvas.restoreToCount(save)
    }
}

/**
 * ha-sidebar.ts `.menu`, whose action handler has a hold (action-handler-directive.ts: 500 ms): the hold runs [onHold]
 * whether it starts on the title or on the toggle button. The button then sees its gesture cancelled, so a hold never
 * also docks or undocks the sidebar, and a move past the touch slop before the hold is a scroll or a swipe instead.
 */
internal class SidebarMenu(context: Context, private val onHold: () -> Unit) : FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    // The cancel also ends this layout's own touch target: the rest of the gesture reaches no child.
    private val hold = Runnable {
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, downX, downY, 0)
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
        onHold()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                removeCallbacks(hold)
                postDelayed(hold, HOLD_MS)
            }
            MotionEvent.ACTION_MOVE ->
                if (kotlin.math.abs(event.x - downX) > slop || kotlin.math.abs(event.y - downY) > slop) removeCallbacks(hold)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(hold)
        }
        // The title takes no touches of its own: keep this gesture to time its hold.
        return super.dispatchTouchEvent(event) || event.actionMasked == MotionEvent.ACTION_DOWN
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hold)
        super.onDetachedFromWindow()
    }

    /**
     * The hold for those who don't touch: TalkBack's "double-tap and hold" (a long-click action named as HA's editor)
     * and a long press of the D-pad's centre or Enter on [target], the header's focusable view. [target] never becomes
     * long-clickable, so View's own long press can't run beside the touch hold: one [onHold] per gesture either way.
     */
    fun holdFrom(target: View) {
        target.accessibilityDelegate = object : AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK, HeaderAction.EDIT_SIDEBAR.label))
            }

            override fun performAccessibilityAction(host: View, action: Int, args: Bundle?): Boolean {
                if (action != AccessibilityNodeInfo.ACTION_LONG_CLICK) return super.performAccessibilityAction(host, action, args)
                onHold()
                return true
            }
        }
        target.setOnKeyListener { view, code, event ->
            if (code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER && code != KeyEvent.KEYCODE_NUMPAD_ENTER) {
                return@setOnKeyListener false
            }
            // Only the first repeat past the long-press timeout carries FLAG_LONG_PRESS. The press ends with it, so the
            // release isn't a click: the button would also toggle the dock.
            if (event.action != KeyEvent.ACTION_DOWN || event.flags and KeyEvent.FLAG_LONG_PRESS == 0) return@setOnKeyListener false
            view.isPressed = false
            onHold()
            true
        }
    }

    companion object {
        /** action-handler-directive.ts's holdTime. */
        const val HOLD_MS = 500L
    }
}

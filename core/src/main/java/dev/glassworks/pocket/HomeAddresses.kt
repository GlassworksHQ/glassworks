/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.FocusFinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams.MATCH_PARENT
import android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
import android.widget.ScrollView
import dev.glassworks.auth.HaAuth.Checked
import dev.glassworks.engine.TypingField
import dev.glassworks.i18n.Catalog
import dev.glassworks.platform.PaneTitle
import dev.glassworks.pocket.setup.TypedAddress
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.OverlayLook

private val T = Catalog("pocket")

/** Connection order for one home. New origins have to answer as the same Home Assistant before they can be used. */
@SuppressLint("ViewConstructor")
internal class HomeAddresses(context: Context, look: OverlayLook, private val home: () -> Home?, private val actions: Actions) : LinearLayout(context) {
    interface Actions {
        /** Asks at each of [urls] for the home's own Home Assistant. What it returns ends that: nothing more goes out, nor comes back. */
        fun check(where: Where, urls: List<String>, done: (Checked) -> Unit): () -> Unit

        fun set(previous: HomeRoute?, route: HomeRoute): Boolean
        fun signInThere(previous: HomeRoute?, route: HomeRoute)
        fun heard(): Boolean
        fun inUse(): String?
        fun shift(route: HomeRoute, by: Int)
        fun forget(route: HomeRoute)
        fun restoreSuggestions()

        /** The Wi-Fi that the phone is on, if that isn't known as the home's for sure. */
        fun mayBeHere(): HomeNetwork?

        /** Someone says that [on] is the home's, which they were asked about. False when the phone is on another one by now. */
        fun here(on: HomeNetwork): Boolean

        /** Whether the phone's VPN leads to the address at home. */
        fun vpn(home: Boolean)

        /** The sign at the top, which does what Android's Back does. */
        fun back()
    }

    private val ui = Glass(context, look.colors)
    private val c = ui.colors
    private val rose = look.glassRose
    /** The accent as small words, which on a light ground have to be darker than a line in it. */
    private val accent = look.glassLabel
    private fun px(v: Int) = ui.px(v.toFloat())
    private val body = LinearLayout(context).apply { orientation = VERTICAL; setPadding(px(20), px(8), px(20), px(24)) }

    /** The one that's being changed, or null on the first screen. */
    private var changing: Where? = null
    private var adding = false
    var reordered = false
        private set

    /** What the first screen said last ([says]). */
    private var said: List<Any?>? = null

    /** Ends the check that's on its way. */
    private var stop: () -> Unit = {}

    init {
        orientation = VERTICAL
        setBackgroundColor(c.bg)
        addView(PocketSettings.Sign(context, PocketSettings.Sign.BACK, c.tx).apply {
            contentDescription = T("pocket.homes.close")
            isFocusable = true
            isClickable = true
            saysButton()
            setOnClickListener { actions.back() }
        }, LayoutParams(px(48), px(48)).apply { setMargins(px(6), px(6), 0, 0) })
        addView(ScrollView(context).apply { isVerticalScrollBarEnabled = false; isFocusable = false; addView(body) }, LayoutParams(MATCH_PARENT, 0, 1f))
        show(null)
    }

    /** One screen back. False on the first one. */
    fun back(): Boolean = (changing != null || adding).also { if (it) show(null) }

    /** Home Assistant said something of itself, or someone else changed the homes. The same as before stays, and TalkBack where it is. */
    fun changed() {
        if (changing != null || adding || says() == said) return
        redrawn = SystemClock.elapsedRealtime()
        body.removeAllViews()
        listAddresses()
    }

    /** When it was drawn anew with nobody asking for it: a tap that was on its way is about what was there before. */
    private var redrawn = 0L

    /** What the first screen says, of what may change. */
    private fun says() = home()?.let { listOf(it.routes, it.base, it.hiddenSuggestions, it.vpnHome, actions.inUse(), actions.heard(), actions.mayBeHere()?.which) }

    private fun show(where: Where?, previous: HomeRoute? = null) {
        stop()
        adding = false
        changing = where
        body.removeAllViews()
        if (where == null) listAddresses() else change(where, previous)
        if (isAttachedToWindow) arrive()
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    /** TalkBack starts at the title. */
    private fun arrive() = post {
        if (!isAttachedToWindow) return@post
        if (!isInTouchMode) body.requestFocus()
        body.getChildAt(0)?.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        arrive()
    }

    /** Nothing under it gets a touch. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) = true

    override fun focusSearch(focused: View?, direction: Int): View? = FocusFinder.getInstance().findNextFocus(this, focused, direction) ?: focused

    private fun title(words: String): View {
        PaneTitle.set(this, words)
        return ui.heading(28f).apply { text = words; PaneTitle.heading(this) }.also { body.addView(it, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(20) }) }
    }

    private fun says(words: String, ink: Int = c.mu, sp: Float = 15f, under: Int = 16) = ui.text(sp, ink).apply { text = words; setLineSpacing(px(3).toFloat(), 1f) }
        .also { body.addView(it, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(under) }) }

    /** Good to know of an address that works: quiet, with an open lock. Red is only for what keeps one from being saved. */
    private fun caution(words: String, sp: Float): View = LinearLayout(context).apply {
        addView(PocketSettings.Sign(context, PocketSettings.Sign.OPEN, c.mu).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }, LayoutParams(px(16), px(16)).apply { marginEnd = px(7) })
        addView(ui.text(sp, c.mu).apply { text = words; setLineSpacing(px(2).toFloat(), 1f) }, LayoutParams(0, WRAP_CONTENT, 1f))
    }

    private fun listAddresses(focus: String? = null) {
        val h = home() ?: return
        said = says()
        title(T("pocket.addresses.title"))
        says(T("pocket.addresses.body"))
        val routes = h.routes
        val active = actions.inUse()
        routes.forEachIndexed { index, route ->
            val row = address(h, route, index, routes.size, route.url == active)
            body.addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(10) })
            if (focus == route.url) row.post {
                if (row.isAttachedToWindow) {
                    val cell = row.getChildAt(0)
                    if (!isInTouchMode) cell.requestFocus()
                    cell.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
                    row.requestRectangleOnScreen(android.graphics.Rect(0, 0, row.width, row.height))
                }
            }
        }
        if (routes.isEmpty()) says(T("pocket.addresses.none"))
        if (h.hiddenSuggestions.isEmpty() && (h.atHome == null || h.away == null)) {
            val hint = when {
                !actions.heard() -> T("pocket.addresses.unknown")
                h.away == null -> T("pocket.addresses.none.away")
                else -> T("pocket.addresses.none.home")
            }
            says(hint, sp = 13.5f, under = 12)
        }
        body.addView(ui.ghost(T("pocket.reach.add")).apply { setOnClickListener { addAddress() } }, top(4))
        if (h.hiddenSuggestions.isNotEmpty()) body.addView(ui.plain(T("pocket.addresses.restore")).apply {
            setOnClickListener { actions.restoreSuggestions(); show(null) }
        }, top(6))
        if (h.atHome != null) vpn(h.vpnHome)
        actions.mayBeHere()?.let { on ->
            body.addView(ui.ghost(T("pocket.reach.here")).apply {
                setOnClickListener {
                    if (SystemClock.elapsedRealtime() - redrawn > HomeWord.LATE_TAP_MS && !actions.here(on)) show(null)
                }
            }, top(14))
        }
    }

    private fun ripple(radius: Float) = android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(OverlayLook.withAlpha(c.tx, 0.12f)), null,
        ui.surface(radius, Color.WHITE, Color.TRANSPARENT),
    )

    private fun address(h: Home, route: HomeRoute, index: Int, size: Int, active: Boolean): LinearLayout {
        val where = route.where
        val url = route.url
        val primary = url == h.base
        val from = when {
            route.address.source == HomeFacts.SOURCE -> T("pocket.addresses.reported")
            primary && !route.address.checked -> T("pocket.addresses.first")
            else -> T("pocket.addresses.typed")
        }
        val card = LinearLayout(context).apply {
            background = ui.surface(16f)
            gravity = Gravity.CENTER_VERTICAL
        }
        val cell = LinearLayout(context).apply {
            orientation = VERTICAL
            minimumHeight = px(84)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(16), px(14), px(8), px(14))
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(ui.text(13f, if (active) accent else c.mu, Inter.MEDIUM).apply {
                    text = (index + 1).toString()
                    gravity = Gravity.CENTER
                    background = ui.surface(12f, if (active) OverlayLook.withAlpha(c.a, 0.15f) else c.s2, Color.TRANSPARENT)
                    minimumWidth = px(24)
                    minimumHeight = px(24)
                    setPadding(px(3), 0, px(3), 0)
                    contentDescription = T("pocket.addresses.position", "index" to index + 1, "count" to size)
                })
                addView(ui.text(13f, c.mu, Inter.MEDIUM).apply { text = label(where) }, LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = px(8) })
            }, top(0))
            addView(ui.text(16f).apply { text = url; textDirection = TEXT_DIRECTION_LTR }, top(7))
            if (active) addView(ui.text(13f, accent, Inter.MEDIUM).apply { text = T("pocket.addresses.using") }, top(5))
            addView(ui.text(12.5f, c.mu).apply { text = from }, top(4))
            if (!primary && !route.address.checked) addView(ui.text(12.5f, c.mu).apply { text = T("pocket.addresses.unchecked") }, top(4))
            val only = when {
                HomeReach.needsVpn(h, url) -> T("pocket.reach.vpnOnly")
                where == Where.AWAY && HomeReach.onlyAtHome(h, url) ->
                    if (readable(url)) T("pocket.reach.homeOnly") else T("pocket.addresses.homeOnly")
                else -> null
            }
            if (only != null) addView(ui.text(12.5f, c.mu).apply { text = only }, top(4))
            if (where == Where.AWAY && readable(url)) addView(caution(T("pocket.addresses.plain"), 12.5f), top(6))
            isFocusable = true
            background = ripple(16f)
            saysButton()
            setOnClickListener { show(where, route) }
        }
        card.addView(cell, LayoutParams(0, WRAP_CONTENT, 1f))
        if (size > 1) card.addView(LinearLayout(context).apply {
            orientation = VERTICAL
            if (index > 0) addView(shift(route, -1), LayoutParams(px(48), px(48)))
            if (index + 1 < size) addView(shift(route, 1), LayoutParams(px(48), px(48)))
        }, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = px(4) })
        return card
    }

    private fun shift(route: HomeRoute, by: Int) = PocketSettings.Sign(context, PocketSettings.Sign.DOWN, c.tx).apply {
        if (by < 0) rotation = 180f
        contentDescription = if (by < 0) T("pocket.addresses.up", "address" to route.url) else T("pocket.addresses.down", "address" to route.url)
        isFocusable = true
        background = ripple(24f)
        saysButton()
        setOnClickListener {
            actions.shift(route, by)
            reordered = true
            body.removeAllViews()
            listAddresses(focus = route.url)
        }
    }

    private fun addAddress() {
        adding = true
        body.removeAllViews()
        title(T("pocket.reach.add"))
        for (where in Where.entries) {
            body.addView(LinearLayout(context).apply {
                background = ui.surface(16f)
                foreground = ripple(16f)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(16), px(16), px(12), px(16))
                addView(LinearLayout(context).apply {
                    orientation = VERTICAL
                    addView(ui.text(16f, c.tx, Inter.MEDIUM).apply { text = label(where) })
                    addView(ui.text(14f, c.mu).apply {
                        text = if (where == Where.AT_HOME) T("pocket.addresses.addHome") else T("pocket.addresses.addAway")
                        setLineSpacing(px(2).toFloat(), 1f)
                    }, top(6))
                }, LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = px(12) })
                addView(PocketSettings.Sign(context, PocketSettings.Sign.BACK, c.mu).apply {
                    rotation = 180f
                    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LayoutParams(px(24), px(24)))
                isFocusable = true
                saysButton()
                setOnClickListener { show(where) }
            }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(10) })
        }
        arrive()
    }

    /** Only someone who has a VPN into the house knows that it leads there. */
    private fun vpn(on: Boolean) {
        val toggle = ui.toggle(on, T("pocket.reach.vpn")).apply { isClickable = false; isFocusable = false; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        body.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(56)
            setPadding(px(16), px(10), px(16), px(10))
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                addView(ui.text(15f).apply { text = T("pocket.reach.vpn") })
                addView(ui.text(12.5f, c.mu).apply { text = T("pocket.reach.vpn.body"); setLineSpacing(px(2).toFloat(), 1f) }, top(4))
            }, LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = px(14) })
            addView(toggle)
            isFocusable = true
            accessibilityDelegate = object : AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.Switch"
                    info.isCheckable = true
                    @Suppress("DEPRECATION")
                    info.isChecked = toggle.checked
                }
            }
            setOnClickListener { toggle.checked = !toggle.checked; actions.vpn(toggle.checked) }
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private fun top(dp: Int) = LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(dp) }
    private fun label(where: Where) = if (where == Where.AT_HOME) T("pocket.addresses.home") else T("pocket.addresses.away")

    /** Over plain http, and not just inside the house. */
    private fun readable(url: String?) = url != null && url.startsWith("http://") && !TypedAddress.atHome(TypedAddress.shown(url))

    // ---- one of them

    private fun change(where: Where, previous: HomeRoute?) {
        val h = home() ?: return
        val now = previous?.url
        val title = title(label(where))
        val example = if (where == Where.AT_HOME) "homeassistant.local:8123" else "https://home.example.com"
        val field = TypingField(context).apply {
            setText(now.orEmpty())
            hint = example
            id = View.generateViewId() // TalkBack says the title as its label, and what's in it
            title.labelFor = id
            textSize = 16f
            typeface = Inter.typeface(context, Inter.REGULAR, 16f)
            setTextColor(c.tx)
            setHintTextColor(c.fa)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            background = ui.surface(14f)
            setPadding(px(16), px(15), px(16), px(15))
        }
        body.addView(field, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(8) })
        val plain = caution(T("pocket.addresses.plain"), 13.5f).also { body.addView(it, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(6) }) }
        val wrong = says("", rose, 13.5f, 6).apply { visibility = GONE; accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
        fun plainly() = field.text.toString().trim().startsWith("http://", ignoreCase = true)
        // The scheme in a migrated address was filled in by Pocket. Only an explicit choice can allow it away.
        fun needsConsent() = where == Where.AWAY && previous?.address?.plain == false && readable(now) && plainly()
        var edited = false
        fun explicitHttp() = if (edited || previous == null || needsConsent()) plainly() else previous.address.plain
        fun action() = if (needsConsent()) T("pocket.addresses.allowHttp") else T("pocket.addresses.save")
        val save = ui.primary(action())
        // Its Home Assistant can't be asked, or takes the sign-in nowhere else: a sign-in there is all that's left.
        var there: String? = null
        val signIn = ui.ghost(T("pocket.addresses.signIn")).apply { visibility = GONE; setOnClickListener { there?.let { actions.signInThere(previous, manualRoute(where, it, explicitHttp())) } } }
        fun offer(url: String?) { there = url; signIn.visibility = if (url == null) GONE else VISIBLE }
        fun say(words: String?) { wrong.text = words.orEmpty(); wrong.visibility = if (words == null) GONE else VISIBLE }
        fun typed() {
            say(null)
            offer(null)
            save.text = action()
            plain.visibility = if (where == Where.AWAY && TypedAddress.candidates(field.text.toString()).any(::readable)) VISIBLE else GONE
        }
        fun duplicate(url: String) = home()?.routes?.any { it.url != now && it.url == url } == true
        fun keep(url: String) {
            if (duplicate(url)) return say(T("pocket.addresses.duplicate"))
            val explicit = explicitHttp()
            val route = if (previous?.url == url) {
                previous.copy(address = previous.address.copy(checked = true, plain = explicit))
            } else manualRoute(where, url, explicit)
            if (actions.set(previous, route)) show(null)
            else say(T("pocket.homes.notSaved"))
        }
        fun check() {
            if (!save.isEnabled) return
            val text = field.text.toString()
            TypedAddress.serverHint(text)?.let { return say(it) }
            val urls = TypedAddress.candidates(text)
            when {
                urls.isEmpty() -> return say(T("pocket.setup.address.wrong", "example" to example))
                where == Where.AWAY && urls.all { HomeFacts.onlyThere(TypedAddress.shown(it)) } -> return say(T("pocket.addresses.homeOnly"))
                duplicate(urls.first()) -> return say(T("pocket.addresses.duplicate"))
                now != null && now == urls.first() && (now == h.base || previous.address.checked) -> {
                    if (where == Where.AWAY && !previous.address.plain && explicitHttp()) keep(now)
                    else show(null)
                    return
                }
            }
            say(null)
            offer(null)
            context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
            save.isEnabled = false
            field.isEnabled = false // what's checked is what's saved
            save.text = T("pocket.addresses.checking")
            stop = actions.check(where, urls) { found ->
                save.isEnabled = true
                field.isEnabled = true
                save.text = action()
                val used = now == h.base
                when (found) {
                    is Checked.Same -> keep(found.url)
                    Checked.Another -> say(T("pocket.addresses.another"))
                    Checked.HomeOnly -> say(T("pocket.addresses.localUser"))
                    is Checked.Bound -> { say(T("pocket.addresses.bound", "host" to found.host)); offer(found.url) }
                    is Checked.CantAsk -> { say(if (used) T("pocket.addresses.moved") else T("pocket.addresses.cantAsk")); offer(found.url) }
                    Checked.NoAnswer -> say(if (where == Where.AT_HOME) T("pocket.addresses.noAnswer.home") else T("pocket.addresses.noAnswer.away"))
                }
            }
        }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable?) { edited = true; typed() }
        })
        typed()
        field.setOnEditorActionListener { _, _, _ ->
            if (needsConsent()) {
                context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
                save.requestFocus()
            } else check()
            true
        }
        save.setOnClickListener { check() }
        body.addView(save, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(10) })
        body.addView(signIn, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(10) })
        if (previous != null && (now != h.base || h.alternatives.any(h::canUseAlternate))) body.addView(ui.ghost(T("pocket.addresses.forget")).apply {
            setOnClickListener { actions.forget(previous); show(null) }
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(10) })
    }
}

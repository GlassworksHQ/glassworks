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

/**
 * The open home's two addresses, over the whole screen: the one on its own network and the one from anywhere else, where each
 * came from, and a way to change them. A changed one has to answer as the same Home Assistant first ([Actions.check]).
 */
@SuppressLint("ViewConstructor")
internal class HomeAddresses(context: Context, look: OverlayLook, private val home: () -> Home?, private val actions: Actions) : LinearLayout(context) {
    interface Actions {
        /** Asks at each of [urls] for the home's own Home Assistant. What it returns ends that: nothing more goes out, nor comes back. */
        fun check(where: Where, urls: List<String>, done: (Checked) -> Unit): () -> Unit

        /** [url] is the home's from now on, [where]. [plain]: someone typed its "http://". */
        fun set(where: Where, url: String, plain: Boolean)

        /** Nothing can say whether [url] is the home's Home Assistant: its login page there. */
        fun signInThere(where: Where, url: String, plain: Boolean)

        /** Whether Home Assistant has said which addresses it has. */
        fun heard(): Boolean

        /** Nothing typed any more: what Home Assistant says of itself, if it says one. */
        fun forget()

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
    private fun px(v: Int) = ui.px(v.toFloat())
    private val body = LinearLayout(context).apply { orientation = VERTICAL; setPadding(px(20), px(8), px(20), px(24)) }

    /** The one that's being changed, or null on the first screen. */
    private var changing: Where? = null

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
    fun back(): Boolean = (changing != null).also { if (it) show(null) }

    /** Home Assistant said something of itself, or someone else changed the homes. The same as before stays, and TalkBack where it is. */
    fun changed() {
        if (changing != null || says() == said) return
        redrawn = SystemClock.elapsedRealtime()
        body.removeAllViews()
        both()
    }

    /** When it was drawn anew with nobody asking for it: a tap that was on its way is about what was there before. */
    private var redrawn = 0L

    /** What the first screen says, of what may change. */
    private fun says() = home()?.let { listOf(it.where, it.base, it.address?.checked, it.other, actions.heard(), actions.mayBeHere()?.which) }

    private fun show(where: Where?) {
        stop()
        changing = where
        body.removeAllViews()
        if (where == null) both() else change(where)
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

    // ---- both of them

    private fun both() {
        val h = home() ?: return
        said = says()
        title(T("pocket.addresses.title"))
        says(T("pocket.addresses.body"))
        for (where in Where.entries) {
            val url = h.at(where)
            val from = when {
                url == null && !actions.heard() -> T("pocket.addresses.unknown")
                url == null -> if (where == Where.AWAY) T("pocket.addresses.none.away") else T("pocket.addresses.none.home")
                where != h.where && h.other?.source == HomeFacts.SOURCE -> T("pocket.addresses.reported")
                where != h.where || h.address?.checked == true -> T("pocket.addresses.typed")
                else -> T("pocket.addresses.first")
            }
            body.addView(LinearLayout(context).apply {
                orientation = VERTICAL
                minimumHeight = px(76)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(16), px(14), px(16), px(14))
                addView(ui.text(12.5f, c.mu, Inter.MEDIUM).apply { text = label(where) })
                addView(ui.text(16f).apply { text = url ?: T("pocket.addresses.none") }, top(6))
                addView(ui.text(12.5f, c.mu).apply { text = from; setLineSpacing(px(2).toFloat(), 1f) }, top(4))
                if (url != null && where != h.where && h.other?.checked != true) addView(ui.text(12.5f, c.mu).apply { text = T("pocket.addresses.unchecked"); setLineSpacing(px(2).toFloat(), 1f) }, top(4))
                val only = url?.takeIf { where == Where.AWAY }?.let { if (HomeReach.onlyAtHome(h, it)) T("pocket.reach.homeOnly") else if (HomeReach.needsVpn(h, it)) T("pocket.reach.vpnOnly") else null }
                if (only != null) addView(ui.text(12.5f, c.mu).apply { text = only; setLineSpacing(px(2).toFloat(), 1f) }, top(4))
                if (where == Where.AWAY && readable(url)) addView(caution(T("pocket.addresses.plain"), 12.5f), top(6))
                isFocusable = true
                background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(OverlayLook.withAlpha(c.tx, 0.12f)), ui.surface(16f), ui.surface(16f, Color.WHITE, Color.TRANSPARENT))
                saysButton()
                setOnClickListener { show(where) }
            }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = px(10) })
        }
        if (h.atHome != null) vpn(h.vpnHome)
        actions.mayBeHere()?.let { on -> body.addView(ui.ghost(T("pocket.reach.here")).apply { setOnClickListener { if (SystemClock.elapsedRealtime() - redrawn > HomeWord.LATE_TAP_MS && !actions.here(on)) show(null) } }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(14) }) }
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
                    @Suppress("DEPRECATION") info.isChecked = toggle.checked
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

    private fun change(where: Where) {
        val h = home() ?: return
        val now = h.at(where)
        val title = title(label(where))
        val field = TypingField(context).apply {
            setText(now.orEmpty())
            hint = if (where == Where.AT_HOME) "homeassistant.local:8123" else "https://home.example.com"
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
        val save = ui.primary(T("pocket.addresses.save"))
        // Its Home Assistant can't be asked, or takes the sign-in nowhere else: a sign-in there is all that's left.
        var there: String? = null
        val signIn = ui.ghost(T("pocket.addresses.signIn")).apply { visibility = GONE; setOnClickListener { there?.let { actions.signInThere(where, it, plainly()) } } }
        fun offer(url: String?) { there = url; signIn.visibility = if (url == null) GONE else VISIBLE }
        fun say(words: String?) { wrong.text = words.orEmpty(); wrong.visibility = if (words == null) GONE else VISIBLE }
        fun typed() { say(null); offer(null); plain.visibility = if (where == Where.AWAY && TypedAddress.candidates(field.text.toString()).any(::readable)) VISIBLE else GONE }
        fun check() {
            if (!save.isEnabled) return
            val urls = TypedAddress.candidates(field.text.toString())
            when {
                urls.isEmpty() -> return say(T("pocket.addresses.notAddress"))
                where == Where.AWAY && urls.all { HomeFacts.onlyThere(TypedAddress.shown(it)) } -> return say(T("pocket.addresses.homeOnly"))
                now != null && now in urls && urls.size == 1 && (where == h.where || h.other?.checked == true) -> {
                    // The same one, and now with someone's word that plain http is all right.
                    if (where == Where.AWAY && plainly() && (if (where == h.where) h.address else h.other)?.plain != true) actions.set(where, now, plain = true)
                    return show(null)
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
                save.text = T("pocket.addresses.save")
                val used = where == h.where
                when (found) {
                    is Checked.Same -> {
                        if (found.url != now || plainly() && (if (where == h.where) h.address else h.other)?.plain != true) actions.set(where, found.url, plainly())
                        show(null)
                    }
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
            override fun afterTextChanged(s: Editable?) = typed()
        })
        typed()
        field.setOnEditorActionListener { _, _, _ -> check(); true }
        save.setOnClickListener { check() }
        body.addView(save, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(10) })
        body.addView(signIn, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(10) })
        if (now != null && where != h.where && h.other?.source != HomeFacts.SOURCE) body.addView(ui.ghost(T("pocket.addresses.forget")).apply {
            setOnClickListener { actions.forget(); show(null) }
        }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px(10) })
    }
}

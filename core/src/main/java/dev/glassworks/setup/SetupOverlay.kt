/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.auth.OAuth
import dev.glassworks.auth.SignInServer
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.frame.Frame
import dev.glassworks.frame.Input
import dev.glassworks.frame.friendlyName
import dev.glassworks.glassworks
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.SetupCard
import dev.glassworks.pane.SetupHost
import dev.glassworks.pane.SetupScreen
import dev.glassworks.pane.SetupStep
import dev.glassworks.engine.TypingField
import dev.glassworks.ui.ChoiceTile
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Glass.Companion.AMBER
import dev.glassworks.ui.Glass.Companion.FA
import dev.glassworks.ui.Glass.Companion.GREEN
import dev.glassworks.ui.Glass.Companion.MU
import dev.glassworks.ui.Glass.Companion.ROSE
import dev.glassworks.ui.Glass.Companion.TX
import dev.glassworks.ui.Inter
import dev.glassworks.ui.LineIcon
import dev.glassworks.ui.Motion
import dev.glassworks.ui.PlateStack
import dev.glassworks.ui.QrCode
import dev.glassworks.ui.SetupLight
import dev.glassworks.welcome.WelcomeLevel
import dev.glassworks.welcome.WelcomeScene

private val T = Catalog("onboarding")

/**
 * The first-boot setup screen (docs/onboarding.md, step 4), as drawn in #1878: a native, full-screen overlay over the
 * page. The stack of plates ([SetupStage]) grows with what the panel has: a plate when Home Assistant is found, one when
 * the panel is signed in, and a small tile for everything turned on. The words and choices of the step are beside it, or
 * under it on a screen that is square or stands upright ([SetupColumn]). At the end the last plate unfolds into the
 * dashboard.
 *
 * What the steps are and which one is current is [SetupFlow]'s and [SetupState]'s; this only draws them. Two moments are
 * its own, and hold no step back for long: "There it is" before the panel's first sign-in, and "Hi" right after it. A
 * step that is done shows so, with Continue; the arrow at the top goes back to the one before. A pane's own step is
 * drawn by the pane through [SetupCard]. Main thread only.
 */
class SetupOverlay(
    context: Context,
    /**
     * The device the screen runs on. Its name ([friendlyName], what Home Assistant shows) goes on the HA step, and its
     * [Frame.input] decides whether anything takes a tap. A test builds the screen for a device from that device's frame.
     */
    frame: Frame,
    /**
     * The panes on the Panes step, each with its steps (GlassworksRuntime.setupPanes: only usable ones).
     * None: no Panes group.
     */
    private val setupPanes: List<SetupPane> = emptyList(),
    /** The device's own steps (#422's Silent updates), after Panes (Glassworks.deviceSetupSteps). */
    private val ownSteps: List<SetupStep> = emptyList(),
    /**
     * The Panes step's answer, shared with the setup channel's `panes.set` (Glassworks.panesStep): Kiln's answer is this
     * screen's too. Over [setupPanes].
     */
    private val panesStep: PanesStep = PanesStep(setupPanes),
    /** The shards setup offers (Glassworks.setupShards): each one added has its tile on the stack too. */
    private val shards: ShardsInSetup? = null,
) : FrameLayout(context) {

    private val haName = frame.friendlyName()

    private val choices = setupPanes.map { it.choice }

    data class Model(
        /** The current step's id (SetupFlow). */
        val step: String,
        /** The ids of the steps that are done. */
        val done: Set<String>,
        val wifi: WifiSetupStatus.Snapshot,
        /** Home Assistant's URL, null while it hasn't been found. */
        val haUrl: String?,
        /** How it was found (`mdns`, `esphome`, `manual`, or "" for a saved dashboard URL). */
        val haSource: String,
        val panelIp: String?,
        val signedIn: Boolean,
        val preview: Boolean = false,
        /** Improv's status block for the Wi-Fi step (SetupDecision.improv). */
        val improv: WifiStep.ImprovLine = WifiStep.improv(ImprovFacts()),
        /** A Wi-Fi join with details from a computer, the setup page or this screen, if any. */
        val installer: InstallerWifi? = null,
        /** The networks around the panel, where it can join one by itself ([NetworksHere]); null: Android's own page does it. */
        val networks: Networks? = null,
        /** Android's own Wi-Fi settings are a way here: not where they'd make the panel forget its networks ([WifiSettingsWay]). */
        val androidWifi: Boolean = true,
        /** Every Home Assistant found so far ([dev.glassworks.discovery.HaDiscovery.homes]). */
        val homes: List<HaDiscovery.Found> = emptyList(),
        /** Somebody picked or typed [haUrl]: nobody asks whose home it is. */
        val homeChosen: Boolean = false,
        /** The setup hotspot's part of the Wi-Fi step (#197); null where the app has none, and in a preview. */
        val hotspot: dev.glassworks.setup.HotspotStep.Card? = null,
        /** Signed in for an address Home Assistant left (#467): Sign in says why it asks again. */
        val signinMoved: Boolean = false,
        /** With [signinMoved]: it is another Home Assistant, which somebody chose, not the same one moved. */
        val signinChosen: Boolean = false,
        /** [SetupDecision.haChecking]: Add it says it checks whether Home Assistant knows the panel already (#665). */
        val haChecking: Boolean = false,
        /** [SetupDecision.signinChecking]: Sign in says it connects until the page shows whether one is needed. */
        val signinChecking: Boolean = false,
        /** What the phone that opened the sign-in code did last ([SetupSignals.phone]). */
        val phone: SetupSignals.PhoneSignIn? = null,
        /** Somebody sets the panel up from somewhere else (Kiln, the setup page): it doesn't wait for a tap here. */
        val helped: Boolean = false,
    )

    var onChooseNetwork: (() -> Unit)? = null
    /** A network picked here, with the password typed for it (none for an open one). */
    var onJoinNetwork: ((ssid: String, password: String) -> Unit)? = null
    /** Somebody is choosing a network here: nothing else may take the radio meanwhile. */
    var onChoosingNetwork: (() -> Unit)? = null
    var onTurnOnWifi: (() -> Unit)? = null
    var onSkipHa: (() -> Unit)? = null
    /** "Sign in on this panel instead". */
    var onUsePanel: (() -> Unit)? = null
    /** An address was typed for Home Assistant; call [manualResult] with the outcome. */
    var onManualUrl: ((String) -> Unit)? = null
    /** The search for Home Assistant begins, or begins again. */
    var onLookForHome: (() -> Unit)? = null
    /** One of several homes was picked. */
    var onPickHome: ((HaDiscovery.Found) -> Unit)? = null
    var onClosePreview: (() -> Unit)? = null
    /** An inline Improv button (Allow / Not now / Stop / Use Bluetooth / Try again). */
    var onImprovAction: ((WifiStep.Action) -> Unit)? = null
    /** The setup hotspot's button (Set up from a phone / Allow / Close it / Try again). */
    var onHotspotAction: ((dev.glassworks.setup.HotspotStep.Action) -> Unit)? = null
    /** Panes applied with Continue. */
    var onPanesDone: (() -> Unit)? = null
    /** A pane's step was answered on the screen ([SetupHost.next]). */
    var onStepDone: (() -> Unit)? = null

    /**
     * Whether the screen takes a tap ([Frame.input]). Without ([Input.NONE]) every step shows where to set the panel up
     * from a computer (the setup page over the network, #34), and no card has a button. Sign in shows its phone code
     * instead once Home Assistant has added the panel, and once signed in, Add it waits for Home Assistant (#484).
     */
    val input: Input = frame.input

    /** The frame has its own presence sensor ([dev.glassworks.screen.PresenceRelay.ownSensor]). The frame's, unless a test sets it. */
    var presenceSensor: Boolean = runCatching { context.glassworks.presence.ownSensor(context) }.getOrDefault(true)

    /** Turns the screen on ([dev.glassworks.screen.ScreenPolicy.wake]). The runtime's, unless a test sets it. */
    var wakeScreen: (String) -> Unit = { reason -> context.glassworks.screen.wake(reason) }

    /**
     * Home Assistant hasn't added the panel yet (its step isn't done), so it can't wake the screen, or Home Assistant
     * moved and only a person scanning the Sign in step's code can sign the panel in again (#467). A panel that is set
     * up and only lost Wi-Fi or Home Assistant has neither: the setup screen neither wakes it nor keeps it on (#484).
     */
    val needsHomeAssistant: Boolean get() = model?.let { SetupFlow.HA !in it.done || it.signinMoved } == true

    /**
     * Up to set the panel up, rather than over a panel that is set up and only lost its Wi-Fi: that one is on the Wi-Fi
     * step with Home Assistant's done, and its relays stay in reach (#3524).
     */
    val settingUp: Boolean get() = isShowing && (needsHomeAssistant || model?.step != SetupFlow.WIFI)

    /** True while visible (including the Done fade-out). */
    var isShowing = false
        private set

    var model: Model? = null
        private set

    /** How the dashboard under this screen is doing. The activity's, once it has a page; else there's nothing to wait for. */
    var page: () -> PageState = { PageState.READY }

    /** A picture of the dashboard as it is now, or null, for the plate that unfolds into it. */
    var takePicture: ((Bitmap?) -> Unit) -> Unit = { it(null) }

    enum class PageState {
        LOADING, READY,

        /** Something of its own to say, that nothing here may cover: no network, or no Home Assistant. */
        STUCK,
    }

    private val pieces = SetupPieces(context)
    private val g = pieces.g
    private fun px(v: Float) = g.px(v)
    private var qrFor: String? = null
    private val main = Handler(Looper.getMainLooper())

    /** Each pane's steps, by id, and which pane (its index in [choices]) they belong to; the device's own, [OWN]. */
    private val stepsById = (setupPanes.flatMapIndexed { i, p -> p.steps.map { it.id to (i to it) } } + ownSteps.map { it.id to (OWN to it) }).toMap()

    private val ownIds = ownSteps.map { it.id }

    /**
     * The step on screen when it isn't the current one: one gone back to, or reached with Continue on a step that is done
     * (always reachable in a preview).
     */
    private var viewing: String? = null

    /** Every step in order, with the steps of the panes that are on ([wanted]). */
    private fun flow(): List<String> = SetupFlow.ids(
        choices.isNotEmpty(),
        stepsById.filter { (_, v) -> v.first != OWN && (model?.preview == true || wanted(v.first)) }.keys.toList(),
        // Nothing to add (they need Android 8, and one that is there already isn't offered): no such step.
        ownIds.filter { it != ShardsStep.ID || shards == null || shards.left.isNotEmpty() },
    )

    // ---- the pieces

    private val sky = SetupSky(g.dp)
    private val stage = SetupStage(context)

    /** What a hotspot or Bluetooth setup says over its heading: how long it stays open. */
    private val cardLabel = g.text(13.5f, FA, Inter.MEDIUM).apply { layoutParams = under(0f).apply { bottomMargin = px(8f) } }
    private val cardTitle = pieces.heading().apply { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val cardBody = pieces.body().apply { layoutParams = under(8f) }

    /** The step's own view: a list, a line that waits, the address field, the tiles. */
    private val slot = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; layoutParams = under(18f) }
    private val status = g.text(14.5f, MU).apply { setLineSpacing(0f, 1.2f); layoutParams = under(12f); accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val foot = g.text(13.5f, FA).apply { setLineSpacing(0f, 1.15f); layoutParams = under(12f) }
    private val code = SetupCode(context).apply { visibility = View.GONE }

    private val primary = pieces.go()
    private val ghost = pieces.quiet()
    private val plainLeft = pieces.quiet()
    private val plain = pieces.quiet()

    /** The quietest action at the foot: Bluetooth's Not now (or Stop) on the Wi-Fi step (#468). */
    private val quiet = pieces.quiet()
    private val buttons = listOf(primary, ghost, plainLeft, plain, quiet)

    private fun under(top: Float) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(top) }

    /** Whoever signed in, by the first letter of their name, over "Hi". */
    private val face = g.text(27f, 0xFF20140A.toInt(), 600).apply { gravity = Gravity.CENTER; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val faceRow = FrameLayout(context).apply { addView(face, LayoutParams(px(66f), px(66f))); layoutParams = under(0f).apply { bottomMargin = px(16f) } }

    private val column = SetupColumn(context, listOf(cardLabel, faceRow, cardTitle, cardBody), code, listOf(slot, status, foot), buttons)

    /** The words' place: it fades with the screen, the [column] in it with its own step. */
    private val words = FrameLayout(context).apply { clipChildren = false; addView(column, LayoutParams(-1, -1)) }

    /** The step before, as it fades out over the one that comes in. */
    private val leaving = ImageView(context).apply { visibility = View.GONE; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    private val back = ImageView(context).apply {
        setImageDrawable(LineIcon.BACK.drawable(MU))
        setPadding(px(14f), px(14f), px(14f), px(14f))
        isFocusable = true
        setOnClickListener { goBack() }
        visibility = View.GONE
    }
    /** Made when it's first needed: most panels never show it. */
    private val welcomeScene = lazy { WelcomeScene(context).apply {
        onStart = { endWelcome() }
        onTouched = { if (welcomeReady) { welcomeSince = SystemClock.uptimeMillis(); model?.let(::timeWelcome) } }
        onReady = { welcomeSince = SystemClock.uptimeMillis(); welcomeReady = true; model?.let(::timeWelcome) }
        onPlain = { see(0f); fade(1f, 250) }
        // Under the rest: its mark flies to where the stack will be, and the words come in over it.
        this@SetupOverlay.addView(this, 0)
    } }
    private val welcome by welcomeScene
    private val welcomeUp get() = welcomeScene.isInitialized() && welcome.visibility != View.GONE
    private val previewChip = g.plain("").apply { textSize = 14f; setOnClickListener { onClosePreview?.invoke() }; visibility = View.GONE }

    // ---- the steps' own views

    private val waitingText = g.text(16f, TX).apply { setLineSpacing(0f, 1.15f) }
    private val spinner = SetupSpinner(context)
    private val waiting = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(spinner, LinearLayout.LayoutParams(px(20f), px(20f)).apply { marginEnd = px(13f); topMargin = px(4f); bottomMargin = px(4f) })
        addView(waitingText, LinearLayout.LayoutParams(0, -2, 1f))
    }
    private val urlField = TypingField(context).apply {
        textSize = 17f
        typeface = Inter.typeface(context, Inter.REGULAR, 17f)
        setTextColor(TX)
        setHintTextColor(FA)
        hint = "http://homeassistant.local:8123"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_FULLSCREEN
        setSingleLine()
        background = g.surface(18f, 0x0EFFFFFF, 0x17FFFFFF)
        minHeight = px(56f)
        setPadding(px(18f), px(14f), px(18f), px(14f))
        setOnEditorActionListener { _, id, ev ->
            if (id == EditorInfo.IME_ACTION_GO || ev?.keyCode == KeyEvent.KEYCODE_ENTER) { search.submit(); true } else false
        }
    }
    private val panes = PanesView()
    private val more = SetupMore(context).apply { onUp = { up ->
        for (v in listOf(words, back, previewChip)) v.importantForAccessibility = if (up) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_AUTO
        words.descendantFocusability = if (up) ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_BEFORE_DESCENDANTS
        back.isFocusable = !up
    } }
    /** This screen's words and buttons, for the parts of it that draw scenes of their own. */
    private val scenes: SetupScene = object : SetupScene {
        override fun title(text: String) = cardTitle.put(text)
        override fun body(text: String) { cardBody.put(text); used += cardBody }
        override fun line(text: String, bad: Boolean) { sceneLine = true; showStatus(text, if (bad) ROSE else MU) }
        override fun content(view: View) { stepContentSet = true; setContent(view) }
        override fun go(text: String, tap: () -> Unit) = primary.shows(text, tap)
        override fun quiet(text: String, tap: () -> Unit) = plainLeft.shows(text, tap)
        override fun quieter(text: String, tap: () -> Unit) = plain.shows(text, tap)
        override fun more(title: String, items: List<SetupMore.Item>) = quiet.shows(T("onboarding.more")) { more.show(title, items) }
        override fun again() { model?.let { bind(it, stepChanged = false) } }
    }

    /** That draw said something under it all. */
    private var sceneLine = false

    /** Has [draw] fill the step from nothing with [scenes]; the step's own view, or null. */
    private fun scene(draw: () -> Unit): View? {
        sceneLine = false
        used -= cardBody
        stepContentSet = false
        draw()
        if (!sceneLine) status.visibility = View.GONE
        return if (stepContentSet) slot.getChildAt(0) else null
    }

    private val search: HomeSearch = HomeSearch(context, urlField, scenes).apply {
        onAddress = { onManualUrl?.invoke(it) }
        onLookAgain = { onLookForHome?.invoke() }
        onChangeWifi = { open(SetupFlow.WIFI); if (model?.networks != null && model?.preview != true) wifiHere.change() }
        onPick = { h -> homeSeen = true; if (h.url != model?.haUrl) onPickHome?.invoke(h); model?.let { bind(it, true) } }
    }
    private val wifiHere: WifiHere = WifiHere(context, scenes).apply {
        onJoin = { ssid, password -> onJoinNetwork?.invoke(ssid, password) }
        onChoosing = { onChoosingNetwork?.invoke() }
        onTurnOnWifi = { this@SetupOverlay.onTurnOnWifi?.invoke() }
        onSettings = { onChooseNetwork?.invoke() }
        onHotspot = { onHotspotAction?.invoke(it) }
        onImprov = { onImprovAction?.invoke(it) }
    }

    /** Setup is up for want of Wi-Fi: a phone nearby may send it ([dev.glassworks.provisioning.ImprovController.listen]). */
    val asksForWifi: Boolean get() = model?.let { isShowing && !it.preview && !it.wifi.online && it.step == SetupFlow.WIFI } == true

    /** The Wi-Fi step lists the networks around the panel now, or is about to: it wants them fresh ([NetworksHere.tick]). Under the welcome too, so they're there when it goes. */
    val listsNetworks: Boolean get() {
        val m = model ?: return false
        return isShowing && input == Input.TOUCH && !m.preview && (moment == null || moment == Moment.WELCOME) && shown() == SetupFlow.WIFI && m.hotspot?.title == null &&
            wifiHere.wantsScan
    }

    init {
        background = sky
        clipChildren = false
        isClickable = true // swallow touches meant for the page underneath
        isFocusable = true
        elevation = 20 * g.dp
        addView(stage)
        addView(words)
        addView(leaving)
        addView(back)
        addView(previewChip)
        addView(more)
        // The app may make this screen again halfway: Android does when Glassworks becomes the home screen. It goes on in the
        // light it had.
        if (SetupLight.now != SetupLight.BRAND) { sky.turnTo(SetupLight.now); sky.mix = 1f; stage.turnTo(SetupLight.now) }
        visibility = View.GONE
    }

    // ------------------------------------------------------------------ where things are

    /** The stack stands over the words, not beside them: a square screen, or one that stands upright. */
    private var over = false

    /** The width and height [over] was decided for. */
    private val laidOutFor = intArrayOf(0, 0)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val dp = g.dp
        // A keyboard that takes half of the screen moves nothing beside anything.
        val keyboard = over && w == laidOutFor[0] && h < laidOutFor[1]
        if (!keyboard) { over = w < h * 1.2f; laidOutFor[0] = w; laidOutFor[1] = h }
        val short = minOf(w, h) / dp
        size(cardTitle, when { !over && h / dp >= 700f -> 40f; minOf(short, w / dp) >= 440f -> 32f; else -> 28f })
        size(cardBody, if (!over && h / dp >= 700f) 18f else 16f)
        val area = words.layoutParams as LayoutParams
        if (over) {
            // With a keyboard up there's only room for the words.
            val top = if (h / dp < 330f) 0f else (h * 0.27f).coerceIn(92f * dp, 380f * dp)
            val unit = minOf(top / 104f, w * 0.6f / SetupStage.BOX)
            stage.visibility = if (top > 0f) View.VISIBLE else View.GONE
            stage.place(w / 2f - 60f * unit, 14f * dp + (top - 98f * unit) / 2f - 11f * unit, unit.coerceAtLeast(0.1f))
            val side = maxOf(24f * dp, (w - 560f * dp) / 2f).toInt()
            area.leftMargin = side
            area.topMargin = (top + (if (top > 0f) 22f else 10f) * dp).toInt()
            area.width = w - 2 * side
            area.height = (h - area.topMargin - 16f * dp).toInt().coerceAtLeast(0)
            code.side = (area.height / dp * 0.46f).coerceIn(SetupCode.SMALLEST, SetupCode.LARGEST)
        } else {
            val unit = minOf(w * 0.32f, h * 0.511f) / SetupStage.BOX
            stage.visibility = View.VISIBLE
            stage.place(w * 0.2514f - 60f * unit, h * 0.478f - 60f * unit, unit)
            area.leftMargin = (w * 0.503f).toInt()
            area.topMargin = (18f * dp).toInt()
            area.width = minOf(w - area.leftMargin - maxOf(w * 0.047f, 20f * dp), 600f * dp).toInt()
            area.height = h - 2 * area.topMargin
            code.side = (h / dp * 0.39f).coerceIn(SetupCode.SMALLEST, if (h / dp >= 700f) 260f else SetupCode.LARGEST)
        }
        fun exact(v: Int) = MeasureSpec.makeMeasureSpec(v.coerceAtLeast(0), MeasureSpec.EXACTLY)
        stage.measure(exact(w), exact(h))
        words.measure(exact(area.width), exact(area.height))
        leaving.measure(exact(area.width), exact(area.height))
        if (welcomeUp) welcome.measure(exact(w), exact(h))
        back.measure(exact(px(52f)), exact(px(52f)))
        previewChip.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST))
        if (more.up) more.measure(exact(w), exact(h))
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val area = words.layoutParams as LayoutParams
        stage.layout(0, 0, stage.measuredWidth, stage.measuredHeight)
        for (v in arrayOf<View>(words, leaving)) v.layout(area.leftMargin, area.topMargin, area.leftMargin + v.measuredWidth, area.topMargin + v.measuredHeight)
        if (welcomeUp) welcome.layout(0, 0, right - left, bottom - top)
        if (more.up) more.layout(0, 0, right - left, bottom - top)
        val edge = px(8f)
        back.layout(edge, edge, edge + back.measuredWidth, edge + back.measuredHeight)
        val w = right - left
        previewChip.layout(w - edge - previewChip.measuredWidth, edge, w - edge, edge + previewChip.measuredHeight)
    }

    private fun size(v: TextView, sp: Float) {
        if (v.tag == sp) return
        v.tag = sp
        v.textSize = sp
        v.typeface = Inter.typeface(context, if (v === cardTitle) 650 else Inter.REGULAR, sp)
    }

    // ------------------------------------------------------------------ showing

    /** Shows (or updates) the screen for [m]. */
    fun render(m: Model) {
        cancelFinish()
        val before = model
        val shownBefore = shown()
        if (before?.step != m.step && !m.preview) viewing = null // progress: back to the current step
        // Signed in just now, on this screen's own step or on Home Assistant's login page it opened.
        val asked = (isShowing && before?.preview == false && before.step == SetupFlow.SIGNIN && SetupFlow.SIGNIN !in before.done) || justSignedIn
        model = m
        if (m.signedIn && !m.preview && asked && SetupFlow.SIGNIN in m.done) hello()
        bind(m, shown() != shownBefore)
        reveal()
    }

    /** The step on screen. */
    private fun shown(): String? = viewing ?: model?.step

    /** The step before the one on screen, if it can be opened. */
    private fun previous(): String? {
        val m = model ?: return null
        val f = flow()
        val id = f.getOrNull(f.indexOf(shown()) - 1) ?: return null
        return id.takeIf { m.preview || it in m.done }
    }

    private fun goBack() { if (!sceneBack()) previous()?.let(::open) }

    /** The step's own scene before, if it has one. */
    private fun sceneBack() = (wifiBack && wifiHere.back()) || (searchBack && search.back())
    private val searchBack get() = searchDrawn && search.canGoBack

    /** Android's Back: closes "More", or goes one scene back within the step. False when there's nothing of that kind. */
    fun back(): Boolean = isShowing && (more.close() || sceneBack())

    /** The arrow leads to the Wi-Fi step's own scene before, not to another step. */
    private val wifiBack get() = moment == null && stepDrawn == SetupFlow.WIFI && wifiDrawn && wifiHere.canGoBack

    /** Back or Continue picked [id]: show it, if it can be shown. */
    private fun open(id: String) {
        val m = model ?: return
        // Live, only steps that are done and the current one; a preview shows them all.
        if (!m.preview && id != m.step && id !in m.done) return
        if (id !in flow()) return
        viewing = if (id == m.step) null else id
        bind(m, true)
    }

    /**
     * Continue on a step that is done: the next one, or back to the current step when the next one can't open yet
     * (Done, or Panes after an Add it that Home Assistant did before the sign-in).
     */
    private fun advance() {
        val m = model ?: return
        val f = flow()
        val next = f.getOrNull(f.indexOf(shown()) + 1) ?: return
        if (!m.preview && next != m.step && next !in m.done) { viewing = null; bind(m, true); return }
        open(next)
    }

    // ---- the moments of its own

    private enum class Moment { WELCOME, FOUND, HELLO }

    /** "Welcome to Glassworks" is up, over whatever step setup is at ([welcome]). */
    var welcoming = false
        private set

    /** When its words were there; before that, when it was asked for. */
    private var welcomeSince = 0L
    private var welcomeReady = false

    /** What waits for it to end: the restart Home Assistant's address needs, or the end of setup. */
    private var afterWelcome: (() -> Unit)? = null
    private val welcomeEnds = Runnable { endWelcome() }

    /** The boot screen under this one, which the welcome goes on from ([WelcomeScene.show]). The activity's. */
    var boot: (() -> WelcomeScene.Boot?)? = null

    /**
     * The next draw is "Welcome to Glassworks": the first scene of a setup, before any step. Everything goes on under it,
     * the steps too. It goes on to them with its button, or by itself: where nobody can tap or somebody sets the panel up
     * from elsewhere [WELCOME_MS] after its words are there, and where nobody taps after a while. [still]: it was there
     * already, before Android made the screen again. [only]: how much of it to draw, and [until] and
     * [untilGone]: where it stops, on its way in and out, for a preview.
     */
    fun welcome(still: Boolean = false, only: WelcomeLevel? = null, until: Float = Float.MAX_VALUE, untilGone: Float = Float.MAX_VALUE) {
        welcome.until = until
        welcome.untilGone = untilGone
        welcoming = true
        welcomeReady = false
        welcomeSince = SystemClock.uptimeMillis()
        stage.alpha = 0f
        welcome.show(button = input == Input.TOUCH, goesOn = WELCOME_MS, still = still, only = only, boot = boot.takeIf { only == null }) // a preview starts as where there's no boot screen
    }

    /** The welcome comes with this start, on a screen of [width] by [height] pixels: it gets ready beside everything else. */
    fun warmWelcome(width: Int, height: Int) = welcome.warm(width, height)

    /** It won't come after all. */
    fun noWelcome() { if (!welcoming && !leavingWelcome && welcomeScene.isInitialized()) welcome.gone() }

    /** Runs [then] once the welcome has gone, in the next scene's place. False when it isn't up. */
    fun afterWelcome(then: () -> Unit): Boolean {
        val up = welcoming || leavingWelcome
        if (up) afterWelcome = then
        return up
    }

    private fun timeWelcome(m: Model) {
        if (!welcoming) return // on its way out
        val alone = input == Input.NONE || (!m.preview && (m.helped || m.step == SetupFlow.DONE || m.installer != null || m.improv.phase in WifiHere.ASKED))
        // Not there yet: it takes its own time, and never more than a while.
        val stays = if (!welcomeReady) WELCOME_WAITS_MS else when { alone -> WELCOME_MS; m.preview -> { removeCallbacks(welcomeEnds); return }; reads() -> 3 * WELCOME_WAITS_MS; else -> WELCOME_WAITS_MS }
        removeCallbacks(welcomeEnds)
        postDelayed(welcomeEnds, (welcomeSince + stays - SystemClock.uptimeMillis()).coerceAtLeast(0))
    }

    /** TalkBack is on: hearing the screen and finding the button takes longer. */
    private fun reads() = (context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager)?.isTouchExplorationEnabled == true

    /** On to the step setup is at by now, or to what waited: the mark goes along, to where the stack stands. */
    private fun endWelcome() {
        if (!welcoming) return
        welcoming = false
        leavingWelcome = true
        removeCallbacks(welcomeEnds)
        arriving = true
        sky.shown = seen // under the glass, which covers it until it's gone
        // The step's words come while the mark is on its way; none do where something else waits for its end.
        fun uncover() { leavingWelcome = false; model?.let { bind(it, true) } }
        welcome.leave(stage.box, arriving = { stage.alpha = it * seen }, next = { if (afterWelcome == null) uncover() }) {
            val then = afterWelcome
            afterWelcome = null
            arriving = false
            leavingWelcome = false
            stage.alpha = seen
            onWelcomed?.invoke()
            if (then != null) then() else model?.let(::bindStage)
        }
    }

    /** An activity that goes takes nothing along that would restart the app later: the next one has a welcome of its own. */
    override fun onDetachedFromWindow() {
        removeCallbacks(welcomeEnds)
        afterWelcome = null
        // Nor is it anywhere in the welcome if it's ever put on a window again.
        welcoming = false
        leavingWelcome = false
        arriving = false
        if (welcomeUp) welcome.gone()
        stage.alpha = seen
        super.onDetachedFromWindow()
    }

    /** The welcome is over. */
    var onWelcomed: (() -> Unit)? = null

    /** "Get started" was tapped, and nothing of what comes next is there yet: the steps still go on underneath. */
    private var leavingWelcome = false

    /** The mark is on its way to the stack's place: no plate lands before it. */
    private var arriving = false

    private fun dropWelcome() {
        val was = welcoming || arriving
        welcoming = false
        leavingWelcome = false
        arriving = false
        afterWelcome = null
        removeCallbacks(welcomeEnds)
        if (welcomeScene.isInitialized()) welcome.gone()
        if (was) onWelcomed?.invoke()
    }

    /** "That's my home" was tapped, or needn't be. */
    private var homeSeen = false

    /**
     * The panel was signed in this moment, on Home Assistant's own login page too, which this screen went for: if it comes
     * back now, it's with "Hi". The activity sets it around that one draw.
     */
    var justSignedIn = false

    private var helloing = false
    private var person: String? = null

    /** What waits for "Hi" to end: the way to the dashboard, when that was the last step. */
    private var afterHello: (() -> Unit)? = null
    private val helloEnds = Runnable { endHello() }

    /** Whose home it is is a question still: nobody picked or typed it. Nor while somebody types: that scene stays. */
    private fun asksHome(m: Model) = input == Input.TOUCH && !homeSeen && !m.homeChosen && m.haUrl != null && !(searchDrawn && moment == null && search.typing)

    private fun moment(m: Model): Moment? = when {
        welcoming || leavingWelcome -> Moment.WELCOME
        helloing -> Moment.HELLO
        // Only while the panel is being set up, also again after a reset, when Home Assistant still has it: one that only
        // has to sign in again has every other step done, and knows its home.
        asksHome(m) && settling(m) -> Moment.FOUND
        asksHome(m) && shown() == SetupFlow.SIGNIN && m.haUrl != null && !m.signinMoved &&
            SetupFlow.SIGNIN !in m.done && flow().any { it != SetupFlow.SIGNIN && it != SetupFlow.DONE && it !in m.done } -> Moment.FOUND
        else -> null
    }

    /**
     * Setup is past Sign in without a sign-in of its own, because the page has the dashboard's address and asked for none.
     * Until that page is drawn for the first time it may still turn into Home Assistant's login page, and Sign in come first
     * after all: nothing after it shows before that's known. That's Add it on a new panel, and whatever comes next on one
     * that was reset, which Home Assistant still has.
     */
    private fun settling(m: Model): Boolean {
        if (m.preview || m.signedIn || pageDrawn || m.haUrl == null || m.step in listOf(SetupFlow.WIFI, SetupFlow.SIGNIN, SetupFlow.DONE)) return false
        val page = page()
        if (page == PageState.READY) pageDrawn = true
        return page == PageState.LOADING && m.step == shown()
    }

    /** The dashboard's page was drawn and asked for no sign-in: when it loads again later, setup stays where it is. */
    private var pageDrawn = false

    private fun hello() {
        helloing = true
        homeSeen = true
        removeCallbacks(helloEnds)
        postDelayed(helloEnds, HELLO_MS)
    }

    private fun endHello() {
        if (!helloing) return
        helloing = false
        removeCallbacks(helloEnds)
        val next = afterHello
        afterHello = null
        if (next != null) next() else model?.let { bind(it, true) }
    }

    /**
     * Who signed in, and the light of their Home Assistant's theme ([SetupLight.of]): the glow turns to it while the
     * second plate lands. Null: not known, and the brand's stays.
     */
    fun greet(name: String?, light: SetupLight?) {
        person = name?.trim()?.substringBefore(' ')?.takeIf { it.isNotEmpty() }
        turnTo(light ?: SetupLight.BRAND)
        if (helloing) model?.let { bind(it, false) }
    }

    private var turning: ValueAnimator? = null

    private fun turnTo(light: SetupLight) {
        if (SetupLight.now == light && turning == null) return
        val from = SetupLight.now
        SetupLight.now = light
        turning?.cancel()
        sky.turnTo(light)
        relight(this)
        // The sky is the whole screen, 1.6 s long: a slow panel turns its light while the plate's landing has the eye.
        if (slow || !moves()) { stage.turnTo(light); sky.mix = 1f; return }
        // The plates' light is made anew a few times on the way, not for every frame.
        var step = -1
        turning = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = TURN_MS
            addUpdateListener {
                sky.mix = it.animatedFraction
                val now = (it.animatedFraction * TURN_STEPS).toInt()
                if (now != step) {
                    step = now
                    val t = now / TURN_STEPS.toFloat()
                    stage.turnTo(SetupLight(SetupLight.mix(from.a, light.a, t), SetupLight.mix(from.middle, light.middle, t), SetupLight.mix(from.b, light.b, t)))
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { if (turning === animation) { turning = null; stage.turnTo(light); sky.mix = 1f } }
            })
            start()
        }
    }

    private fun relight(v: View) {
        when (v) { is ChoiceTile -> v.relight(); is SetupCode -> v.relight() }
        if (v is ViewGroup) for (i in 0 until v.childCount) relight(v.getChildAt(i))
    }

    /** A slow panel ([Motion.slow]). Tests set it. */
    var slow = Motion.slow(context)

    /** Whether anything may move now: nobody sees it otherwise, and tests and still screens go straight to the end. */
    private fun moves() = isShown && isAttachedToWindow && width > 0 && Motion.animatorsOn(context)

    // ---- the end: the last plate becomes the dashboard

    private var openingSince = 0L
    private val opener = Runnable { openWhenReady() }

    /**
     * Shows Done, calls [loaded] (load the dashboard behind it), then unfolds the last plate into the dashboard once
     * that is there, [holdMs] at the least and [OPEN_WAIT_MS] at the most. A preview (`--es setup_step done`) holds Done
     * until it is closed or Continue plays that last move. [restart]: the app has to start again first, which it does once the last
     * plate lies there; the new process goes on from the same picture ([resume]).
     */
    fun finish(from: Model? = model, holdMs: Long = DONE_MS, restart: (() -> Unit)? = null, loaded: () -> Unit) {
        val m = (from ?: return).copy(step = SetupFlow.DONE, done = flow().toSet())
        cancelFinish()
        restarts = restart
        viewing = null
        model = m
        loaded()
        if ((welcoming || leavingWelcome) && !m.preview) { if (afterWelcome == null) afterWelcome = { opening(m, holdMs) }; timeWelcome(m); return }
        if (helloing && !m.preview) { afterHello = { opening(m, holdMs) }; return }
        opening(m, holdMs)
    }

    private var restarts: (() -> Unit)? = null

    /** The shards that were added before the app started again: they're no longer on offer, and have their tiles. */
    private var shardTiles = 0

    /** The app started again for setup's end: the stack is there with all it has, in the [light] it had, and then opens. */
    fun resume(m: Model, light: SetupLight, addedShards: Int = 0) {
        shardTiles = addedShards
        SetupLight.now = light
        sky.turnTo(light)
        sky.mix = 1f
        stage.turnTo(light)
        homeSeen = true
        finish(m, holdMs = 0) {}
        fading?.cancel()
        see(1f)
    }

    private fun opening(m: Model, holdMs: Long) {
        bind(m, true)
        reveal()
        if (m.preview) return
        openingSince = SystemClock.uptimeMillis()
        postDelayed(opener, holdMs)
    }

    private fun openWhenReady() {
        if (!isShowing || model?.step != SetupFlow.DONE) return
        restarts?.let { restarts = null; it(); return }
        val waited = SystemClock.uptimeMillis() - openingSince
        when {
            page() == PageState.READY -> unfold()
            page() == PageState.STUCK || waited > OPEN_WAIT_MS -> hide()
            else -> postDelayed(opener, 200)
        }
    }

    private var unfolding = false
    private var unfoldings = 0

    private fun unfold() {
        if (unfolding) return
        val preview = model?.preview == true
        fun over() { gone(); if (preview) onClosePreview?.invoke() }
        if (!moves()) { if (preview) onClosePreview?.invoke() else hide(); return }
        unfolding = true
        val run = ++unfoldings
        column.animate().cancel()
        words.animate().alpha(0f).setDuration(220).start()
        var asked = true
        fun go(b: Bitmap?) {
            if (!asked) return
            asked = false
            if (!unfolding || run != unfoldings) return // called off, or called off and started again
            stage.unfold(b, each = { sky.shown = it }, done = { if (unfolding) over() })
        }
        postDelayed({ go(null) }, PICTURE_MS)
        takePicture(::go)
    }

    /** How the typed address did ([onManualUrl]): [why] not, or null when Home Assistant is there. */
    fun manualResult(why: String?) {
        if (why == null) homeSeen = true // whoever typed it knows whose it is
        search.answered(why)
    }

    /**
     * Panes is applying, or its last Continue failed: the step stays up whatever the rules say. A pane's
     * step can look done mid-way (the radio stores its mode before the helper answers), and a failure
     * must stay where it can be retried.
     */
    val holdsPanes: Boolean get() = isShowing && shown() == SetupFlow.PANES && (panes.applying || panes.problem != null)

    /** Continue on the Panes step, in this process (SetupInputs.panesChosen). */
    val panesChosen: Boolean get() = panes.chosen

    /** The step [id] of a pane belongs to a pane that is on: as chosen on the Panes step, else as it runs. */
    fun wanted(id: String): Boolean = stepsById[id]?.let { wanted(it.first) } ?: true

    private fun wanted(pane: Int): Boolean = pane == OWN || panes.wanted(pane)

    /** Every couple of seconds while the app runs: the panes' steps follow their state. */
    fun tick() {
        screens.forEach { (id, screen) -> screen.tick(current = isShowing && moment == null && shown() == id) }
        if (isShowing) { spinner.still = page() == PageState.LOADING && model?.wifi?.online == true; bindStage(model ?: return) }
    }

    /** Improv identify: pulse what the Wi-Fi step shows a few times. */
    fun flashImprov() {
        if (!isShowing || shown() != SetupFlow.WIFI) return
        android.animation.ObjectAnimator.ofFloat(slot, "scaleX", 1f, 1.03f).apply {
            duration = 220; repeatMode = ValueAnimator.REVERSE; repeatCount = 7
            addUpdateListener { slot.scaleY = slot.scaleX }
            start()
        }
    }

    fun hide() {
        cancelFinish()
        panes.forgetPreview()
        shards?.forgetPreview()
        wifiHere.forget()
        search.forget()
        more.close()
        viewing = null // opened again, it starts on its own step, not the one last looked at
        model = null // so the next render counts as a step change (Add it by hand folds), also when not shown
        dropWelcome()
        helloing = false
        afterHello = null
        removeCallbacks(helloEnds)
        if (!isShowing) return
        isShowing = false
        hideKeyboard()
        fade(0f, 300) { if (!isShowing) gone() }
    }

    /** Off the screen: the dashboard is there. */
    private fun gone() {
        unfolding = false
        isShowing = false
        model = null
        viewing = null
        visibility = View.GONE
        stage.fold()
        SetupLight.now = SetupLight.BRAND
        sky.rest()
        stage.turnTo(SetupLight.BRAND)
        relight(this)
    }

    private fun cancelFinish() {
        removeCallbacks(opener)
        if (model?.step == SetupFlow.DONE) afterWelcome = null // the end that waited for it is called off
        if (!unfolding) return
        // Something brought setup back while its last plate became the dashboard: all of the screen comes back.
        unfolding = false
        stage.fold()
        words.animate().cancel()
        column.alpha = 1f
        column.translationX = 0f
        see(1f)
    }

    private var seen = 0f
    private var fading: ValueAnimator? = null

    /** How much of the screen there is. Each part fades on its own: never the whole screen as one layer. */
    private fun see(v: Float) {
        seen = v
        sky.shown = if (welcoming && welcome.drawsAll) 0f else v // the boot screen is still there, until the glass is
        stage.alpha = if (welcoming || arriving) 0f else v
        if (welcomeUp && !welcome.drawsAll) welcome.alpha = v
        words.alpha = v
        back.alpha = v
        previewChip.alpha = v
    }

    private fun fade(to: Float, ms: Long, end: () -> Unit = {}) {
        fading?.cancel()
        words.animate().cancel()
        if (!isAttachedToWindow || !Motion.animatorsOn(context)) { see(to); end(); return }
        val from = seen
        fading = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            var stopped = false
            addUpdateListener { see(from + (to - from) * it.animatedFraction) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) { stopped = true }
                override fun onAnimationEnd(animation: Animator) { if (!stopped) { see(to); end() } }
            })
            start()
        }
    }

    private fun reveal() {
        if (isShowing && visibility == View.VISIBLE) return
        // Nothing else can turn this screen on: no touch, no presence sensor, and Home Assistant hasn't added the panel
        // (#484) or has moved (#467).
        if (!isShowing && input == Input.NONE && !presenceSensor && needsHomeAssistant) wakeScreen("setup")
        val fresh = visibility != View.VISIBLE
        isShowing = true
        if (fresh) see(0f)
        visibility = View.VISIBLE
        bringToFront()
        fade(1f, if (welcoming && welcome.drawsAll) 0 else 250)
    }

    // ------------------------------------------------------------------ binding

    /** The moment on screen as it was last drawn. */
    private var moment: Moment? = null

    /** The scene last drawn, and its heading: another one comes in from the right. */
    private var scene: String? = null
    private var sceneTitle: String? = null

    private fun bind(m: Model, stepChanged: Boolean) {
        moment = moment(m)
        val covered = moment == Moment.WELCOME
        if ((words.visibility == View.INVISIBLE) != covered) words.visibility = if (covered) View.INVISIBLE else View.VISIBLE
        if (covered) timeWelcome(m)
        // A moment is a scene of its own: the step under it may change while it's up.
        val now = moment?.name ?: shown()
        val changed = now != scene
        if (changed && scene != null && scene != Moment.WELCOME.name) letGo()
        // A row or button of the last draw may have gone for a moment: one that's there again gets the keys' focus back (#468).
        val focused = findFocus()
        draw(m, stepChanged)
        if (focused != null && !focused.isFocused && focused.isShown) focused.requestFocus()
        val title = cardTitle.text.toString()
        if (changed || title != sceneTitle) { if (scene != null) comeIn(); column.toTop(); more.close() }
        scene = now
        sceneTitle = title
        previewChip.put(T("onboarding.preview.close"))
        previewChip.visibility = if (m.preview) View.VISIBLE else View.GONE
        back.contentDescription = T("onboarding.back")
        // Not while the step does what its button asked for: it goes on by itself, and would take whoever left it along.
        val works = primary in used && !primary.isEnabled
        back.visibility = if (input == Input.TOUCH && moment != Moment.HELLO && !covered && m.step != SetupFlow.DONE && !works && (wifiBack || searchBack || previous() != null)) View.VISIBLE else View.GONE
        bindStage(m)
    }

    /** The step on screen stays behind as a picture and fades. */
    private fun letGo() {
        if (slow || !moves() || column.width <= 0) return
        val b = runCatching { Bitmap.createBitmap(column.width, column.height, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return
        column.draw(Canvas(b))
        leaving.setImageBitmap(b)
        leaving.alpha = 1f
        leaving.visibility = View.VISIBLE
        leaving.animate().cancel()
        leaving.animate().alpha(0f).setDuration(200).withEndAction { leaving.visibility = View.GONE; leaving.setImageDrawable(null) }.start()
    }

    private fun comeIn() {
        column.animate().cancel()
        if (!moves()) { column.alpha = 1f; column.translationX = 0f; return }
        column.alpha = 0f
        column.translationX = 18 * g.dp
        column.animate().alpha(1f).translationX(0f).setStartDelay(140).setDuration(480).setInterpolator(PlateStack.OUT).withLayer().start()
    }

    /** The plates and tiles there are by now. */
    private fun bindStage(m: Model) {
        if (welcoming || arriving) return // the mark is still on its way here
        val flow = flow()
        val current = flow.indexOf(m.step)
        // Read only once setup is at the panes: a panel that is set up never opens the catalog.
        val extras = if (shardTiles > 0) shardTiles else if (ShardsStep.ID in flow && current >= flow.indexOf(SetupFlow.HA)) shards?.offers?.size ?: 0 else 0
        stage.tiles(choices.size + extras)
        val on = BooleanArray(choices.size + extras) { i ->
            if (i >= choices.size) return@BooleanArray shardTiles > 0 ||
                current >= flow.indexOf(SetupFlow.PANES).coerceAtLeast(0) && shards?.let { it.picked(it.offers[i - choices.size].id, m.preview) } == true
            val c = choices[i]
            val asks = stepsById.entries.firstOrNull { it.value.first == i }?.key
            when {
                m.step == SetupFlow.DONE -> if (c.asksItself) c.on() else panes.wanted(i)
                current < flow.indexOf(SetupFlow.PANES).coerceAtLeast(0) || choices.isEmpty() -> false
                c.asksItself -> asks != null && current >= flow.indexOf(asks) && (picked[i] ?: c.on())
                stepDrawn == SetupFlow.PANES -> panes.shows(i)
                else -> panes.wanted(i)
            }
        }
        // Their plate comes with the sign-in, and until that is known there's nothing for them to lie on.
        val waits = settling(m)
        if (waits) on.fill(false)
        stage.turnOn(on, land = true)
        val plates = when {
            m.step == SetupFlow.DONE -> 3
            !m.wifi.online || m.haUrl == null -> 0
            SetupFlow.SIGNIN !in m.done || waits -> 1
            else -> 2
        }
        stage.show(plates, land = true)
        stage.rings = !slow && isShowing && shown() == SetupFlow.WIFI && !m.wifi.online
    }

    /** What the panes that ask for themselves are on their step now, before it's applied ([SetupHost.picked]). */
    private val picked = HashMap<Int, Boolean>()

    /** The step the card was last drawn for: another one clears what that step left (its status line). */
    private var cardStep: String? = null

    /** What the step being drawn uses of the pieces every step shares. */
    private val used = HashSet<View>()
    private val shared by lazy { listOf(cardLabel, faceRow, cardBody, code, foot) + buttons }

    /** Draws the step. A redraw touches only what changed: the focus stays, and nothing is read out again. */
    private fun draw(m: Model, stepChanged: Boolean) {
        val before = stepDrawn
        stepDrawn = null
        used.clear()
        used += cardBody
        drawStep(m, entered = stepChanged || shown() != before)
        for (v in shared) {
            val on = v in used
            if ((v.visibility == View.VISIBLE) != on) v.visibility = if (on) View.VISIBLE else View.GONE
            if (!on && v in buttons) v.setOnClickListener(null)
        }
    }

    /**
     * The step whose own words the last draw had; null when that was one of the [Moment]s, or a check. A step may become
     * the current one under those: it is entered when its own words first come, whoever else saw the change.
     */
    private var stepDrawn: String? = null

    private fun drawStep(m: Model, entered: Boolean) {
        primary.isEnabled = true; primary.alpha = 1f
        val shown = shown()
        if (shown != SetupFlow.WIFI) wifiHere.forget()
        // Also when the caller saw no change: a pane step's Continue clears `viewing` before the screen draws
        // the current step again, so that draw can't tell (the tablet run on 28c157d: the camera's
        // "Android allows the camera." stayed on Sign in).
        if (entered || shown != cardStep) status.visibility = View.GONE
        cardStep = shown
        val typing = searchDrawn && search.typing
        searchDrawn = false
        if (shown == null) return
        if (shown == SetupFlow.DONE) {
            cardTitle.put(T("onboarding.done.title"))
            cardBody.put(T("onboarding.done.opening"))
            status.visibility = View.GONE
            setContent(null)
            // A preview holds here: Continue shows the last plate becoming the dashboard, which it closes over.
            if (m.preview && input == Input.TOUCH) primary.shows(T("onboarding.continue")) { unfold() }
            hideKeyboard()
            return
        }
        when (moment) {
            Moment.WELCOME -> { hideKeyboard(); return } // its own view has its words
            Moment.HELLO -> { bindHello(); hideKeyboard(); return }
            Moment.FOUND -> { val v = scene { search.bindFound(m.haUrl.orEmpty(), m.homes) }; searchDrawn = true; setContent(v); if (v !== urlField) hideKeyboard(); return }
            null -> {}
        }
        // A step that is done says so, also as a preview's current step (reopened on a set-up panel).
        val done = shown in m.done
        // Moments after the app started (it restarts once it finds Home Assistant): no sign-in asked before the page
        // shows whether one is needed, so a session it has goes on to the dashboard with nothing in between.
        if ((shown == SetupFlow.SIGNIN && !done && m.signinChecking) || (input == Input.TOUCH && settling(m))) {
            cardTitle.put(connecting(m))
            used -= cardBody
            setContent(null)
            hideKeyboard()
            return
        }
        stepDrawn = shown
        if (input == Input.NONE) {
            // Nothing here takes a tap: the steps happen on a computer, or on a phone for Sign in. Before Home Assistant
            // added the panel, Sign in is the setup page's, which also finds Home Assistant.
            if (shown == SetupFlow.SIGNIN && (done || SetupFlow.HA in m.done || m.signinMoved)) {
                bindSignin(m, done)
                // Neither "on this panel instead" nor a done step's Continue: the next step comes by itself.
                used -= plainLeft
                used -= primary
                setContent(null)
            } else setContent(bindFromComputer(m))
            hideKeyboard()
            return
        }
        // The URL field never goes GONE and back while shown: a view that goes GONE (even for one
        // frame) loses focus, and this runs on every discovery/Wi-Fi refresh, i.e. while the user types.
        val content: View? = when (shown) {
            SetupFlow.WIFI -> bindWifi(m, done)
            // Both Home Assistant steps need its address first.
            SetupFlow.SIGNIN, SetupFlow.HA -> when {
                !done && (m.haUrl == null || typing) -> { searchDrawn = true; scene { search.bind(m.wifi.ssid.takeIf { !m.wifi.ethernet }) } }
                shown == SetupFlow.HA -> bindHa(m, done)
                else -> { bindSignin(m, done); null }
            }
            SetupFlow.PANES -> bindPanes(m, entered)
            else -> {
                // A pane's step fills the card itself (SetupCard.content), slot included, and sets its status
                // on every draw: it starts from none (SetupCard's promise). Its view stays attached when the step
                // sets the same one again, so a redraw every couple of seconds never cuts a drag short (#524).
                status.visibility = View.GONE
                stepContentSet = false
                used -= quiet
                stepsById[shown]?.let { (_, step) -> screens.getValue(step.id).bind(paneCard, entered) }
                if (!stepContentSet) setContent(null)
                hideKeyboard()
                return
            }
        }
        if (!searchDrawn) search.rest()
        setContent(content)
        if (content !== urlField && content !== wifiHere.password) hideKeyboard()
    }

    /** The step's own view under the heading. */
    private fun setContent(v: View?) {
        if (v == null) { if (slot.childCount > 0) slot.removeAllViews(); slot.visibility = View.GONE; return }
        slot.visibility = View.VISIBLE
        if (slot.childCount == 1 && slot.getChildAt(0) === v) return
        slot.removeAllViews()
        (v.parent as? ViewGroup)?.removeView(v)
        slot.addView(v, LinearLayout.LayoutParams(-1, -2))
    }

    private fun label(text: String?) {
        cardLabel.put(text.orEmpty())
        if (text.isNullOrEmpty()) used -= cardLabel else used += cardLabel
    }

    /** Sets it only when it's another: the step is drawn again every couple of seconds, and TalkBack reads what changes. */
    private fun TextView.put(text: CharSequence?) { if (this.text.toString() != text?.toString().orEmpty()) this.text = text }

    private fun TextView.shows(text: String, tap: () -> Unit) {
        put(text)
        used += this
        setOnClickListener { tap() }
    }

    // ---- the moments

    private fun bindHello() {
        val name = person
        cardTitle.put(if (name != null) T("onboarding.hello.title", "name" to name) else T("onboarding.signin.done.title"))
        cardBody.put(T("onboarding.hello.body"))
        status.visibility = View.GONE
        if (name != null) {
            face.text = name.take(1).uppercase()
            face.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFFFCD9B6.toInt(), 0xFFF59E5B.toInt())).apply { shape = GradientDrawable.OVAL }
            used += faceRow
        }
        setContent(null)
    }

    // ---- Wi-Fi

    /** The last draw of the Wi-Fi step was [wifiHere]'s. */
    private var wifiDrawn = false

    /** The last draw was [search]'s. */
    private var searchDrawn = false

    /** The panel has a network and no Home Assistant yet, or asks which one: it goes on looking ([dev.glassworks.discovery.HaDiscovery]). */
    val looksForHome: Boolean get() = model?.let { isShowing && !it.preview && it.wifi.online && !it.signedIn && (it.haUrl == null || moment == Moment.FOUND) } == true

    private fun bindWifi(m: Model, done: Boolean): View? {
        wifiDrawn = false
        val w = m.wifi
        val inst = m.installer
        val spot = m.hotspot?.takeIf { !w.online && !done }
        if (spot?.title != null) return bindHotspotCard(spot)
        // Another network was picked, and the panel is on it: done here.
        if (wifiHere.changing && inst?.phase == InstallerWifi.Phase.CONNECTED && inst !== changedFrom) wifiHere.forget()
        if (!(w.online || done) || (wifiHere.changing && m.networks != null)) {
            wifiDrawn = true
            return scene { wifiHere.bind(m.networks, m.improv, inst, spot, m.androidWifi) }
        }
        wifiHere.forget()
        cardTitle.put(T("onboarding.wifi.online"))
        cardBody.put(if (w.ethernet) T("onboarding.wifi.cable") else network(w.ssid))
        // Nor an older line: a failed join from before it connected (a preview keeps the step across refreshes).
        status.visibility = View.GONE
        // Already there: on to the next step, or change the network.
        continueButton()
        ghost.shows(T("onboarding.wifi.use_another")) { if (m.networks != null && !m.preview) { changedFrom = inst; wifiHere.change() } else onChooseNetwork?.invoke() }
        return null
    }

    /** The join there was when "Use another network" was tapped: only a newer one ends that. */
    private var changedFrom: InstallerWifi? = null

    /**
     * The setup hotspot fills the Wi-Fi card: starting (the spinner), on (its QR code, to join it or, once a phone is on
     * it, to open the setup page), or a start the person asked for that failed (why, in the status line). Returns the
     * step's own view: the spinner's row while it starts.
     */
    private fun bindHotspotCard(spot: HotspotStep.Card): View? {
        label(spot.label)
        cardTitle.put(spot.title)
        if (spot.body == null) used -= cardBody else cardBody.put(spot.body)
        spot.qr?.let(::showQr)
        // Also clears a line from a moment ago, on the same step (CodeRabbit on #418).
        spot.status?.let { showStatus(it, tone(spot.tone)) } ?: run { status.visibility = View.GONE }
        val content = spot.waiting?.let { waits(it) }
        if (input == Input.NONE) return content
        // Its own Wi-Fi goes off for that: the panel's list has the networks, else Android's page.
        plainLeft.shows(T("onboarding.wifi.here")) { if (model?.networks != null) onHotspotAction?.invoke(HotspotStep.Action.STOP) else onChooseNetwork?.invoke() }
        spot.action?.takeIf { it != HotspotStep.Action.STOP }?.let { a -> primary.shows(a.label) { onHotspotAction?.invoke(a) } }
        spot.why?.let { why -> scenes.more(T("onboarding.wifi.saw.title"), listOf(SetupMore.Item(null, why))) }
        return content
    }

    private fun waits(text: String): View {
        waitingText.put(text)
        return waiting
    }

    private fun showQr(text: String) {
        if (qrFor != text) {
            code.image.setImageBitmap(QrCode.bitmap(text, px(200f)))
            qrFor = text
        }
        code.image.contentDescription = T("onboarding.qr")
        used += code
    }

    private fun tone(t: HotspotStep.Tone) = when (t) {
        HotspotStep.Tone.MUTED -> MU
        HotspotStep.Tone.AMBER -> AMBER
        HotspotStep.Tone.ROSE -> ROSE
    }

    // ---- Home Assistant

    private fun bindHa(m: Model, done: Boolean): View? {
        if (done) {
            cardTitle.put(T("onboarding.ha.added.title"))
            cardBody.put(T("onboarding.ha.added.body"))
            continueButton()
            byHand(m, again = false)
            return null
        }
        plainLeft.shows(T("onboarding.skip")) { onSkipHa?.invoke() }
        byHand(m, again = true)
        return bindAdd(m)
    }

    /** The three taps in Home Assistant that add the panel, and that it waits for them. */
    private fun bindAdd(m: Model): View {
        cardTitle.put(T("onboarding.ha.steps.title"))
        cardBody.put(T("onboarding.ha.steps.body"))
        addSteps.rows(listOf(T("onboarding.ha.step.settings"), T("onboarding.ha.step.devices"), T("onboarding.ha.step.add", "name" to haName)))
        waitingText.put(if (m.haChecking) HA_CHECKING else T("onboarding.ha.waiting"))
        return addSteps
    }

    /** Behind More: what to do when Home Assistant doesn't show the panel. */
    private fun byHand(m: Model, again: Boolean) = scenes.more(T("onboarding.ha.more.title"), listOfNotNull(
        SetupMore.Item(T("onboarding.ha.more.again"), T("onboarding.ha.more.again.text")).takeIf { again },
        SetupMore.Item(T("onboarding.ha.more.hand"), T("onboarding.ha.more.hand.text", "ip" to panelIp(m))),
    ))

    /** Numbered lines, and the wait under them. */
    private inner class AddSteps(context: Context) : LinearLayout(context) {
        private val lines = List(3) { g.text(17f, TX, 600).apply { setLineSpacing(0f, 1.1f) } }

        init {
            orientation = VERTICAL
            lines.forEachIndexed { i, v -> addView(v, LayoutParams(-1, -2).apply { if (i > 0) topMargin = px(10f) }) }
        }

        fun rows(words: List<String>) {
            lines.forEachIndexed { i, v -> v.put(SpannableStringBuilder("${i + 1}   ${words[i]}").apply { setSpan(ForegroundColorSpan(MU), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }) }
            // Shared with the hotspot's card, so it may be there still.
            if (waiting.parent !== this) { (waiting.parent as? ViewGroup)?.removeView(waiting); addView(waiting, LayoutParams(-1, -2).apply { topMargin = px(18f) }) }
        }
    }
    private val addSteps by lazy { AddSteps(context) }

    private fun bindPanes(m: Model, entered: Boolean): View {
        cardTitle.put(T("onboarding.panes.title"))
        used -= cardBody
        if (entered) panes.load()
        panes.bindTitles()
        scenes.more(T("onboarding.panes.more"), listOf(SetupMore.Item(null, T("onboarding.panes.foot"))) + panes.uses())
        val failed = panes.problem != null && panes.failed.isNotEmpty()
        primary.shows(if (failed) T("onboarding.again") else T("onboarding.continue")) { panes.apply(m.preview) }
        if (failed) plainLeft.shows(T("onboarding.panes.without")) { panes.without(m.preview) }
        primary.isEnabled = !panes.applying
        primary.alpha = if (panes.applying) 0.5f else 1f
        // Nothing to say: no line left from an earlier draw (a refusal an answer since cleared).
        if (panes.problem == null && !panes.applying) status.visibility = View.GONE
        panes.problem?.let { showStatus(it, ROSE) }
        if (panes.applying) showStatus(T("onboarding.panes.applying"), AMBER)
        return panes.view
    }

    private fun continueButton() = primary.shows(T("onboarding.continue")) { advance() }

    /** How long Continue on Panes waits for every card in all ([BUDGET_MS]; tests shorten it). Public for tests. */
    var panesBudgetMs = BUDGET_MS

    /** What the phone did that somebody has seen: "Show the code again" was tapped. */
    private var phoneSeen: SetupSignals.PhoneSignIn? = null

    /** What the phone's sign-in means for this screen now. One that opened the page and never came back has run out by itself. */
    private fun phoneNow(m: Model): SignInServer.Phone? {
        val p = m.phone?.takeIf { it !== phoneSeen } ?: return null
        return if (p.did == SignInServer.Phone.OPENED && SystemClock.elapsedRealtime() - p.at >= SetupTimes.PHONE_MS) SignInServer.Phone.RAN_OUT else p.did
    }

    private fun showSigninCode(m: Model) = showQr("http://${m.panelIp ?: "<panel-ip>"}:${OAuth.SIGNIN_PORT}/signin")

    private fun bindSignin(m: Model, done: Boolean) {
        if (done) {
            cardTitle.put(T("onboarding.signin.done.title"))
            cardBody.put(T("onboarding.signin.done.body"))
            continueButton()
            return
        }
        val phone = phoneNow(m)
        if (phone == SignInServer.Phone.OPENED) {
            cardTitle.put(T("onboarding.signin.phone.title"))
            cardBody.put(T("onboarding.signin.phone.body"))
            // Nobody could ask for the code again here: it stays.
            if (input == Input.NONE) showSigninCode(m) else plainLeft.shows(T("onboarding.signin.phone.again")) { phoneSeen = m.phone; model?.let { bind(it, false) } }
            return
        }
        showSigninCode(m)
        val (title, body) = when (phone) {
            SignInServer.Phone.RAN_OUT -> T("onboarding.signin.expired.title") to T("onboarding.signin.expired.body")
            SignInServer.Phone.FAILED -> T("onboarding.signin.failed.title") to T("onboarding.signin.failed.body")
            else -> when {
                !m.signinMoved -> T("onboarding.signin.title") to T("onboarding.signin.body")
                m.signinChosen -> T("onboarding.signin.title") to T("onboarding.signin.chosen")
                else -> T("onboarding.signin.moved.title") to T("onboarding.signin.moved")
            }
        }
        cardTitle.put(title)
        cardBody.put(body)
        plainLeft.shows(T("onboarding.signin.on_panel")) { onUsePanel?.invoke() }
    }

    /**
     * Without touch ([Input.NONE]): where to set the panel up from a computer, as a QR code and an address. Returns the
     * step's own view, if any.
     */
    private fun bindFromComputer(m: Model): View? {
        // No Wi-Fi works and the panel opens its own: a phone joins it first (#197).
        m.hotspot?.takeIf { it.title != null && !m.wifi.online }?.let { return bindHotspotCard(it) }
        // Bluetooth setup open by itself for its first minutes (#611): a phone or Home Assistant sends the Wi-Fi.
        if (!m.wifi.online && m.improv.phase in NO_TOUCH_IMPROV) {
            label(m.improv.label)
            cardTitle.put(m.improv.title)
            cardBody.put(m.improv.detail)
            status.visibility = View.GONE // nor the hotspot's line from before: the join turns Wi-Fi on itself
            return null
        }
        val ip = m.panelIp
        if (ip == null) {
            cardTitle.put(T("onboarding.computer.no_wifi.title"))
            cardBody.put(T("onboarding.computer.no_wifi.body"))
            // Why the panel's own Wi-Fi isn't up (Wi-Fi off, Android closed it): nothing to press here, but said (A-N3).
            m.hotspot?.status?.let { showStatus(it, tone(m.hotspot.tone)) }
            return null
        }
        val url = "http://$ip:${OAuth.SIGNIN_PORT}${LanSetup.PAGE}"
        // Signed in, and only Home Assistant's add is left: nothing to scan any more (#484).
        if (shown() == SetupFlow.HA && SetupFlow.SIGNIN in m.done && SetupFlow.HA !in m.done) return bindAddWait(m, url)
        showQr(url)
        cardTitle.put(T("onboarding.computer.title"))
        cardBody.put(T("onboarding.computer.body", "url" to url))
        return null
    }

    /** Without touch, signed in: waiting for Home Assistant to add the panel, and where to do that. */
    private fun bindAddWait(m: Model, url: String): View {
        foot.put(T("onboarding.computer.browser", "url" to url))
        used += foot
        return bindAdd(m)
    }

    /** The network's name, or "Wi-Fi" when Android won't say it. */
    private fun network(ssid: String?) = ssid ?: T("onboarding.wifi.network")

    private fun panelIp(m: Model) = m.panelIp ?: T("onboarding.ha.no_ip")

    private fun showStatus(text: String, color: Int) {
        if (status.text.toString() != text) status.text = text
        status.setTextColor(color)
        status.visibility = View.VISIBLE
    }

    private fun hideKeyboard() {
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager)
            ?.hideSoftInputFromWindow(windowToken, 0)
    }

    /**
     * The Panes step: one tile per [dev.glassworks.pane.PaneChoice], two to a row. It only chooses which panes are on: a
     * pane that is on is set up in its own steps after this one, and one that asks for itself there has no tile here
     * ([dev.glassworks.pane.PaneChoice.asksItself]). What the person sets stays here; Continue applies every card
     * through [panesStep] (the setup channel's too), each within [BUDGET_MS].
     */
    private inner class PanesView {
        private val on = BooleanArray(choices.size)
        /**
         * A preview's Continue, kept apart: a preview never changes the live answer (verifier 4bc205dc:
         * it marked the live Panes step chosen). Cleared when the screen hides.
         */
        private var previewApplied: BooleanArray? = null
        var applying = false
            private set
        /**
         * The last refusal of this screen's Continue, while it is current: an outcome published since, from anywhere
         * (Kiln's panes.set), clears it; a BUSY while Kiln applies stays until Kiln's is in (CodeRabbit on #699).
         */
        var problem: String? = null
            get() = field?.takeIf { panesStep.answers == problemAt }
            private set
        private var problemAt = -1
        val chosen: Boolean get() = panesStep.chosen

        private val tiles = choices.mapIndexed { i, c ->
            ChoiceTile(context, LineIcon.ofPane(c.icon), wide = false, ChoiceTile.Role.SWITCH).apply {
                say(c.setupTitle, c.detail)
                onTap = { flip(i) } // locked while Continue applies
            }
        }
        private val question = PanesQuestion(panesStep, shards, { main.post(it) }, { ms, run -> main.postDelayed(run, ms) })

        /** The shards asked about here, each with a tile among the others. Made on the step: a panel that is set up never opens the catalog. */
        private var extras = emptyList<Pair<dev.glassworks.PanelExtensions.Offer, ChoiceTile>>()

        private fun fillExtras() {
            if (extras.map { it.first } == question.extras) return
            extras.forEach { (_, t) -> view.removeView(t) }
            extras = question.extras.map(::extra)
            extras.forEach { (_, t) -> view.addView(t) }
        }

        private fun extra(o: dev.glassworks.PanelExtensions.Offer) =
            o to ChoiceTile(context, ShardsStep.icon(o.id), wide = false, ChoiceTile.Role.SWITCH).apply {
                say(o.name, ShardsStep.line(o))
                onTap = {
                    if (!applying) {
                        val preview = model?.preview == true
                        question.pick(o, !question.picked(o, preview), preview)
                        sync()
                        model?.let(::bindStage)
                    }
                }
            }

        val view = SetupGrid(context).apply { tiles.forEachIndexed { i, t -> if (!choices[i].asksItself) addView(t) } }

        /** What the shards here use, under More: the panes say it on their own pages. */
        fun uses() = extras.map { (o, _) -> SetupMore.Item(o.name, "${o.description} ${T("onboarding.extras.uses", "what" to dev.glassworks.PanelExtensions.usesInWords(o.uses))}".trim()) }

        /** The panes that didn't start at the last Continue. */
        var failed = emptyList<Int>()
            private set

        /** On without those that didn't start. */
        fun without(preview: Boolean) { failed.forEach { on[it] = false }; apply(preview) }

        /** Card [i] is on: as Continue applied it, else as the pane runs. A preview reads its own answer. */
        fun wanted(i: Int): Boolean = if (model?.preview == true) previewApplied?.get(i) ?: choices[i].on() else panesStep.wanted(i)

        /** Card [i] is on as it's drawn now. */
        fun shows(i: Int) = on[i]

        fun forgetPreview() { previewApplied = null }

        fun bindTitles() {
            tiles.forEachIndexed { i, t -> t.say(choices[i].setupTitle, choices[i].detail) }
            extras.forEach { (o, t) -> t.say(o.name, ShardsStep.line(o)) }
        }

        /** The cards were read: before that they say nothing, and nothing may be applied from them. */
        private var loaded = false

        /** Reads every card as it is (the step was just entered). */
        fun load() {
            loaded = true
            fillExtras()
            choices.indices.forEach { on[it] = choices[it].asksItself || wanted(it) }
            problem = null
            sync()
        }

        private fun flip(i: Int) {
            if (applying) return
            on[i] = !on[i]
            sync()
            model?.let(::bindStage)
        }

        private fun sync() {
            tiles.forEachIndexed { i, t -> if (t.on != on[i]) t.on = on[i] }
            extras.forEach { (o, t) -> question.picked(o, model?.preview == true).let { if (t.on != it) t.on = it } }
        }

        /** Continue: every card, each on its own thread, within [BUDGET_MS] in all; then on, or every problem. */
        fun apply(preview: Boolean) {
            if (applying) return
            if (!loaded) { load(); redraw(); return }
            if (preview) { previewApplied = on.copyOf(); advance(); return } // nothing applied, nothing told
            applying = true
            problem = null
            // One that asks on a step of its own has no tile here: it is never turned off from here either.
            val wanted = BooleanArray(on.size) { on[it] || choices[it].asksItself }
            redraw()
            question.answer(wanted, panesBudgetMs) { o ->
                applying = false
                problem = o.problem
                failed = o.failed
                problemAt = o.answer
                // Gone back to from a later step: on with that one, as after every other step ([Host.next]).
                if (o.problem == null) { viewing = null; onPanesDone?.invoke() } else redraw()
            }
        }

        private fun redraw() { sync(); model?.let { bind(it, stepChanged = false) } }
    }

    /** The step being drawn set its own view ([SetupCard.content]) during this draw. */
    private var stepContentSet = false

    /** What the setup screen offers a pane's step. */
    private inner class Host(private val pane: Int) : SetupHost {
        override val preview: Boolean get() = model?.preview == true
        override fun redraw() { model?.let { bind(it, stepChanged = false) } }
        override fun next() { if (model?.preview == true) advance() else { viewing = null; onStepDone?.invoke() } }
        override fun picked(on: Boolean) { if (picked.put(pane, on) != on) model?.let(::bindStage) }
    }

    /** Each pane step's part of this screen. */
    private val screens: Map<String, SetupScreen> by lazy { stepsById.mapValues { (_, v) -> v.second.screen(context, Host(v.first)) } }

    private val paneCard = object : SetupCard {
        override fun title(text: String) { cardTitle.put(text) }

        override fun body(text: String?) {
            if (text == null) used -= cardBody
            else { cardBody.put(text); used += cardBody }
        }

        override fun status(text: String?, tone: SetupCard.Tone) {
            if (text == null) { status.visibility = View.GONE; return }
            showStatus(text, when (tone) { SetupCard.Tone.MUTED -> MU; SetupCard.Tone.AMBER -> AMBER; SetupCard.Tone.GREEN -> GREEN; SetupCard.Tone.ROSE -> ROSE })
        }

        override fun qr(url: String?) { if (url == null) used -= code else showQr(url) }

        override fun content(view: View?) {
            stepContentSet = true
            setContent(view)
        }

        override fun primary(text: String, enabled: Boolean, onClick: () -> Unit) {
            primary.shows(text, onClick)
            primary.isEnabled = enabled
            primary.alpha = if (enabled) 1f else 0.5f
        }

        override fun secondary(text: String?, onClick: () -> Unit) {
            if (text == null) { used -= plainLeft; return }
            plainLeft.shows(text, onClick)
        }

        override fun more(title: String, items: List<Pair<String, String>>) =
            quiet.shows(T("onboarding.more")) { more.show(title, items.map { (lead, text) -> SetupMore.Item(lead, text) }) }

        override fun tightButtons() = Unit // the words and the buttons share the room there is ([SetupColumn])
    }

    companion object {
        /** "Connecting to" somebody's home, while the page hasn't shown yet whether a sign-in is needed ([Model.signinChecking]). */
        fun connecting(m: Model): String = T("onboarding.connecting", "home" to HomeSearch.name(m.homes.firstOrNull { it.url == m.haUrl } ?: HaDiscovery.Found("", "")))

        /** Add panel's waiting line while Home Assistant may still connect on its own ([Model.haChecking]). */
        val HA_CHECKING: String get() = T("onboarding.ha.checking")

        /** Without touch, Bluetooth setup fills the Wi-Fi card while it takes Wi-Fi: open by itself, a retry, a join. */
        private val NO_TOUCH_IMPROV = setOf(WifiStep.Phase.AUTHORIZED, WifiStep.Phase.FAILED, WifiStep.Phase.CONNECTING)

        /** [stepsById]'s pane index for the device's own steps: always wanted. */
        private const val OWN = -1

        /** Continue on Panes waits this long for every card in all (the radio's Off waits for its helper). */
        const val BUDGET_MS = PanesStep.BUDGET_MS

        /** "Welcome to Glassworks" stays this long where it goes on by itself, and this long for somebody to tap. */
        const val WELCOME_MS = 3_000L
        const val WELCOME_WAITS_MS = 20_000L

        /** "Hi, …" stays this long. */
        const val HELLO_MS = 2_300L
        private const val TURN_MS = 1_600L
        private const val TURN_STEPS = 8

        /** Done stays at least this long: the last plate lands. */
        const val DONE_MS = 1_300L

        /** Done waits this long for the dashboard; after it, the connecting screen says how that goes. */
        const val OPEN_WAIT_MS = 30_000L

        /** The dashboard's picture comes within this, or the plate unfolds without one. */
        private const val PICTURE_MS = 700L
    }
}

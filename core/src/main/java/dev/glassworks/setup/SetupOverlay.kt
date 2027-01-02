/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.TransitionDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.text.Spanned
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.auth.OAuth
import dev.glassworks.auth.SignInServer
import dev.glassworks.dashboard.DashboardOptions
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.discovery.HomeHost
import dev.glassworks.discovery.LeftHome
import dev.glassworks.frame.Frame
import dev.glassworks.frame.Input
import dev.glassworks.frame.friendlyName
import dev.glassworks.glassworks
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.SetupCard
import dev.glassworks.pane.SetupScreen
import dev.glassworks.pane.SetupStep
import dev.glassworks.platform.AppWindow
import dev.glassworks.engine.TypingField
import dev.glassworks.engine.hideKeyboard
import dev.glassworks.engine.onKeyboardCovers
import dev.glassworks.screen.ScreenReason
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
import dev.glassworks.ui.QrCode
import dev.glassworks.ui.SetupLight
import dev.glassworks.welcome.WelcomeLevel
import dev.glassworks.welcome.WelcomeScene
import kotlin.math.roundToLong

private val T = Catalog("onboarding")

/**
 * The first-boot setup screen (docs/onboarding.md, step 4), as drawn in #1878: a native, full-screen overlay over the
 * page. The stack of plates ([SetupStage]) holds up what a step is about, a code to scan, a phone, the dashboard, and each
 * plate lies down lit once the panel has that. Everything turned on has a small tile on it. The words and choices of the
 * step are beside it, or under it on a screen that is square or stands upright ([SetupWords], [StageShape]). At the end the
 * last plate opens into the dashboard.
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
    warmLamp: SetupLamp? = null,
    input: Input? = null,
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
        /** Whoever is here may pick or type another home than that. */
        val homeMayChange: Boolean = true,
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
        /** What the sign-in code has at its end ([SetupSignals.code]). */
        val signinCode: String = "",
        /** The panel's first sign-in ([dev.glassworks.auth.HaAuth.firstSignIn]): Sign in has the tip about a user of its own. */
        val signinTip: Boolean = false,
        val adding: Boolean = false,
        val differentEntry: String? = null,
        /** Who added the panel at an address it had before: Add it asks whether the one now is another ([dev.glassworks.KioskPrefs.leftHome]). */
        val leftHome: LeftHome? = null,
        /** Somebody sets the panel up from somewhere else (Kiln, the setup page): it doesn't wait for a tap here. */
        val helped: Boolean = false,
        /** Opened on demand from Settings while offline on a PIN-locked panel: show a Close button to re-lock it. */
        val closable: Boolean = false,
        /** Current state of the wall-panel account setup step ([SetupFlow.ACCOUNT]). */
        val account: dev.glassworks.auth.PanelAccountCoordinator.UiState = dev.glassworks.auth.PanelAccountCoordinator.UiState.Idle,
    )

    var onChooseNetwork: (() -> Unit)? = null
    /** A network picked here, with the password typed for it (none for an open one). */
    var onJoinNetwork: ((ssid: String, password: String) -> Unit)? = null
    /** Somebody is choosing a network here: nothing else may take the radio meanwhile. */
    var onChoosingNetwork: (() -> Unit)? = null
    var onTurnOnWifi: (() -> Unit)? = null
    var onSkipHa: (() -> Unit)? = null

    /** Whether the panel is with another Home Assistant than [Model.leftHome]. */
    var onLeftHome: ((another: Boolean) -> Unit)? = null
    /** "Sign in on this panel instead". */
    var onUsePanel: (() -> Unit)? = null
    /** An address was typed for Home Assistant; call [manualResult] with the outcome. */
    var onManualUrl: ((String) -> Unit)? = null
    /** The search for Home Assistant begins, or begins again. */
    var onLookForHome: (() -> Unit)? = null
    /** One of several homes was picked. */
    var onPickHome: ((HaDiscovery.Found, then: (String?) -> Unit) -> Unit)? = null
    var onClosePreview: (() -> Unit)? = null
    /** A menu can still cover setup after a sheet in it closes and Android gives focus back to the page. */
    var mayTakeInput: () -> Boolean = { true }
    /** Somebody wants another network while the panel is online. False: it's behind the settings PIN, which is asked for now. */
    var mayChangeWifi: () -> Boolean = { true }
    /** "Close" while Wi-Fi setup was opened from Settings on a PIN-locked panel. */
    var onClose: (() -> Unit)? = null
    /** An inline Improv button (Allow / Not now / Stop / Use Bluetooth / Try again). */
    var onImprovAction: ((WifiStep.Action) -> Unit)? = null
    /** The setup hotspot's button (Set up from a phone / Allow / Close it / Try again). */
    var onHotspotAction: ((dev.glassworks.setup.HotspotStep.Action) -> Unit)? = null
    /** "Use as an app instead" on the first step, for as long as [mayUseAsApp] says so: asked at each draw, as somebody may set the panel up from a phone. */
    var onUseAsApp: (() -> Unit)? = null
    var mayUseAsApp: () -> Boolean = { false }
    /** Panes applied with Continue. */
    var onPanesDone: (() -> Unit)? = null
    /** A pane's step was answered on the screen ([SetupHost.next]). */
    var onStepDone: (() -> Unit)? = null
    /** Wall-panel account setup actions ([SetupFlow.ACCOUNT]). */
    var onAccountCreate: (() -> Unit)? = null
    var onAccountRetryRevoke: (() -> Unit)? = null
    var onAccountDismiss: (() -> Unit)? = null
    internal var onApprovalStep: ((ApprovalStep) -> Unit)? = null

    /**
     * Whether the screen takes a tap ([Frame.input]). Without ([Input.NONE]) every step shows where to set the panel up
     * from a computer (the setup page over the network, #34), and no card has a button. Sign in shows its phone code
     * instead once Home Assistant has added the panel, and once signed in, Add it waits for Home Assistant (#484).
     */
    val input: Input = input ?: frame.input

    /** The frame has its own presence sensor ([dev.glassworks.screen.PresenceRelay.ownSensor]). The frame's, unless a test sets it. */
    var presenceSensor: Boolean = runCatching { context.glassworks.presence.ownSensor(context) }.getOrDefault(true)

    /** Turns the screen on ([dev.glassworks.screen.ScreenPolicy.wake]). The runtime's, unless a test sets it. */
    var wakeScreen: (ScreenReason) -> Unit = { reason -> context.glassworks.screen.wake(reason) }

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

    internal var onLeaving: (() -> Unit)? = null

    /** Put the next screen underneath before either the fade or a direct removal. */
    var isShowing = false
        private set(value) {
            if (field && !value) onLeaving?.invoke()
            field = value
        }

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
        account = model?.let { it.step == SetupFlow.ACCOUNT || it.account !is dev.glassworks.auth.PanelAccountCoordinator.UiState.Idle } == true,
    )

    // ---- the pieces

    private val lamp = warmLamp ?: SetupLamp(context)
    private val stage = SetupStage(context)

    /** What a hotspot or Bluetooth setup says over its heading: how long it stays open. */
    private val cardLabel = g.text(14f, SetupPieces.SOFT, Inter.MEDIUM).apply { layoutParams = under(0f).apply { bottomMargin = px(8f) } }
    private val cardTitle = pieces.heading().apply {
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        dev.glassworks.platform.PaneTitle.heading(this)
    }
    private val cardBody = pieces.body().apply { layoutParams = under(9f) }

    /** What somebody should know before they pick, over the tiles: there it's read without a tap, or a scroll to the end of them. */
    private val fine = g.text(14f, SetupPieces.SOFT).apply { setLineSpacing(0f, 1.15f); layoutParams = under(8f) }

    /** The step's own view: a list, a line that waits, the address field, the tiles. */
    private val slot = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; layoutParams = under(SLOT_GAP) }
    private val status = g.text(15f, MU).apply { setLineSpacing(0f, 1.15f); breakStrategy = android.text.Layout.BREAK_STRATEGY_BALANCED; layoutParams = under(STATUS_GAP); accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
    private val foot = g.text(14f, SetupPieces.SOFT).apply { setLineSpacing(0f, 1.15f); layoutParams = under(12f) }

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
    private val faceRow = FrameLayout(context).apply { addView(face, LayoutParams(px(64f), px(64f))); layoutParams = under(0f).apply { bottomMargin = px(16f) } }

    private val column = SetupColumn(context, listOf(cardLabel, faceRow, cardTitle, cardBody, fine, slot, status, foot), buttons)
    private val words = SetupWords(context, column)
    init { column.onSpare = { gone -> signs(sign.takeIf { gone }) } }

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
        onPlain = { if (!behind) { see(0f); fade(1f, 250) } else see(seen) }
        onBehind = { behind = true; see(seen) }
        onLamp = { still ->
            welcomeLamp = true
            if (width > 0) stage.welcomeLimit = lampLimit
            stage.lampComes(still)
        }
        // Over the light, under the rest: its mark flies to where the stack will be, and the words come in over it.
        this@SetupOverlay.addView(this, lamp.views().size)
    } }
    private val welcome by welcomeScene
    private val welcomeUp get() = welcomeScene.isInitialized() && welcome.visibility != View.GONE
    private val previewChip = g.plain("").apply { textSize = 14f; minHeight = px(48f); setOnClickListener { if (model?.preview == false) onClose?.invoke() else onClosePreview?.invoke() }; visibility = View.GONE }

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
        background = g.surface(18f, 0x0EFFFFFF, 0x26FFFFFF)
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
        back.isFocusable = !up && arrowOn
    }
        onVeil = { v -> veil = v; words.alpha = seen * (1f - .92f * v) }
    }
    /** This screen's words and buttons, for the parts of it that draw scenes of their own. */
    private val scenes: SetupScene = object : SetupScene {
        override fun title(text: String) = cardTitle.put(text)
        override fun body(text: String) { cardBody.put(text); used += cardBody }
        override fun line(text: String, bad: Boolean) { sceneLine = true; showStatus(text, if (bad) ROSE else MU) }
        override fun seeks() { seeks = true }
        override fun trouble(dot: Boolean) { trouble = dot; low = true }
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
        onChangeWifi = { if (mayChangeWifi()) { open(SetupFlow.WIFI); if (model?.networks != null && model?.preview != true) wifiHere.change() } }
        onPick = { h -> onPickHome?.invoke(h, ::homePicked) ?: homePicked(null) }
    }
    private val wifiHere: WifiHere = WifiHere(context, scenes).apply {
        password.mayAsk = { isShowing && mayTakeInput() }
        onJoin = { ssid, password -> onJoinNetwork?.invoke(ssid, password) }
        onChoosing = { onChoosingNetwork?.invoke() }
        onTurnOnWifi = { this@SetupOverlay.onTurnOnWifi?.invoke() }
        onSettings = { onChooseNetwork?.invoke() }
        onHotspot = { onHotspotAction?.invoke(it) }
        onImprov = { onImprovAction?.invoke(it) }
    }
    private val accountScene: PanelAccountScene = PanelAccountScene(
        scenes = scenes,
        onCreate = { if (model?.preview != true) onAccountCreate?.invoke() },
        onRetryRevoke = { if (model?.preview != true) onAccountRetryRevoke?.invoke() },
        onDismiss = { if (model?.preview == true) advance() else onAccountDismiss?.invoke() },
    )

    /** Setup is up for want of Wi-Fi: a phone nearby may send it ([dev.glassworks.provisioning.ImprovController.listen]). */
    val asksForWifi: Boolean get() = model?.let { isShowing && !it.preview && !it.wifi.online && it.step == SetupFlow.WIFI } == true

    /** The Wi-Fi step lists the networks around the panel now, or is about to: it wants them fresh ([NetworksHere.tick]). Under the welcome too, so they're there when it goes. */
    val listsNetworks: Boolean get() {
        val m = model ?: return false
        return isShowing && input == Input.TOUCH && !m.preview && (moment == null || moment == Moment.WELCOME) && shown() == SetupFlow.WIFI && m.hotspot?.title == null &&
            wifiHere.wantsScan
    }

    init {
        clipChildren = false
        isClickable = true // swallow touches meant for the page underneath
        isFocusable = true
        elevation = 20 * g.dp
        lamp.into(this)
        addView(stage)
        addView(words)
        addView(back)
        addView(previewChip)
        addView(more)
        // The app may make this screen again halfway: Android does when Glassworks becomes the home screen. It goes on in the
        // light it had.
        if (SetupLight.now != SetupLight.BRAND) { lamp.lamp(SetupLight.now); stage.turnTo(SetupLight.now) }
        stage.lamp = lamp
        visibility = View.GONE
        onKeyboardCovers { covered = it }
    }

    // ------------------------------------------------------------------ where things are

    /** Where everything is on this screen. */
    private var shape = StageShape.of(960f, 480f)

    /** The width and height it was made for, in pixels, and the size of the letters. */
    private val shapedFor = floatArrayOf(0f, 0f, 1f)

    /** So much of this view the keyboard covers, in pixels: Android makes no full-screen window smaller for it. */
    var covered = 0
        set(v) { if (field != v) { field = v; requestLayout() } }

    /** The keyboard takes a good part of the screen: the words have the rest, and the stack is small or not there. */
    private var keyboard = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val dp = g.dp
        val letters = resources.configuration.fontScale
        val free = h - covered
        val typing = w.toFloat() == shapedFor[0] && free < shapedFor[1] * 0.85f && letters == shapedFor[2]
        if (typing != keyboard) { keyboard = typing; post { model?.let(::bindStage) } }
        if (!typing && (w.toFloat() != shapedFor[0] || h.toFloat() != shapedFor[1] || letters != shapedFor[2])) {
            shapedFor[0] = w.toFloat(); shapedFor[1] = h.toFloat(); shapedFor[2] = letters
            shape = StageShape.of(w / dp, h / dp, letters)
            stage.shape = shape
            lamp.glass(w.toFloat(), h.toFloat(), shape)
            if (welcoming) {
                if (welcomeLamp) {
                    if (welcomeUp && welcome.width > 0) stage.welcomeLimit = welcome.lampLimit
                    stage.lampComes(still = true)
                } else {
                    aimWelcomeLamp()
                }
            }
            stage.namesFit = letters < StageShape.LARGE_LETTERS
            // What the stack holds up may have no room on this one ([bare]).
            model?.let(::bindStage)
            // A dashboard's sketch has the screen's own shape: its step draws it anew.
            if (held is SetupStage.Held.Dashboard) post { model?.let { bind(it, stepChanged = false) } }
        }
        val ends = shown() == SetupFlow.DONE
        val at = wordsAt(free / dp, ends)
        words.size = if (ends) 1f else shape.scale
        words.under = shape.over || ends
        column.fromTop = ends || (shape.over && (at == shape.words || at == shape.wordsFull || letters >= StageShape.LARGE_LETTERS))
        column.centered = ends
        // Keep four rows of choices above Continue when the shard notice takes a second line.
        val notice = shown() == SetupFlow.PANES && fine.visibility == VISIBLE
        column.tight = keyboard || notice || (shape.over && !column.fromTop)
        // A shard can be the first step after a restart. Only now do we know how large the letters are.
        val keepTrustInView = shown() == ShardsStep.ID && letters >= StageShape.LARGE_LETTERS
        column.inSight = inSight
        column.spare = spare ?: cardBody.takeIf { keyboard || keepTrustInView }
        gap(slot, if (keyboard || notice) TYPING_GAP else SLOT_GAP)
        gap(status, if (keyboard) 6f else STATUS_GAP)
        // The arrow's corner is the arrow's: a heading that begins up there stands beside it.
        val aside = if ((keyboard || bare) && arrowOn && at.x < StageShape.BACK_ENDS) (StageShape.BACK_ENDS + 4f - at.x) / words.size else 0f
        for (v in listOf(cardTitle, cardBody)) if (v.paddingLeft != px(aside)) v.setPadding(px(aside), 0, 0, 0)
        // Over the keyboard the field comes right under the heading: below the arrow, also where a long one is written smaller.
        val beside = if (keyboard && aside > 0f) px((StageShape.BACK_ENDS - at.y) / words.size - TYPING_GAP + 1f) else 0
        if (cardTitle.minimumHeight != beside) cardTitle.minimumHeight = beside
        write(ends, at.width / words.size - aside, letters)
        val area = words.layoutParams as LayoutParams
        area.leftMargin = (at.x * dp).toInt()
        area.topMargin = (at.y * dp).toInt()
        fun exact(v: Int) = MeasureSpec.makeMeasureSpec(v.coerceAtLeast(0), MeasureSpec.EXACTLY)
        for (v in lamp.views() + stage) v.measure(exact(w), exact(maxOf(h, shapedFor[1].toInt())))
        words.measure(exact((at.width * dp / words.size).toInt()), exact((at.height * dp / words.size).toInt()))
        if (welcomeUp) welcome.measure(exact(w), exact(h))
        back.measure(exact(px(StageShape.BACK_SIZE)), exact(px(StageShape.BACK_SIZE)))
        previewChip.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(h, MeasureSpec.AT_MOST))
        if (more.visibility != View.GONE) {
            // Over the words, not over what the stack holds up.
            if (shape.over) more.area.set(14 * dp, h * .3f, w - 14 * dp, h - 14 * dp) else more.area.set(w * .485f, 14 * dp, w * .985f, h - 14 * dp)
            more.size = shape.scale
            more.measure(exact(w), exact(h))
        }
        setMeasuredDimension(w, h)
    }

    /** Not of one that's gone for want of room ([SetupColumn.spare]): that one has none. */
    private fun gap(v: View, dp: Float) = (v.layoutParams as LinearLayout.LayoutParams).let { if (it.height != 0 && it.topMargin != px(dp)) { it.topMargin = px(dp); v.layoutParams = it } }

    /** The words' place, in dp, on a screen that is [h] high just now. */
    private fun wordsAt(h: Float, ends: Boolean): StageShape.Box = when {
        ends -> (shape.endTitle - shape.endLetters * 0.6f + if (shape.over) 18f else 6f).let { y -> StageShape.Box(24f, y, shape.width - 48f, h - y - 12f) }
        keyboard -> shape.words.let { StageShape.Box(it.x, KEYBOARD_EDGE, it.width, h - 2 * KEYBOARD_EDGE) }
        bare -> StageShape.Box(22f, 14f, shape.width - 44f, h - 28f)
        held != null -> shape.wordsHeld
        full -> shape.wordsFull
        else -> shape.words
    }

    /** The step's choices fill a square screen ([SetupCard.fillsCard]): the stack makes room for them. */
    private val full get() = fills && shape.small != null && held == null
    private var fills = false

    /** With large letters on a small upright or square screen, a drawing that only repeats the words makes room for them. */
    private val bare get() = shape.over && shape.height < 600f && resources.configuration.fontScale >= StageShape.LARGE_LETTERS && held.let { it is SetupStage.Held.Phone || it is SetupStage.Held.Dashboard }

    /** The heading as large as it can be on one line, in a column [wide] dp wide; the line under it goes along. */
    private fun write(ends: Boolean, wide: Float, letters: Float) {
        writtenIn = wide; writtenAt = letters
        // Headings grow less than the words do, as Android has it from version 14 on.
        val k = 1f + (letters - 1f) * if (shape.over) 0.22f else 0.45f
        val hello = moment == Moment.HELLO
        cardTitle.gravity = if (ends) Gravity.CENTER_HORIZONTAL else Gravity.START
        cardBody.gravity = cardTitle.gravity
        // The last words stand in the light.
        if (cardBody.currentTextColor != if (ends) LAST_WORDS else SetupPieces.SOFT) cardBody.setTextColor(if (ends) LAST_WORDS else SetupPieces.SOFT)
        if (ends) {
            size(cardTitle, shape.endLetters * 0.92f, 650)
            size(cardBody, maxOf(SetupPieces.BODY, shape.endLetters * 0.35f) * letters.coerceIn(1f, 1.7f), Inter.REGULAR)
            beside(null)
            return
        }
        val top = if (hello) 44f else SetupPieces.HEADING
        fun fits(v: Float, less: Float): Boolean { size(cardTitle, v * k, 650); return cardTitle.paint.measureText(cardTitle.text.toString()) + (if (trouble) 20 * g.dp else 0f) + less <= wide * g.dp }
        fun oneLine(less: Float) = fits(top, less) || !hello && SMALLER.any { it * k > SetupPieces.BODY * letters * 1.1f && fits(it, less) }
        // The sign only where the heading still has its one line.
        val sign = signs?.takeIf { oneLine(it.intrinsicWidth + SIGN_GAP * g.dp) }
        if (sign == null && !oneLine(0f)) size(cardTitle, top * k, 650)
        beside(sign)
        size(cardBody, (if (hello) 19f else SetupPieces.BODY) * letters, Inter.REGULAR)
    }

    /** [sign] at the end of the heading's line. */
    private fun beside(sign: android.graphics.drawable.Drawable?) {
        if (cardTitle.compoundDrawables[2] === sign) return
        sign?.setBounds(0, 0, sign.intrinsicWidth, sign.intrinsicHeight)
        cardTitle.compoundDrawablePadding = px(SIGN_GAP)
        cardTitle.setCompoundDrawables(null, null, sign, null)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val area = words.layoutParams as LayoutParams
        for (v in lamp.views() + stage) v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        words.layout(area.leftMargin, area.topMargin, area.leftMargin + words.measuredWidth, area.topMargin + words.measuredHeight)
        if (welcomeUp) {
            welcome.layout(0, 0, right - left, bottom - top)
            if (welcoming) {
                stage.welcomeLimit = welcome.lampLimit
                if (!welcomeLamp) aimWelcomeLamp()
            }
        }
        if (more.visibility != View.GONE) more.layout(0, 0, right - left, bottom - top)
        val edge = px(StageShape.BACK_EDGE)
        back.layout(edge, edge, edge + back.measuredWidth, edge + back.measuredHeight)
        val w = right - left
        previewChip.layout(w - edge - previewChip.measuredWidth, edge, w - edge, edge + previewChip.measuredHeight)
    }

    /** [v]'s letters [size] dp large: that's with whatever size of letters somebody chose already in it. */
    private fun size(v: TextView, size: Float, weight: Int) {
        if (v.tag == size) return
        v.tag = size
        v.setTextSize(TypedValue.COMPLEX_UNIT_DIP, size)
        v.typeface = Inter.typeface(context, weight, size)
    }

    // ------------------------------------------------------------------ showing

    /** Shows (or updates) the screen for [m]. */
    fun render(m: Model) {
        cardTitle.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        cancelFinish()
        val before = model
        val shownBefore = shown()
        if (before?.step != m.step && !m.preview) viewing = null // progress: back to the current step
        // Signed in just now, on this screen's own step or on Home Assistant's login page it opened.
        val asked = (isShowing && before?.preview == false && before.step == SetupFlow.SIGNIN && SetupFlow.SIGNIN !in before.done) || justSignedIn
        model = m
        if (m.step == SetupFlow.DONE) stopWarm()
        if (m.signedIn && !m.preview && asked && SetupFlow.SIGNIN in m.done) hello()
        else if (isShowing && !m.preview && before?.preview == false && stepDrawn == SetupFlow.HA && SetupFlow.HA !in before.done && SetupFlow.HA in m.done && phone != null) added()
        if (awaitsName) return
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
    private fun sceneBack() = (wifiBack && wifiHere.back()) || (searchBack && search.back()) || askHomeAgain() || inStep?.let { it.back(); true } == true

    /** The step on screen, while it's at a scene that isn't its first. */
    private val inStep: ScenesOfItsOwn? get() = stepDrawn?.takeIf { moment == null }?.let { screens[it] as? ScenesOfItsOwn }?.takeIf { it.canGoBack }
    private val searchBack get() = searchDrawn && search.canGoBack

    /** Android's Back: closes "More", or does what the arrow does while there is one. False when there's neither. */
    fun back(): Boolean = isShowing && (more.close() || arrowOn.also { if (it) goBack() })

    /** The arrow leads to the Wi-Fi step's own scene before, not to another step. */
    private val wifiBack get() = moment == null && stepDrawn == SetupFlow.WIFI && wifiDrawn && wifiHere.canGoBack

    /** Back or Continue picked [id]: show it, if it can be shown. */
    private fun open(id: String) {
        val m = model ?: return
        // Live, only steps that are done and the current one; a preview shows them all.
        if (!m.preview && id != m.step && id !in m.done) return
        if (id !in flow()) return
        homeAgain = false // whoever leaves the homes without a pick keeps theirs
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

    private enum class Moment { WELCOME, FOUND, HELLO, ADDED }

    /** "Welcome to Glassworks" is up, over whatever step setup is at ([welcome]). */
    var welcoming = false
        private set

    /** When its words were there; before that, when it was asked for. */
    private var welcomeSince = 0L
    private var welcomeReady = false
    private var welcomeLamp = false

    /** Centers the lamp under the welcome mark and keeps it dark until the welcome turns it on. */
    private fun aimWelcomeLamp() {
        val dp = g.dp
        val a = shape.lampEnd
        val y = if (shape.over && welcomeScene.isInitialized() && welcome.width > 0) minOf(a.y * dp, welcome.lampLimit) else a.y * dp
        lamp.place(a.x * dp, y, a.width * dp, shows = 1f, flat = 1f)
        lamp.turn(0f)
    }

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
        stopWarm()
        welcome.until = until
        welcome.untilGone = untilGone
        welcoming = true
        welcomeReady = false
        welcomeLamp = false
        behind = false
        welcomeSince = SystemClock.uptimeMillis()
        stage.reset()
        aimWelcomeLamp()
        stage.alpha = 0f
        welcome.screen(screenOn)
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
        lamp.show(seen) // under the glass, which covers it until it's gone
        stage.show(SetupStage.Scene())
        // The step's words come while the mark is on its way; none do where something else waits for its end.
        fun uncover() { leavingWelcome = false; model?.let { bind(it, true) } }
        // Setup's own plates, still empty, come up inside the mark's outlines while it travels: the light never goes out.
        along = welcome.drawsAll
        val mark = welcome.mark
        if (along) stage.alongWelcome(0f, mark) else stage.lampTravels()
        welcome.wordsWait = shape.over
        stage.alpha = if (along) seen else 0f
        welcome.leave(stage.box, going = { if (along) stage.alongWelcome(it, mark) }, arriving = { if (!along) stage.alpha = it * seen }, next = { if (afterWelcome == null) uncover() }) {
            val then = afterWelcome
            afterWelcome = null
            arriving = false
            leavingWelcome = false
            if (along) stage.alongWelcome(null) else if (!welcomeLamp || !screenOn) lamp.turn(1f)
            welcomeLamp = false
            along = false
            stage.alpha = seen
            onWelcomed?.invoke()
            if (then != null) then() else model?.let(::bindStage)
            scheduleWarm()
        }
    }

    /** The welcome's glass covers the boot screen by now, and lets setup's own night and lamp through. */
    private var behind = false

    /** The mark travels as the glass has it, and the stack's plates with it. */
    private var along = false

    // Not onVisibilityAggregated: Android 6 never calls that.
    override fun onVisibilityChanged(changedView: View, visibility: Int) { super.onVisibilityChanged(changedView, visibility); if (isAttachedToWindow) seen() }
    override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); if (isAttachedToWindow && visibility == View.VISIBLE) seen() }
    private fun seen() {
        if (isShown) {
            lamp.retry()
            scheduleWarm()
        }
    }

    /** An activity that goes takes nothing along that would restart the app later: the next one has a welcome of its own. */
    override fun onDetachedFromWindow() {
        onApprovalStep?.invoke(ApprovalStep.END)
        removeCallbacks(welcomeEnds)
        stopWarm()
        afterWelcome = null
        // Nor does it end setup, or start the app anew, once it's gone.
        for (r in listOf(opener, helloEnds, nameless, addedEnds, pictureLate)) removeCallbacks(r)
        restarts = null
        afterHello = null
        unfolding = false
        unfoldings++
        // Nor is it anywhere in the welcome if it's ever put on a window again.
        val wasWelcoming = welcoming
        welcoming = false
        welcomeLamp = false
        leavingWelcome = false
        arriving = false
        if (welcomeUp) welcome.gone()
        if (wasWelcoming) lamp.turn(1f)
        stage.alpha = seen
        wifiHere.password.forget()
        stopMoves()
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
        welcomeLamp = false
        leavingWelcome = false
        arriving = false
        afterWelcome = null
        removeCallbacks(welcomeEnds)
        if (welcomeScene.isInitialized()) welcome.gone()
        if (was) { lamp.turn(1f); onWelcomed?.invoke() }
    }

    /** "That's my home" was tapped, or needn't be. */
    private var homeSeen = false

    /** Somebody went back from the code to the homes there are: they may pick again. */
    private var homeAgain = false

    /** Only now the code: it leads to whichever home the panel uses. [why]: it uses the one before. */
    private fun homePicked(why: String?) {
        if (why == null) { homeSeen = true; homeAgain = false }
        search.picked(why)
        if (why == null) model?.let { bind(it, true) }
    }

    /**
     * Before the code comes the question whose home it is, also while the panel still tries to connect: it's the way out if
     * nothing answers there. Not on a panel that only has to sign in again: that knows its home.
     */
    private val homeBack: Boolean get() = model.let { m -> m != null && !m.preview && input == Input.TOUCH && moment == null && !searchDrawn && !m.signedIn && !m.signinMoved &&
        m.haUrl != null && m.homeMayChange && m.step == SetupFlow.SIGNIN && shown() == SetupFlow.SIGNIN && !homeAgain && setsUp(m) }

    /** Something other than the sign-in is still to do: this is no panel that was set up long ago. */
    private fun setsUp(m: Model) = flow().any { it != SetupFlow.SIGNIN && it != SetupFlow.DONE && it !in m.done }

    private fun askHomeAgain(): Boolean {
        if (!homeBack) return false
        homeAgain = true
        val m = model ?: return true
        // Nothing answered there, and there's no other: the address is what's wrong.
        if (page() == PageState.STUCK && m.wifi.online && m.homes.none { it.url != m.haUrl }) search.ask(T("onboarding.address.none")) else bind(m, true)
        return true
    }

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
    private fun asksHome(m: Model) = input == Input.TOUCH && (homeAgain || (!homeSeen && !m.homeChosen)) && m.haUrl != null && !(searchDrawn && moment == null && search.typing)

    private fun moment(m: Model): Moment? = when {
        welcoming || leavingWelcome -> Moment.WELCOME
        helloing -> Moment.HELLO
        justAdded -> Moment.ADDED
        // Only while the panel is being set up, also again after a reset, when Home Assistant still has it: one that only
        // has to sign in again has every other step done, and knows its home.
        asksHome(m) && settling(m) -> Moment.FOUND
        asksHome(m) && shown() == SetupFlow.SIGNIN && m.haUrl != null && !m.signinMoved &&
            SetupFlow.SIGNIN !in m.done && setsUp(m) -> Moment.FOUND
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

    /** Signed in, and the name is on its way: the scene before it stays that long, or somebody would read "Signed in" for a blink. */
    private var awaitsName = false
    private val nameless = Runnable { if (awaitsName) { awaitsName = false; model?.let { bind(it, true) } } }

    private fun hello() {
        helloing = true
        if (person == null && isShowing) { awaitsName = true; removeCallbacks(nameless); postDelayed(nameless, NAME_MS) }
        homeSeen = true
        removeCallbacks(helloEnds)
        postDelayed(helloEnds, HELLO_MS)
    }

    /** Home Assistant has added the panel while somebody was at that step: it says so for a moment. */
    private var justAdded = false
    private val addedEnds = Runnable { endAdded() }

    private fun added() {
        justAdded = true
        phone?.second?.added = true
        stage.sweep()
        removeCallbacks(addedEnds)
        postDelayed(addedEnds, ADDED_MS)
    }

    private fun endAdded() {
        if (!justAdded) return
        justAdded = false
        removeCallbacks(addedEnds)
        phone = null // the next one starts at its first page
        val next = afterHello
        afterHello = null
        if (next != null) next() else model?.let { bind(it, true) }
    }

    private fun endHello() {
        if (!helloing) return
        helloing = false
        awaitsName = false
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
        if (helloing) { awaitsName = false; removeCallbacks(nameless); model?.let { bind(it, false) } }
    }

    private fun turnTo(light: SetupLight) {
        if (SetupLight.now == light) return
        SetupLight.now = light
        relight(this)
        // The light is the whole screen, 1.7 s long: a panel that can't hold it changes it while the plate's landing has the eye. Android 6
        // and 7 can't move it ([Uplight]). The plates' rims go with it, spread or at once.
        val moves = SetupMove.LIGHT in can && AppWindow.movingShaders && moves()
        lamp.lamp(light, if (moves) SetupStage.TURN_MS.toLong() else 0, SetupStage.TURN_AFTER.toLong())
        stage.turnTo(light, if (moves) SetupStage.TURN_MS else 0f)
    }

    private fun relight(v: View) {
        when (v) { is ChoiceTile -> v.relight(); is SetupList -> v.relight() }
        if (v is ViewGroup) for (i in 0 until v.childCount) relight(v.getChildAt(i))
    }

    /** What this panel can hold of setup's movement. Tests set it, and the measuring does. */
    var can: Set<SetupMove> = SetupMove.of(context)
        set(v) {
            val addedLight = SetupMove.LIGHT !in field && SetupMove.LIGHT in v
            field = v; stage.can = v; words.lines = SetupMove.WORDS in v
            if (SetupMove.LIGHT !in v) stopWarm() else if (addedLight) scheduleWarm()
        }

    init { stage.can = can; words.lines = SetupMove.WORDS in can }

    private val warmLamp = Runnable {
        if (isShowing && screenOn && seen >= 1f && !welcoming && !leavingWelcome && !arriving && !unfolding &&
            model?.step != SetupFlow.DONE && SetupMove.LIGHT in can && AppWindow.movingShaders && moves()) {
            lamp.warmSpread()
        }
    }

    private fun stopWarm() {
        removeCallbacks(warmLamp)
        lamp.cancelWarm()
    }

    /** Schedules early linking of the light spread's GPU programs once setup is open and still. */
    private fun scheduleWarm() {
        if (!isShowing || !screenOn || seen < 1f || welcoming || leavingWelcome || arriving || unfolding ||
            model?.step == SetupFlow.DONE || SetupMove.LIGHT !in can || !AppWindow.movingShaders ||
            !Motion.animatorsOn(context)) {
            stopWarm()
            return
        }
        removeCallbacks(warmLamp)
        postDelayed(warmLamp, (WARM_DELAY_MS * Motion.durationScale(context).coerceAtLeast(1f)).roundToLong())
    }

    private var screenOn = true

    /**
     * The panel's screen went off or on. Off, setup draws nothing: what was on its way is there, or waits where it is. The
     * steps go on by their own rules all the same, so whoever switches it on again finds the one setup is at, whole.
     */
    fun screenChanged(on: Boolean) {
        if (screenOn == on) return
        screenOn = on
        words.awake = on
        primary.awake = on
        spinner.awake = on
        lamp.awake = on
        urlField.isCursorVisible = on
        wifiHere.password.blinks(on)
        if (!on) { stopWarm(); arrowMoves?.end(); fading?.end() }
        if (welcomeScene.isInitialized()) welcome.screen(on)
        stage.awake = on // at the very end that's the end of setup
        if (on) scheduleWarm()
    }

    /** Whether anything may move now: nobody sees it otherwise, and tests and still screens go straight to the end. */
    private fun moves() = screenOn && isShown && isAttachedToWindow && width > 0 && Motion.animatorsOn(context)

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
        stopWarm()
        onApprovalStep?.invoke(ApprovalStep.END)
        cancelFinish()
        restarts = restart
        viewing = null
        model = m
        loaded()
        if ((welcoming || leavingWelcome) && !m.preview) { if (afterWelcome == null) afterWelcome = { opening(m, holdMs) }; timeWelcome(m); return }
        if ((helloing || justAdded) && !m.preview) { afterHello = { opening(m, holdMs) }; return }
        opening(m, holdMs)
    }

    private var restarts: (() -> Unit)? = null

    /** The shards that were added before the app started again: they're no longer on offer, and have their tiles. */
    private var shardTiles = 0

    /** The app started again for setup's end: the stack is there with all it has, in the [light] it had, and then opens. */
    fun resume(m: Model, light: SetupLight, addedShards: Int = 0, name: String? = null) {
        opens = name
        shardTiles = addedShards
        SetupLight.now = light
        lamp.lamp(light)
        stage.turnTo(light)
        homeSeen = true
        // The heading was already announced in the previous window.
        cardTitle.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_NONE
        finish(m, holdMs = 0) {}
        fading?.cancel()
        see(1f)
    }

    /** Only this overlay's settled Done scene, never the window or the page under it. */
    internal fun lastPlate(): ByteArray? {
        if (!screenOn || !isShown || shown() != SetupFlow.DONE || moment != null || unfolding || width <= 0 || height <= 0) return null
        words.forget()
        words.settle()
        return OpeningPlate.encode(width, height, ::draw)
    }

    internal val waitingForLamp get() = screenOn && isShowing && lamp.preparing

    /** The ready signal can come while Vitro's first cards still need layout. Take their picture
     * after that frame, without waiting a whole polling interval. */
    internal fun dashboardReady() {
        if (!isShowing || model?.step != SetupFlow.DONE || unfolding || page() != PageState.READY) return
        removeCallbacks(opener)
        if (!moves()) return unfold()
        viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                viewTreeObserver.removeOnPreDrawListener(this)
                post(opener)
                return true
            }
        })
        invalidate()
    }

    private fun opening(m: Model, holdMs: Long) {
        bind(m, true)
        reveal()
        if (m.preview) return
        openingSince = SystemClock.uptimeMillis()
        postDelayed(opener, if (restarts != null) minOf(holdMs, restartMs()) else holdMs)
    }

    /** With animations off the last plate lies there at once. TalkBack still needs the time to say so. */
    private fun restartMs() = if (Motion.animatorsOn(context) || reads()) RESTART_MS else RESTART_STILL_MS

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

    /** The picture of the dashboard took too long: the plate opens without it. */
    private val pictureLate = Runnable { late?.invoke() }
    private var late: (() -> Unit)? = null

    private var unfolding = false
    private var unfoldings = 0

    private fun unfold() {
        if (unfolding) return
        stopWarm()
        val preview = model?.preview == true
        fun over() { dev.glassworks.OpeningTime.mark("dashboard"); gone(); if (preview) onClosePreview?.invoke() }
        if (!moves()) { if (preview) onClosePreview?.invoke() else hide(); return }
        unfolding = true
        val run = ++unfoldings
        words.settle()
        words.animate().alpha(0f).setDuration(200).start()
        var asked = true
        fun go(b: Bitmap?) {
            if (!asked) return
            asked = false
            if (!unfolding || run != unfoldings) return // called off, or called off and started again
            dev.glassworks.OpeningTime.mark(if (b == null) "noPicture" else "picture")
            stage.unfold(b, each = { lamp.show(it) }, done = { if (unfolding) over() })
        }
        late = { go(null) }
        postDelayed(pictureLate, PICTURE_MS)
        dev.glassworks.OpeningTime.mark("capture")
        takePicture(::go)
    }

    /** How the typed address did ([onManualUrl]): [why] not, or null when Home Assistant is there. */
    fun manualResult(why: String?) {
        if (why == null) { homeSeen = true; homeAgain = false } // whoever typed it knows whose it is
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

    /** Back opens a completed pane's step. Once it asks again it becomes the current step on the next tick. */
    fun paneFacts(step: SetupStep): PaneStepFacts {
        val m = model
        val reopened = m != null && !m.preview && SetupFlow.PANES in m.done &&
            (m.step == step.id || viewing == step.id && step.id in m.done)
        return PaneStepFacts(step.id, step.done(), step.reason, wanted(step.id), reopened)
    }

    /** The step [id] of a pane belongs to a pane that is on: as chosen on the Panes step, else as it runs. */
    fun wanted(id: String): Boolean = stepsById[id]?.let { wanted(it.first) } ?: true

    private fun wanted(pane: Int): Boolean = pane == OWN || panes.wanted(pane)

    /** The home's own name, where it said one. */
    private fun homeName(m: Model) = m.homes.firstOrNull { it.url == m.haUrl }?.name.orEmpty()

    /** What somebody had typed when Android made the activity anew (another language, larger letters). Handed over in memory: never saved, never said. */
    class Typed internal constructor(internal val address: String?, internal val wifi: WifiHere.Typed?)

    /** Not from a preview, nor from Wi-Fi setup that was opened with the PIN: that's asked for again. */
    fun typed(): Typed? {
        val m = model?.takeIf { isShowing && !it.preview && !it.closable } ?: return null
        val t = Typed(search.typed(), wifiHere.typed().takeIf { m.step == SetupFlow.WIFI })
        return t.takeIf { it.address != null || it.wifi != null }
    }

    /** Before the first draw: it goes on where the last screen was. */
    fun again(t: Typed) { t.address?.let(search::again); t.wifi?.let(wifiHere::again) }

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

    private fun stopMoves() {
        if (measures.isInitialized()) measures.value.end()
        words.settle()
        words.forget()
    }

    fun hide() {
        stopWarm()
        onApprovalStep?.invoke(ApprovalStep.END)
        if (isShowing && mayTakeInput()) hideKeyboard()
        stopMoves()
        cancelFinish()
        panes.forgetPreview()
        shards?.forgetPreview()
        wifiHere.forget()
        search.forget()
        more.close(restoreFocus = false)
        viewing = null // opened again, it starts on its own step, not the one last looked at
        model = null // so the next render counts as a step change (Add it by hand folds), also when not shown
        dropWelcome()
        helloing = false
        awaitsName = false
        removeCallbacks(nameless)
        justAdded = false
        removeCallbacks(addedEnds)
        afterHello = null
        removeCallbacks(helloEnds)
        if (!isShowing) return
        isShowing = false
        fade(0f, 300) { if (!isShowing) gone() }
    }

    /** The light setup ended in, for what comes right after it. */
    var leftIn = SetupLight.BRAND
        private set

    /** When the dashboard last had the screen back from setup (uptimeMillis), or null. */
    var goneAt: Long? = null
        private set

    /** Off the screen: the dashboard is there. */
    private fun gone() {
        stopWarm()
        onApprovalStep?.invoke(ApprovalStep.END)
        if (model?.preview != true) goneAt = SystemClock.uptimeMillis()
        stopMoves()
        code = null
        phone = null
        held = null
        screens.values.forEach { (it as? ScenesOfItsOwn)?.letGo() }
        unfolding = false
        isShowing = false
        model = null
        viewing = null
        visibility = View.GONE
        stage.letGo()
        stage.reset()
        if (SetupLight.now != SetupLight.BRAND) leftIn = SetupLight.now
        SetupLight.now = SetupLight.BRAND
        lamp.rest()
        stage.turnTo(SetupLight.BRAND)
        relight(this)
    }

    /** Hides at once without a fade (screen off while Wi-Fi setup was unlocked behind the settings PIN). */
    fun hideNow() {
        hide()
        fading?.cancel()
        see(0f)
        gone()
    }

    private fun cancelFinish() {
        removeCallbacks(opener)
        if (model?.step == SetupFlow.DONE) afterWelcome = null // the end that waited for it is called off
        if (!unfolding) return
        // Something brought setup back while its last plate became the dashboard: all of the screen comes back.
        unfolding = false
        stage.fold()
        words.animate().cancel()
        words.settle()
        see(1f)
    }

    private var seen = 0f

    /** How far the card behind "More" is up: the words under it step back. */
    private var veil = 0f
    private var fading: ValueAnimator? = null

    /** How much of the screen there is. Each part fades on its own: never the whole screen as one layer. */
    private fun see(v: Float) {
        seen = v
        lamp.show(if (welcoming && welcome.drawsAll && !behind) 0f else v) // the boot screen is still there, until the glass is
        stage.alpha = if (welcoming || (arriving && !along)) 0f else v
        if (welcomeUp && !welcome.drawsAll) welcome.alpha = v
        words.alpha = v * (1f - .92f * veil)
        back.alpha = v * arrow
        previewChip.alpha = v
    }

    private fun fade(to: Float, ms: Long, end: () -> Unit = {}) {
        fading?.cancel()
        words.animate().cancel()
        if (!isAttachedToWindow || !screenOn || !Motion.animatorsOn(context)) { see(to); end(); return }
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
        if (!isShowing && input == Input.NONE && !presenceSensor && needsHomeAssistant) wakeScreen(ScreenReason.SETUP)
        val fresh = visibility != View.VISIBLE
        isShowing = true
        if (fresh) see(0f)
        visibility = View.VISIBLE
        bringToFront()
        fade(1f, if (welcoming && welcome.drawsAll) 0 else 250) { if (isShowing) scheduleWarm() }
    }

    // ------------------------------------------------------------------ binding

    /** The moment on screen as it was last drawn. */
    private var moment: Moment? = null

    /** The scene last drawn, and its heading: another one comes in from the right. */
    private var scene: String? = null
    private var sceneTitle: String? = null

    private fun bind(m: Model, stepChanged: Boolean) {
        val focused = findFocus()
        val keyboardHere = mayTakeInput()
        // Tab may already have moved focus to the eye or Connect while the keyboard is still up.
        val editor = when {
            wifiHere.password.isShown -> wifiHere.password
            urlField.isShown -> urlField
            else -> focused?.takeIf { it.onCheckIsTextEditor() }
        }
        moment = moment(m)
        val covered = moment == Moment.WELCOME
        if ((words.visibility == View.INVISIBLE) != covered) words.visibility = if (covered) View.INVISIBLE else View.VISIBLE
        if (covered) timeWelcome(m)
        // A moment is a scene of its own: the step under it may change while it's up.
        val now = moment?.name ?: shown()
        // Never a password: a picture of it would outlive its field.
        if (scene != null && scene != Moment.WELCOME.name && !wifiHere.password.isShown) words.remember()
        draw(m, stepChanged)
        // Keep the QR attempt through the greeting. The phone can offer the action once the steps are visible.
        if (moment != Moment.HELLO || m.preview) {
            onApprovalStep?.invoke(when {
                m.preview || m.step == SetupFlow.DONE || SetupFlow.HA in m.done -> ApprovalStep.END
                shown() != m.step -> ApprovalStep.AWAY
                m.step == SetupFlow.SIGNIN && held is SetupStage.Held.Code -> ApprovalStep.CODE
                m.step == SetupFlow.HA && m.signedIn && held is SetupStage.Held.Phone -> ApprovalStep.STEPS
                else -> ApprovalStep.AWAY
            })
        }
        // Discovery can change the scene without changing the step or the address field.
        if (keyboardHere && (!isShowing || stepChanged || editor?.isShown == false)) hideKeyboard()
        // A row or button of the last draw may have gone for a moment: one that's there again gets the keys' focus back (#468).
        if (keyboardHere && focused != null && !focused.isFocused && focused.isShown) focused.requestFocus()
        val title = cardTitle.text.toString()
        // Another step with the same heading, "Connecting to" somebody's home, is the same scene to whoever looks.
        if (title != sceneTitle) {
            words.letGo()
            if (scene != null) words.comeIn(if (now != SetupFlow.DONE) SetupWords.COMES_AFTER_MS else if (SetupMove.STANDS in can) 1_000L else 560L)
            column.toTop()
            more.close(restoreFocus = keyboardHere)
        } else words.stays()
        scene = now
        sceneTitle = title
        previewChip.put(if (m.closable && !m.preview) T("onboarding.wifi.close") else T("onboarding.preview.close"))
        previewChip.visibility = if (m.preview || m.closable) View.VISIBLE else View.GONE
        back.contentDescription = T("onboarding.back")
        // Not while the step does what its button asked for: it goes on by itself, and would take whoever left it along.
        val works = (primary in used && primary.waits) ||
            (m.step == SetupFlow.ACCOUNT && (m.account is dev.glassworks.auth.PanelAccountCoordinator.UiState.Working ||
                (m.account as? dev.glassworks.auth.PanelAccountCoordinator.UiState.RevokeUnconfirmed)?.busy == true))
        showArrow(input == Input.TOUCH && moment != Moment.HELLO && moment != Moment.ADDED && !covered && m.step != SetupFlow.DONE && !works && (wifiBack || searchBack || inStep != null || previous() != null))
        bindStage(m)
    }

    /** How much of the arrow there is, and where it's going. */
    private var arrow = 0f
    private var arrowOn = false
    private var arrowMoves: ValueAnimator? = null

    /** The arrow comes and goes in a fifth of a second, wherever that is. */
    private fun showArrow(on: Boolean) {
        if (arrowOn == on) return
        arrowOn = on
        arrowMoves?.cancel()
        back.isClickable = on
        back.isFocusable = on && !more.up
        if (on) back.visibility = View.VISIBLE
        if (keyboard || bare) words.requestLayout()
        fun at(v: Float) { arrow = v; back.alpha = seen * v }
        val to = if (on) 1f else 0f
        if (!moves()) { at(to); if (!on) back.visibility = View.GONE; return }
        arrowMoves = ValueAnimator.ofFloat(arrow, to).apply {
            duration = ARROW_MS
            addUpdateListener { at(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { if (arrowMoves === animation) { arrowMoves = null; if (!arrowOn) back.visibility = View.GONE } }
            })
            start()
        }
    }

    // ---- what the stack does at this step

    /** The dashboard that was picked last, by its name. */
    internal var opens: String? = null
        private set

    /** What the last draw has the stack hold up, and how it's going: it looks for something ([seeks]), it went wrong ([trouble]), the light goes low ([low]). */
    private var held: SetupStage.Held? = null
    private var seeks = false
    private var trouble = false
    private var low = false

    /** What of the step's words may go where it's tight ([SetupColumn.spare]). */
    private var spare: View? = null

    /** What has to be seen without scrolling ([SetupColumn.inSight]). */
    private var inSight: View? = null

    /** What stands beside the heading while [spare] is gone, and whether it does. */
    private var sign: android.graphics.drawable.Drawable? = null
    private var signs: android.graphics.drawable.Drawable? = null

    /** How the heading was written last ([write]): its room, in dp, and the size of the letters. */
    private var writtenIn = 0f
    private var writtenAt = 1f

    private fun signs(d: android.graphics.drawable.Drawable?) {
        if (signs === d) return
        signs = d
        if (writtenIn > 0f) write(shown() == SetupFlow.DONE, writtenIn, writtenAt)
    }

    private val measures = lazy { SetupMeasure(stage, lamp, words, object : SetupMeasure.Screen {
        override var can by this@SetupOverlay::can
        override fun picture(then: (Bitmap?) -> Unit) = takePicture(then)
        override fun back() { lamp.lamp(SetupLight.now); model?.let(::bindStage) }
    }) }

    /** Plays one of setup's moves for `tools/perf/setup_moves.py`, in a preview. False: there's none of that name. */
    fun measure(name: String, can: Set<SetupMove>, level: Float, ms: Long, layer: String? = null): Boolean {
        val play = SetupMeasure.Play.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: return false
        val draws = dev.glassworks.ui.Uplight.Draws.entries.firstOrNull { it.name.equals(layer, ignoreCase = true) } ?: dev.glassworks.ui.Uplight.Draws.BOTH
        measures.value.play(play, can, level, ms, draws)
        return true
    }

    /** The stage as the step has it. */
    private fun bindStage(m: Model) {
        if (awaitsName) return // the code stays up until it's known whose it was
        if (welcoming || arriving || (measures.isInitialized() && measures.value.on)) return // the mark is still on its way here
        val flow = flow()
        val current = flow.indexOf(m.step)
        // Read only once setup is at the panes: a panel that is set up never opens the catalog.
        val extras = if (shardTiles > 0) List(shardTiles) { LineIcon.PUZZLE } else if (ShardsStep.ID in flow && current >= flow.indexOf(SetupFlow.HA)) shards?.offers.orEmpty().map { ShardsStep.icon(it.id) } else emptyList()
        stage.tiles(choices.map { LineIcon.ofPane(it.icon) } + extras)
        val on = BooleanArray(choices.size + extras.size) { i ->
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
        stage.turnOn(on)
        val plates = when {
            m.step == SetupFlow.DONE -> 3
            !m.wifi.online || m.haUrl == null -> 0
            SetupFlow.SIGNIN !in m.done || waits -> 1
            else -> 2
        }
        val radio = stepDrawn?.takeIf { it == RADIO && m.step != SetupFlow.DONE }?.let { stepsById[it]?.first }
        stage.show(SetupStage.Scene(
            plates = plates,
            held = held.takeIf { m.step != SetupFlow.DONE && !bare },
            seeks = seeks && isShowing,
            camera = when {
                m.step == SetupFlow.DONE -> SetupStage.Camera.END
                keyboard || bare -> SetupStage.Camera.KEYBOARD
                moment == Moment.HELLO || (moment == Moment.FOUND && !(searchDrawn && search.asks)) -> SetupStage.Camera.BIG
                full -> SetupStage.Camera.SMALL
                else -> SetupStage.Camera.REST
            },
            names = listOf(if (plates > 0) homeName(m) else "", person.orEmpty()),
            linked = radio?.let { picked[it] ?: choices[it].on() }?.takeUnless { full || shape.over && shapedFor[2] >= StageShape.LARGE_LETTERS },
            trouble = low,
        ))
    }

    /** What the panes that ask for themselves are on their step now, before it's applied ([SetupHost.picked]). */
    private val picked = HashMap<Int, Boolean>()

    /** The step the card was last drawn for: another one clears what that step left (its status line). */
    private var cardStep: String? = null

    /** What the step being drawn uses of the pieces every step shares. */
    private val used = HashSet<View>()
    private val shared by lazy { listOf(cardLabel, faceRow, cardBody, fine, foot) + buttons }

    /** Draws the step. A redraw touches only what changed: the focus stays, and nothing is read out again. */
    private fun draw(m: Model, stepChanged: Boolean) {
        val before = stepDrawn
        stepDrawn = null
        used.clear()
        used += cardBody
        val heldBefore = held
        val spareBefore = spare
        val inSightBefore = inSight
        val signBefore = sign
        val filled = fills; fills = false; held = null; seeks = false; trouble = false; low = false; spare = null; inSight = null; sign = null
        val waited = primary.waits
        drawStep(m, entered = stepChanged || shown() != before)
        if (trouble != dotted(cardTitle)) cardTitle.text = cardTitle.text.toString().let { if (trouble) RoseDot.before(it, g.dp) else it }
        // The words' place depends on it.
        if (fills != filled || (held == null) != (heldBefore == null) || held?.javaClass != heldBefore?.javaClass || spare !== spareBefore || inSight !== inSightBefore || sign !== signBefore) words.requestLayout()
        for (v in shared) {
            val on = v in used
            if (!on && v in buttons) v.setOnClickListener(null)
            if (on && fades.remove(v)) { v.animate().cancel(); v.alpha = 1f }
            when {
                v in fades -> {}
                // The way on turned into the wait: what stood beside it fades while it does.
                !on && v !== primary && v in buttons && primary.waits && !waited && v.visibility == View.VISIBLE && moves() -> {
                    fades += v
                    v.animate().alpha(0f).setDuration(SetupGo.CHANGE_MS).withEndAction { if (fades.remove(v)) { v.visibility = View.GONE; v.alpha = 1f } }.start()
                }
                (v.visibility == View.VISIBLE) != on -> v.visibility = if (on) View.VISIBLE else View.GONE
            }
        }
    }

    /** Buttons on their way out. */
    private val fades = HashSet<View>()

    private fun dotted(v: TextView) = (v.text as? Spanned)?.getSpans(0, v.text.length, RoseDot::class.java)?.isNotEmpty() == true

    /**
     * The step whose own words the last draw had; null when that was one of the [Moment]s, or a check. A step may become
     * the current one under those: it is entered when its own words first come, whoever else saw the change.
     */
    private var stepDrawn: String? = null

    private fun drawStep(m: Model, entered: Boolean) {
        primary.isEnabled = true
        val shown = shown()
        if (shown != SetupFlow.WIFI) wifiHere.forget()
        // Also when the caller saw no change: a pane step's Continue clears `viewing` before the screen draws
        // the current step again, so that draw can't tell (the tablet run on 28c157d: the camera's
        // "Android allows the camera." stayed on Sign in).
        // A moment under which the step changed isn't entered again at every draw: its line would go and come back, and be read out.
        val card = moment?.name ?: shown
        if (card != cardStep || (entered && moment == null)) status.visibility = View.GONE
        cardStep = card
        val typing = searchDrawn && search.typing
        searchDrawn = false
        if (shown == null) return
        if (shown == SetupFlow.DONE) {
            cardTitle.put(T("onboarding.done.title"))
            cardBody.put(opens?.let { T("onboarding.done.opening_name", "name" to it) } ?: T("onboarding.done.opening"))
            status.visibility = View.GONE
            setContent(null)
            // A preview holds here: Continue shows the last plate becoming the dashboard, which it closes over.
            if (m.preview && input == Input.TOUCH) primary.shows(T("onboarding.continue")) { unfold() }
            return
        }
        when (moment) {
            Moment.WELCOME -> return // its own view has its words
            Moment.HELLO -> { bindHello(); return }
            Moment.ADDED -> {
                cardTitle.put(T("onboarding.ha.added.title"))
                cardBody.put(T("onboarding.ha.added.body"))
                status.visibility = View.GONE
                setContent(null)
                held = phone?.second?.let { SetupStage.Held.Phone(it) }
                return
            }
            Moment.FOUND -> { val v = scene { search.bindFound(m.haUrl.orEmpty(), m.homes, news = !homeAgain && scene != Moment.FOUND.name) }; searchDrawn = true; setContent(v); return }
            null -> {}
        }
        // A step that is done says so, also as a preview's current step (reopened on a set-up panel).
        val done = shown in m.done
        // Moments after the app started (it restarts once it finds Home Assistant): no sign-in asked before the page
        // shows whether one is needed, so a session it has goes on to the dashboard with nothing in between.
        if ((shown == SetupFlow.SIGNIN && !done && m.signinChecking) || (input == Input.TOUCH && settling(m))) {
            cardTitle.put(connecting(m))
            used -= cardBody
            seeks = true
            setContent(null)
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
            SetupFlow.ACCOUNT -> scene { accountScene.bind(m.account, ::waits) }
            SetupFlow.PANES -> bindPanes(m, entered)
            else -> {
                // A pane's step fills the card itself (SetupCard.content), slot included, and sets its status
                // on every draw: it starts from none (SetupCard's promise). Its view stays attached when the step
                // sets the same one again, so a redraw every couple of seconds never cuts a drag short (#524).
                // It only goes if there's none this time: gone and back at every draw, a screen reader would read it every time.
                stepContentSet = false
                statusSet = false
                used -= quiet
                stepsById[shown]?.let { (_, step) -> screens.getValue(step.id).bind(paneCard, entered) }
                if (!statusSet) status.visibility = View.GONE
                if (!stepContentSet) setContent(null)
                return
            }
        }
        if (!searchDrawn) search.rest()
        setContent(content)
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

    /** The white button is at it: [text] says what it does meanwhile. */
    private fun waitsFor(text: String) {
        primary.says(text, waits = true)
        primary.isEnabled = false
        primary.setOnClickListener(null)
        used += primary
    }

    private fun TextView.shows(text: String, tap: () -> Unit) {
        if (this is SetupGo) says(text, waits = false) else put(text)
        used += this
        setOnClickListener { tap() }
    }

    // ---- the moments

    /** Whose colors setup is lit in (tests). */
    val lampColors: SetupLight get() = lamp.colors
    val lampSpreads: Boolean get() = lamp.spreads

    private var faceLight: SetupLight? = null

    private fun bindHello() {
        val name = person
        cardTitle.put(if (name != null) T("onboarding.hello.title", "name" to name) else T("onboarding.signin.done.title"))
        cardBody.put(T("onboarding.hello.body"))
        status.visibility = View.GONE
        if (name != null) {
            face.text = name.take(1).uppercase()
            if (faceLight != SetupLight.now) {
                faceLight = SetupLight.now
                // It takes its color from below, with the plates.
                fun round(l: SetupLight) = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(SetupLight.mix(l.a, 0xFFFFFFFF.toInt(), 0.7f), l.a)).apply { shape = GradientDrawable.OVAL }
                face.background = TransitionDrawable(arrayOf(round(SetupLight.BRAND), round(SetupLight.now))).apply { startTransition(if (SetupMove.LIGHT !in can || !moves()) 0 else SetupStage.TURN_MS.toInt()) }
            }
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
            return scene { wifiHere.bind(m.networks, m.improv, inst, spot, m.androidWifi) }.also { if (inst?.phase != InstallerWifi.Phase.CONNECTING && !wifiHere.canGoBack) asApp(m) }
        }
        wifiHere.forget()
        cardTitle.put(T("onboarding.wifi.online"))
        cardBody.put(if (w.ethernet) T("onboarding.wifi.cable") else network(w.ssid))
        // Nor an older line: a failed join from before it connected (a preview keeps the step across refreshes).
        status.visibility = View.GONE
        // Already there: on to the next step, or change the network.
        continueButton()
        ghost.shows(T("onboarding.wifi.use_another")) { if (!mayChangeWifi()) return@shows; if (m.networks != null && !m.preview) { changedFrom = inst; wifiHere.change() } else onChooseNetwork?.invoke() }
        asApp(m)
        return null
    }

    /** The way back for whoever tapped "Wall panel" and meant the app. */
    private fun asApp(m: Model) { onUseAsApp?.takeIf { !m.signedIn && !m.preview && mayUseAsApp() }?.let { use -> plain.shows(T("onboarding.use_as_app")) { use() } } }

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
        spot.qr?.let { showCode(it) }
        // Also clears a line from a moment ago, on the same step (CodeRabbit on #418).
        spot.status?.let { showStatus(it, tone(spot.tone)) } ?: run { status.visibility = View.GONE }
        val content = spot.waiting?.let { seeks = true; waits(it) }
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

    /** The stack holds up a code with [text] in it. [opened]: a phone has it already. */
    private fun showCode(text: String, opened: Boolean = false) {
        val side = (shape.code * g.dp).toInt().coerceAtLeast(px(150f))
        val made = code?.takeIf { it.first == text && it.second.picture.width >= side * 3 / 4 }?.second ?: QrCode.plate(text, side).also { code = text to it }
        held = SetupStage.Held.Code(made, opened)
    }

    private var code: Pair<String, QrCode.Plate>? = null

    /** The stack holds up a phone, which shows the three taps. */
    private fun showPhone(steps: SetupSteps) {
        val width = (shape.phone.x * g.dp).toInt()
        val key = listOf(width, haName, SetupLight.now, T("onboarding.phone.add"))
        val p = phone?.takeIf { it.first == key }?.second ?: PhonePicture(context, haName, width, SetupLight.now).also { phone = key to it }
        p.onStep = { steps.mark(it) }
        steps.mark(if (moves() || Motion.animatorsOn(context)) p.step else null)
        held = SetupStage.Held.Phone(p)
    }

    private var phone: Pair<List<Any>, PhonePicture>? = null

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
        m.leftHome?.let { left ->
            cardTitle.put(T("onboarding.ha.left.title"))
            cardBody.put(T("onboarding.ha.left.body", "home" to left.label(m.haUrl), "now" to HomeHost.of(m.haUrl.orEmpty(), left.url), "name" to left.name.ifEmpty { left.label() }))
            status.visibility = View.GONE
            // The big one ends nothing: a tap in a hurry does no harm.
            primary.shows(T("onboarding.ha.left.same")) { onLeftHome?.invoke(false) }
            plainLeft.shows(T("onboarding.ha.left.another")) { onLeftHome?.invoke(true) }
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
        steps.rows(listOf(T("onboarding.ha.step.settings"), T("onboarding.ha.step.devices"), T("onboarding.ha.step.add", "name" to haName)))
        waitingText.put(when {
            m.adding -> addText("auth.add.working")
            m.haChecking -> HA_CHECKING
            else -> T("onboarding.ha.waiting")
        })
        val different = m.differentEntry
        if (different != null) showStatus(addText("auth.add.remove", "entry" to different), ROSE)
        else status.visibility = View.GONE
        // Shared with the hotspot's card, so it may be there still.
        if (waiting.parent !== addSteps) { (waiting.parent as? ViewGroup)?.removeView(waiting); addSteps.addView(waiting, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14f) }) }
        showPhone(steps)
        steps.close = !shape.over && shape.height < 400f
        spare = cardBody
        return addSteps
    }

    private val addText = dev.glassworks.i18n.Catalog("auth")

    /** Behind More: what to do when Home Assistant doesn't show the panel. */
    private fun byHand(m: Model, again: Boolean) = scenes.more(T("onboarding.ha.more.title"), listOfNotNull(
        SetupMore.Item(T("onboarding.ha.more.again"), T("onboarding.ha.more.again.text")).takeIf { again },
        SetupMore.Item(T("onboarding.ha.more.hand"), T("onboarding.ha.more.hand.text", "ip" to panelIp(m))),
    ))

    /** Numbered lines, and the wait under them. */
    private val addSteps by lazy { LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; addView(steps, LinearLayout.LayoutParams(-1, -2)) } }
    private val steps by lazy { SetupSteps(context) }

    private fun bindPanes(m: Model, entered: Boolean): View {
        cardTitle.put(T("onboarding.panes.title"))
        used -= cardBody
        if (entered) panes.load()
        panes.bindTitles()
        panes.shardLine?.let { fine.put(it); used += fine }
        if (!panes.applying) scenes.more(T("onboarding.panes.more"), listOf(SetupMore.Item(null, T("onboarding.panes.foot"))) + panes.uses())
        val failed = panes.problem != null && panes.failed.isNotEmpty()
        if (panes.applying) waitsFor(T("onboarding.panes.applying"))
        else primary.shows(if (failed) T("onboarding.again") else T("onboarding.continue")) { panes.apply(m.preview) }
        if (failed && !panes.applying) plainLeft.shows(T("onboarding.panes.without")) { panes.without(m.preview) }
        // Nothing to say: no line left from an earlier draw (a refusal an answer since cleared).
        if (panes.problem == null) status.visibility = View.GONE
        panes.problem?.let { showStatus(it, ROSE); low = true }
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

    private fun showSigninCode(m: Model, opened: Boolean = false) = showCode("http://${m.panelIp ?: "<panel-ip>"}:${OAuth.SIGNIN_PORT}/signin${if (m.signinCode.isEmpty()) "" else "?${m.signinCode}"}", opened)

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
            showSigninCode(m, opened = input != Input.NONE)
            if (input != Input.NONE) plainLeft.shows(T("onboarding.signin.phone.again")) { phoneSeen = m.phone; model?.let { bind(it, false) } }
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
        if (phone == SignInServer.Phone.FAILED) { trouble = true; low = true }
        cardTitle.put(title)
        cardBody.put(body)
        // The phone gets nowhere either then. It may only be starting again, so the code stays.
        if (page() == PageState.STUCK && m.wifi.online && !m.preview) showStatus(if (homeBack) T("onboarding.signin.no_answer.arrow") else T("onboarding.signin.no_answer"), MU)
        else if (m.signinTip && phone == null && !m.signinMoved) {
            showStatus(addText("auth.signin.tip"), MU, aloud = false)
            spare = status // the phone's page has it too: before anything scrolls, or the code gets smaller, it goes
        } else status.visibility = View.GONE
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
            seeks = m.improv.phase != WifiStep.Phase.FAILED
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
        showCode(url)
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

    /** Not [aloud]: a screen reader comes to it after the explanation, as to any other line. Else it's read out as it comes. */
    private fun showStatus(text: String, color: Int, aloud: Boolean = true) {
        status.accessibilityLiveRegion = if (aloud) ACCESSIBILITY_LIVE_REGION_POLITE else ACCESSIBILITY_LIVE_REGION_NONE
        // What went wrong has a rose dot before it, and the same quiet letters as the rest.
        val dot = color == ROSE
        if (dot && (status.visibility != View.VISIBLE || status.text.toString() != text)) column.reveal(status)
        if (status.text.toString() != text || dotted(status) != dot) status.text = if (dot) RoseDot.before(text, g.dp, hangs = true) else text
        status.setTextColor(if (dot) SetupPieces.SOFT else color)
        status.visibility = View.VISIBLE
    }

    /**
     * The Panes step: one tile per [dev.glassworks.pane.PaneChoice], two to a row. It only chooses which panes are on: a
     * pane that is on is set up in its own steps after this one, and one that asks for itself there has no tile here
     * ([dev.glassworks.pane.PaneChoice.asksItself]). What the person sets stays here; Continue applies every card
     * through [panesStep] (the setup channel's too), each within [BUDGET_MS].
     */
    private inner class PanesView {
        private val on = BooleanArray(choices.size)

        /** How they were when they were read: only what's different is applied. */
        private val was = BooleanArray(choices.size)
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

        /** What to know before one of the shards here is picked. */
        val shardLine: String? get() = ShardsStep.ours(extras.map { it.first })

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
            choices.indices.forEach { on[it] = choices[it].asksItself || wanted(it); was[it] = on[it] }
            problem = null
            failed = emptyList()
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

        /** Continue: every card that was changed, each on its own thread, within [BUDGET_MS] in all; then on, or every problem. */
        fun apply(preview: Boolean) {
            if (applying) return
            if (!loaded) { load(); redraw(); return }
            if (preview) { previewApplied = on.copyOf(); advance(); return } // nothing applied, nothing told
            applying = true
            problem = null
            // One that asks on a step of its own has no tile here: it is never turned off from here either.
            val wanted = BooleanArray(on.size) { on[it] || choices[it].asksItself }
            // Nobody knows what one that didn't start is now: it's applied again.
            val changed = BooleanArray(on.size) { on[it] != was[it] || it in failed || choices[it].asksItself }
            redraw()
            question.answer(wanted, panesBudgetMs, changed) { o ->
                applying = false
                problem = o.problem
                failed = o.failed
                // Those nobody changed keep what they were shown against: another try leaves them alone too, whatever they do now.
                if (o.problem != null) choices.indices.filter { changed[it] }.forEach { was[it] = choices[it].asksItself || choices[it].on() }
                problemAt = o.answer
                // Gone back to from a later step: on with that one, as after every other step ([Host.next]).
                if (o.problem == null) { viewing = null; onPanesDone?.invoke() } else redraw()
            }
        }

        private fun redraw() { sync(); model?.let { bind(it, stepChanged = false) } }
    }

    /** The step being drawn set its own view ([SetupCard.content]) during this draw. */
    private var stepContentSet = false

    /** The step has said how it stands. */
    private var statusSet = false

    /** What the setup screen offers a pane's step. */
    private inner class Host(private val pane: Int) : StageHost {
        override val preview: Boolean get() = model?.preview == true
        override fun redraw() { model?.let { bind(it, stepChanged = false) } }
        override fun next() { if (model?.preview == true) advance() else { viewing = null; onStepDone?.invoke() } }
        override fun picked(on: Boolean) { if (picked.put(pane, on) != on) model?.let(::bindStage) }
        override fun hold(picture: Bitmap, name: String) { held = SetupStage.Held.Dashboard(picture, name); opens = name.takeIf { it != DashboardOptions.DEFAULT && it != DashboardOptions.CUSTOM } }
        override fun sweep() = stage.sweep()
    }

    /** Each pane step's part of this screen. */
    private val screens: Map<String, SetupScreen> by lazy { stepsById.mapValues { (_, v) -> v.second.screen(context, Host(v.first)) } }

    private val paneCard = object : SetupCard, ShardsStep.Card {
        override fun fine(text: String) {
            fine.put(text)
            used += fine
        }

        override fun title(text: String) { cardTitle.put(text) }

        override fun body(text: String?) {
            if (text == null) used -= cardBody
            else { cardBody.put(text); used += cardBody }
        }

        override fun status(text: String?, tone: SetupCard.Tone) {
            statusSet = text != null
            if (text == null) return
            if (tone == SetupCard.Tone.ROSE) low = true
            showStatus(text, when (tone) { SetupCard.Tone.MUTED -> MU; SetupCard.Tone.AMBER -> AMBER; SetupCard.Tone.GREEN -> GREEN; SetupCard.Tone.ROSE -> ROSE })
        }

        override fun qr(url: String?) { if (url == null) held = null else showCode(url) }

        override fun content(view: View?) {
            stepContentSet = true
            setContent(view)
        }

        override fun inSight(view: View, spare: View, sign: android.graphics.drawable.Drawable?) {
            this@SetupOverlay.inSight = view
            this@SetupOverlay.spare = spare
            this@SetupOverlay.sign = sign
        }

        override fun primary(text: String, enabled: Boolean, onClick: () -> Unit) {
            if (enabled) primary.shows(text, onClick) else waitsFor(text)
        }

        override fun notYet(text: String) { primary.shows(text) {}; primary.isEnabled = false }

        override fun secondary(text: String?, onClick: () -> Unit) {
            if (text == null) { used -= plainLeft; return }
            plainLeft.shows(text, onClick)
        }

        override fun more(title: String, items: List<Pair<String, String>>) =
            quiet.shows(T("onboarding.more")) { more.show(title, items.map { (lead, text) -> SetupMore.Item(lead, text) }) }

        override fun fillsCard() { fills = true }

        override fun tightButtons() = Unit // the words and the buttons share the room there is ([SetupColumn])
    }

    companion object {
        /** "Connecting to" somebody's home, while the page hasn't shown yet whether a sign-in is needed ([Model.signinChecking]). */
        fun connecting(m: Model): String = T("onboarding.connecting", "home" to HomeSearch.name(m.homes.firstOrNull { it.url == m.haUrl } ?: HaDiscovery.Found("", "")))

        /** Add panel's waiting line while Home Assistant may still connect on its own ([Model.haChecking]). */
        val HA_CHECKING: String get() = T("onboarding.ha.checking")

        /** Without touch, Bluetooth setup fills the Wi-Fi card while it takes Wi-Fi: open by itself, a retry, a join. */
        private val NO_TOUCH_IMPROV = setOf(WifiStep.Phase.AUTHORIZED, WifiStep.Phase.FAILED, WifiStep.Phase.CONNECTING)

        /** The line under "You're all set". */
        private const val LAST_WORDS = 0xFFECECF1.toInt()

        /** [stepsById]'s pane index for the device's own steps: always wanted. */
        private const val OWN = -1

        /** Continue on Panes waits this long for every card in all (the radio's Off waits for its helper). */
        const val BUDGET_MS = PanesStep.BUDGET_MS

        /** "Welcome to Glassworks" stays this long where it goes on by itself, and this long for somebody to tap. */
        const val WELCOME_MS = 3_000L
        const val WELCOME_WAITS_MS = 20_000L

        /** "Hi, …" stays this long. */
        const val HELLO_MS = 2_700L

        /** Home Assistant says whose sign-in it was within this, or it's "Signed in". */
        private const val NAME_MS = 900L

        /** "You're connected" stays this long. */
        const val ADDED_MS = 1_500L
        private const val ARROW_MS = 200L

        /** Done stays at least this long: the last plate lands, and all three light up. */
        const val DONE_MS = 3_100L

        /** Where the app has to start again for it, that falls into this time: once all three plates are lit. */
        private const val RESTART_MS = 2_000L

        /** The same with nothing moving: the words stay for the next process to go on from ([resume]). */
        private const val RESTART_STILL_MS = 600L

        /** A heading that doesn't fit on one line may be this much smaller, in dp. */
        private val SMALLER = floatArrayOf(30f, 28f, 27f)
        private const val SIGN_GAP = 12f
        private const val SLOT_GAP = 18f
        private const val TYPING_GAP = 10f
        private const val STATUS_GAP = 12f
        private const val KEYBOARD_EDGE = 6f

        /** The step whose answer reaches the devices around the stack. */
        private const val RADIO = "radio"

        /** Done waits this long for the dashboard; after it, the connecting screen says how that goes. */
        const val OPEN_WAIT_MS = 30_000L

        /** The dashboard's picture comes within this, or the plate unfolds without one. */
        private const val PICTURE_MS = 700L

        /** Still pause after setup has opened and settled before pre-linking the light spread's GPU programs. */
        private const val WARM_DELAY_MS = 1_000L
    }
}

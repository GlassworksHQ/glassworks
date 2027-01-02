/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pane

import android.content.Context
import android.graphics.drawable.Drawable
import android.view.View
import org.json.JSONObject

/**
 * Something first-boot setup waits for from a pane, and the screen that answers it. A step is state
 * ([done], [channelState]) plus the requests that complete it ([ops]), so the installer can finish it
 * over the setup channel without the screen. On the panel it is a sub-step under Panes, shown while
 * the pane's [PaneChoice] is on, and drawn through [screen]. One instance per process
 * ([PaneDefinition.setupSteps]).
 */
interface SetupStep {
    /** Short and stable: the setup channel's namespace for [ops], and `--es setup_step <id>`. */
    val id: String

    /** Its name ("Radio"): the setup page's, and the panel's where a card has no heading of its own yet. */
    val title: String

    /** Why the setup screen shows while this step isn't done, for the log. */
    val reason: String

    /** Nothing more to ask. Cheap and safe from any thread: the screen asks every couple of seconds. */
    fun done(): Boolean

    /** This step's part of the setup channel's state, under [id]. Null leaves it out. No secrets. */
    fun channelState(): JSONObject? = null

    /**
     * Setup channel requests, by name. On the wire they are `<id>.<name>`. Each runs on the channel's
     * thread, may block until it is done, and returns null when it worked, else why not.
     */
    val ops: Map<String, SetupOp> get() = emptyMap()

    /** Older wire names for [ops] (old name to op name), kept for installers that already shipped. */
    val legacyOps: Map<String, String> get() = emptyMap()

    /** Draws the step on one setup screen. Called once per screen, on the main thread. */
    fun screen(context: Context, host: SetupHost): SetupScreen
}

/** A setup channel request: the request's JSON object in, null when it worked or why not out. */
fun interface SetupOp {
    fun run(request: JSONObject): String?
}

/** What the setup screen offers a step's [SetupScreen]. Main thread. */
interface SetupHost {
    /** The screen is a preview (`--ez show_setup true`): never change anything. */
    val preview: Boolean

    /** Draw the card again: the step's own state changed. */
    fun redraw()

    /** The step was answered on the screen: move on (or close the preview). */
    fun next()

    /** The pane is on or off as picked on the step now, before anything is applied: its tile lands on the stack, or goes. */
    fun picked(on: Boolean) {}
}

/** A step's part of the setup screen. Main thread. */
interface SetupScreen {
    /** Fill [card]. [entered]: the step just became the current one. */
    fun bind(card: SetupCard, entered: Boolean)

    /** Every couple of seconds while the app runs. [current]: the screen is up on this step. */
    fun tick(current: Boolean) {}
}

/**
 * The setup screen's card while a pane's step is current. The screen sets the step's label and clears
 * everything before each [SetupScreen.bind]; the step sets what it needs.
 */
interface SetupCard {
    enum class Tone { MUTED, AMBER, GREEN, ROSE }

    fun title(text: String)

    /** The paragraph under the title; null hides it. */
    fun body(text: String?)

    /** The line under the step's content; null hides it. */
    fun status(text: String?, tone: Tone = Tone.MUTED)

    /** A QR code for [url] beside the card's text; null hides it. */
    fun qr(url: String?)

    /** The step's own view, under the title. */
    fun content(view: View?)

    /**
     * What of [content] has to be in sight without scrolling: something that's typed off somewhere else. Where a small
     * screen would hide it, [spare] goes, a part of [content] that the title says too. [sign], what's left of it, then stands
     * beside the title if there's room.
     */
    fun inSight(view: View, spare: View, sign: Drawable? = null) = Unit

    /** The main button. Not [enabled] it's at what it was asked for: [text] says that, and a ring turns beside it. */
    fun primary(text: String, enabled: Boolean = true, onClick: () -> Unit)

    /** The main button while the step still needs something of somebody, and says what: it takes no tap, and no ring turns. */
    fun notYet(text: String) = primary(text, enabled = false) {}

    /** The second button; null hides it. */
    fun secondary(text: String?, onClick: () -> Unit = {})

    /** "More", the quietest button: opens [title] with [items], each a lead and its text. For the exact names and the reasons. */
    fun more(title: String, items: List<Pair<String, String>>) = Unit

    /** The step's content takes all the room it can get: the picture above it gets small on a screen that has little. */
    fun fillsCard() = Unit

    /** Less room above the buttons, for a step whose content fills the card. */
    fun tightButtons()
}

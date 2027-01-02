/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pane

/**
 * A pane's card on setup's Panes step ("What should it do?"): its name, a line under it and a switch.
 * The step only chooses which panes are on. A pane that is on then shows its own [SetupStep]s under
 * Panes in the setup rail, where it is configured (the radio's mode). Continue on the Panes step applies
 * the cards that were changed.
 */
class PaneChoice(
    private val titleProvider: () -> String,
    val detail: String,
    /** On now. Cheap, main thread. */
    val on: () -> Boolean,
    /**
     * Applies the switch. Runs off the main thread and may block. Called on a Continue
     * that changed it, and by an older Kiln on every one. Turning a pane on only says so: its own steps configure it. Null when it worked,
     * else why not, in words for the person at the panel.
     */
    val apply: (on: Boolean) -> String?,
    /** Its icon on the card, as Home Assistant names it (`mdi:microphone`). Empty: a plain one. */
    val icon: String = "",
    /**
     * Its first [SetupStep] asks whether to use it at all (the radio's "Leave it off"), so the Panes step on the panel
     * shows no card for it and its step always follows. Everywhere else (the setup channel, Kiln) it has its card.
     */
    val asksItself: Boolean = false,
    /** A shorter name for the panel's own setup, where Settings has the exact one ("Bluetooth" for the Bluetooth proxy). Read when shown. */
    private val setupTitleProvider: (() -> String)? = null,
) {
    constructor(title: String, detail: String, on: () -> Boolean, apply: (Boolean) -> String?, icon: String = "", asksItself: Boolean = false) :
        this({ title }, detail, on, apply, icon, asksItself)

    /** Read on each panel bind and setup channel poll, even when the card is cached. */
    val title: String get() = titleProvider()

    /** What the panel's own setup calls it. */
    val setupTitle: String get() = setupTitleProvider?.invoke() ?: title
}

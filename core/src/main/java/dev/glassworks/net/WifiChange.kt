/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.net

/**
 * Changing the panel's Wi-Fi after setup (#660), from its settings or the Manage page, with a way back.
 *
 * A change joins the new network on the provisioner the setup page, Bluetooth and Kiln use ([Radio.join]). It counts
 * once the panel is on the new network and reaches Home Assistant there ([Radio.reaches]) within [tryMs]. Everything else
 * ends on the network the panel was on, which stays saved throughout ([Radio.goBack]): a join that fails, a network where
 * Home Assistant can't be reached, the time running out, and an app that restarts part way. [tryMs] leaves the way back
 * its own time, so the panel is on its old network again within the [BUDGET_MS] (2 minutes) both surfaces promise. If even that network doesn't come back, [Radio.armHotspot] lets the setup hotspot open
 * once the panel has been offline for its few minutes, as after any new Wi-Fi details.
 *
 * Wi-Fi details from Bluetooth, Kiln or the setup page meanwhile are newer, so that join is never undone: from its start
 * ([otherJoinStarted]) the change only waits. When it works, the change is over; when it doesn't, the panel still goes
 * back to the network it was on ([otherJoinEnded]).
 *
 * Before the panel leaves its network the change is saved ([Store]), with how far it is ([Step]), so an app that restarts
 * part way picks it up ([resume]) and finishes it the same way. The password never is, and no network's name goes in a
 * log line. The saved change stays until the panel is settled: on a network that counts, and with what the change did to
 * the saved networks undone ([Radio.settle]). Until then the panel is looked at every minute ([watch]).
 *
 * A network counts as settled when it is the one the panel was on, the one a newer join asked for, or one where Home
 * Assistant answers. On any other the panel goes back again. Offline, the setup hotspot opens after its few minutes.
 *
 * Plain Kotlin on one thread (the main one on the panel); [Radio]'s answers come back on it. Only [state], [block],
 * [current] and [nearby] may be read from any thread, as the Manage page does. [clock] is monotonic, in ms.
 */
class WifiChange(
    private val radio: Radio,
    private val store: Store,
    private val clock: () -> Long,
    private val schedule: (delayMs: Long, run: () -> Unit) -> () -> Unit,
    private val onChange: () -> Unit = {},
    private val log: (String) -> Unit = {},
    /**
     * Runs a read of [Radio] on this class's thread, for a page made on another, and waits for it a moment: false when
     * it didn't run in time, and then what it reads may still come.
     */
    private val reading: (() -> Unit) -> Boolean = { it(); true },
    /** From accepting a change to being on the new network with Home Assistant in reach; past it, the panel goes back. */
    private val tryMs: Long = BUDGET_MS - GO_BACK_MS,
    /** Between accepting a change and leaving the network: the answer to the page that sent it gets out first. */
    private val startDelayMs: Long = 2_000L,
    /** How often a joined network is asked again whether Home Assistant answers there. */
    private val checkEveryMs: Long = 5_000L,
    /** After a restart part way: how long the panel gets, once Wi-Fi is on, to show Home Assistant on the new network. */
    private val resumeMs: Long = 60_000L,
    /** After a restart part way: how long Wi-Fi may stay off before the row says the panel is stuck. It is still watched. */
    private val offMs: Long = 3 * 60_000L,
) {
    /**
     * A saved network: its [name], the device's id for it (another one after a reboot), and its kind of security, since
     * two can have one name; null when not known. Logs print the id only.
     */
    data class Network(val name: String, val id: Int, val security: String? = null) {
        override fun toString(): String = "#$id"

        /** The same saved network, whatever its id is now. */
        fun same(o: Network): Boolean = name == o.name && (security == null || o.security == null || security == o.security)
    }

    /**
     * What was saved before a change: the kinds of security its target was saved with ([kept], empty when it wasn't), and
     * the names of the networks that were switched off ([off]). Undoing the change leaves those as they were.
     */
    data class Before(val kept: Set<String> = emptySet(), val off: Set<String> = emptySet()) {
        override fun toString(): String = "$kept,${off.size}"
    }

    /** Why this device can't change Wi-Fi from the app ([Radio.block]). */
    enum class Block {
        /** Android lets the app only suggest networks here, and a suggestion never moves the panel off one that works. */
        SUGGESTIONS_ONLY,

        /** The same on Android 10, only because the app may not draw over other apps: allowing that lifts it. */
        NO_OVERLAY,

        /** The app has no location access, so Android hides which network it is on: no way back could be known. */
        NO_LOCATION,

        /** The panel's Wi-Fi isn't up yet (its service is starting). */
        NOT_READY,
    }

    /** Why a change didn't stay. */
    enum class Why {
        PASSWORD, NO_CONNECTION, NO_HOME_ASSISTANT, TIMED_OUT, INTERRUPTED,

        /** It didn't come up in time, and it has a password: Android often doesn't say that one is wrong (an S1 Plus, 2026-12-25). */
        MAYBE_PASSWORD,

        /** Another app saved the network, so Android kept its password, and the network didn't come up with that one. */
        KEPT_PASSWORD,

        /** Newer Wi-Fi details from another channel took over, and their network didn't work either. */
        REPLACED,
    }

    /** How a [Radio.join] ended. */
    sealed interface Joined {
        data object Ok : Joined

        data class Failed(val why: Why) : Joined

        /** Another channel sent Wi-Fi details meanwhile (Bluetooth, Kiln, the setup page): that join is the one now. */
        data object Superseded : Joined
    }

    /** What [start] refused, and why. */
    sealed interface Refusal {
        data class Blocked(val block: Block) : Refusal

        /** A change is under way already. */
        data object Busy : Refusal

        /** Not on Wi-Fi now: there would be no network to come back to. */
        data object NotOnWifi : Refusal

        /** The panel is on that network already. */
        data object Same : Refusal

        /** The change couldn't be saved before leaving: without it a restart part way would lose the way back. */
        data object NotSaved : Refusal

        /** Whether the new network is saved already couldn't be read: a way back might forget the person's own. */
        data object SavedUnknown : Refusal
    }

    /** How [forget] ended. */
    enum class Forgot {
        DONE,

        /** Forgotten, but Android couldn't save that: it may be back after a restart. */
        UNTIL_RESTART,

        /** Android refused: something other than this app saved it. */
        REFUSED,

        /** The panel is on that network. */
        IN_USE,

        /** A change, or another join, is under way or isn't settled yet. */
        BUSY,

        /** Which network the panel is on, or what is saved, can't be told now. */
        UNKNOWN,
    }

    /** The device's Wi-Fi, as a change needs it. Main thread; every `done` is called once, on it. */
    interface Radio {
        /** Why the device can't change networks from the app now, or null when it can. */
        fun block(): Block?

        /** The saved network the panel is on now, or null when it is on none (or can't tell). */
        fun current(): Network?

        /** Wi-Fi is up: not switched off, not still starting, not parked while the setup hotspot runs. */
        fun on(): Boolean

        /** What is saved before a change to the network called [name], or null when it can't tell. */
        fun before(name: String): Before?

        /** Networks nearby, strongest first, for the person to pick from. */
        fun nearby(): List<String> = emptyList()

        /** The saved networks but the one the panel is on; empty when it can't tell. */
        fun saved(): List<String> = emptyList()

        /** Forgets the saved network called [name], never the one the panel is on. */
        fun forget(name: String): Forgot = Forgot.UNKNOWN

        /** Joins [name]. A failed join is back on the network it left ([Joined.Failed]). */
        fun join(name: String, password: String, done: (Joined) -> Unit)

        /** Joins [to], which is saved already, with its saved password ([Joined.Failed] when it didn't come up). */
        fun useSaved(to: Network, done: (Joined) -> Unit)

        /** Stops a [join] or a [useSaved] in progress; its `done` may still come, and is ignored. */
        fun cancel()

        /**
         * From [p]'s target back to its previous network. The target is only switched off, so Android can't return to it;
         * it stays saved until [settle]. True once on the previous network again.
         */
        fun goBack(p: Pending, done: (Boolean) -> Unit)

        /**
         * The panel is where it stays: on [p]'s target ([stays]), or not, and then the target is forgotten unless it was
         * saved before. Networks the change switched off are on again, and all of it lasts past a restart. False when
         * that isn't all done: asked again later.
         */
        fun settle(p: Pending, stays: Boolean): Boolean

        /** Whether the last scan saw [name]; asks for a new one, for the next look. */
        fun inRange(name: String): Boolean

        /** This boot of the device, told from any other; null when it can't tell. */
        fun boot(): String?

        /** Whether Home Assistant answers over the network the panel is on now (true while the panel has none to reach). */
        fun reaches(done: (Boolean) -> Unit)

        /** New Wi-Fi details are on their way: the setup hotspot stops, and comes back if the panel then stays offline. */
        fun armHotspot()
    }

    /** How far a change is, as saved. */
    enum class Step {
        /** On the way to the target, or on it asking Home Assistant. */
        TRYING,

        /** A newer join from another channel, to [Pending.other], took over. */
        OTHER,

        /** The target didn't work: going back, or watched until the panel is settled. */
        RETURNING,

        /** The change is over, off its target. Only what it did to the saved networks isn't undone yet ([Radio.settle]). */
        OVER,
    }

    /** A change that isn't settled, as saved before the panel leaves its network: never its password. */
    data class Pending(
        val target: String,
        val previous: Network,
        val before: Before = Before(),
        val step: Step = Step.TRYING,
        /** Why the target didn't work, once [step] is [Step.RETURNING]. */
        val why: Why? = null,
        /** The network of the newer join, while [step] is [Step.OTHER]. */
        val other: String? = null,
        /** The boot it was over in ([Radio.boot]), once [step] is [Step.OVER]. */
        val boot: String? = null,
    ) {
        /** The target stays saved: a newer join asked for it too. */
        val otherIsTarget: Boolean get() = step == Step.OTHER && other == target

        override fun toString(): String = "$previous,$before,$step"
    }

    /**
     * The network the last change that stayed went to, and the one it left, which stays saved. After a reboot Android may
     * come up on [previous] again, as when one router has both: [prefer] then moves the panel to [target] once, in the
     * boot after [boot].
     */
    data class Choice(val target: Network, val previous: Network, val boot: String?) {
        override fun toString(): String = "$target,$previous"
    }

    /** Where [Pending] and [Choice] are kept across a restart. Null clears one; false when it couldn't be written. */
    interface Store {
        fun load(): Pending?
        fun save(p: Pending?): Boolean
        fun choice(): Choice?
        fun choose(c: Choice?): Boolean
    }

    sealed interface State {
        /** Nothing under way; [last]: how the last change ended, in this run of the app. */
        data class Idle(val last: Last? = null) : State

        /** Joining [target] from [previous] until [untilMs]. [joined]: on it, asking Home Assistant. */
        data class Joining(val target: String, val previous: Network, val untilMs: Long, val joined: Boolean = false) : State

        /** Another channel's join took over from the change to [target]: waiting for how it ends. [previous] is still the way back. */
        data class Waiting(val target: String, val previous: Network) : State

        /** [target] didn't work ([why]): on the way back to [previous]. */
        data class GoingBack(val target: String, val previous: Network, val why: Why) : State
    }

    sealed interface Last {
        /** On [target] with Home Assistant in reach. Not [saved]: Android couldn't keep it for the next restart. */
        data class Joined(val target: String, val saved: Boolean = true) : Last

        /** [target] didn't work ([why]); back on [previous]. */
        data class Back(val target: String, val previous: String, val why: Why) : Last

        /** [target] didn't work ([why]), and [previous] didn't come back either. */
        data class Stuck(val target: String, val previous: String, val why: Why) : Last
    }

    @Volatile var state: State = State.Idle()
        private set

    /** The change that isn't settled yet, as saved: under way, or watched after it ended. */
    private var pending: Pending? = null

    /** Counts changes: an answer or a timer from an earlier one changes nothing. */
    private var run = 0
    private var cancelDeadline: (() -> Unit)? = null
    private var cancelLater: (() -> Unit)? = null

    private class Seen(val block: Block?, val current: Network?)

    /** What the last read found, for a page while the thread is busy. */
    @Volatile private var seen: Seen? = null
    @Volatile private var near: List<String> = emptyList()
    @Volatile private var others: List<String> = emptyList()

    private fun read(): Seen? {
        reading { seen = Seen(runCatching { radio.block() }.getOrNull(), runCatching { radio.current() }.getOrNull()) }
        return seen
    }

    /** Why the device can't change networks from the app now, or null when it can; as last read while the thread is busy. */
    fun block(): Block? = read().let { if (it == null) Block.NOT_READY else it.block }

    /** The network the panel is on, or null when it is on none or can't tell; as last read while the thread is busy. */
    fun current(): Network? = read()?.current

    /** Networks nearby; as last read while the thread is busy. */
    fun nearby(): List<String> {
        reading { near = runCatching { radio.nearby() }.getOrDefault(emptyList()) }
        return near
    }

    /**
     * The saved networks the panel isn't on, which [forget] takes; as last read while the thread is busy. None while a
     * change isn't settled: it may still need one of them.
     */
    fun saved(): List<String> {
        reading { others = if (unsettled() || radio.block() != null) emptyList() else runCatching { radio.saved() }.getOrDefault(emptyList()) }
        return others
    }

    /** A change is under way, or over but still looking for a network it can stay on. */
    private fun unsettled() = state !is State.Idle || pending.let { it != null && it.step != Step.OVER }

    /**
     * Forgets the saved network called [name], never the one the panel is on. The network the last change chose or left
     * isn't gone back to after a restart then ([prefer]). On this class's thread.
     */
    fun forget(name: String): Forgot {
        if (unsettled()) return Forgot.BUSY
        val done = radio.forget(name)
        log("Wi-Fi: forgetting a saved network: ${done.name.lowercase()}")
        if (done != Forgot.DONE && done != Forgot.UNTIL_RESTART) return done
        if (store.choice()?.let { it.target.name == name || it.previous.name == name } == true) {
            store.choose(null)
            // [prefer] may be waiting for its next look, with that choice in hand. Nothing else waits without a change.
            if (pending == null && !uncleared) { run++; cancelTimers() }
        }
        // How the last change ended names a network that is gone now.
        val last = (state as? State.Idle)?.last
        if (last is Last.Back && last.target == name) { state = State.Idle(); onChange() }
        return done
    }

    /**
     * Starts a change to [name] with [password] (empty for an open network, or to use the password a saved one has; a
     * typed one replaces it, and Android can't give the old one back): null once it is under way (the panel leaves its network after
     * [startDelayMs]), else why not. Nothing changes on a refusal.
     */
    fun start(name: String, password: String): Refusal? {
        radio.block()?.let { return Refusal.Blocked(it) }
        if (state !is State.Idle) return Refusal.Busy
        val prev = radio.current() ?: return Refusal.NotOnWifi
        if (prev.name == name) return Refusal.Same
        // An earlier change that isn't settled: undo it first, or it never would be, and what it switched off would count
        // as off before this one. If Android won't, its network stays saved, but off.
        val old = pending
        if (old != null && old.target != name) radio.settle(old, stays = prev.name == old.target)
        val read = radio.before(name)
        val before = old?.takeIf { it.target == name }?.before ?: read ?: return Refusal.SavedUnknown
        // The last try may have saved it: its password is there to use, though undoing this one still forgets it.
        val saved = before.kept.isNotEmpty() || read?.kept?.isNotEmpty() == true
        dropChoice = false
        again = null
        val p = Pending(name, prev, before)
        if (!store.save(p)) return Refusal.NotSaved
        val mine = begin(p)
        state = State.Joining(name, prev, clock() + tryMs)
        log("Wi-Fi change: accepted (the new network ${if (before.kept.isEmpty()) "isn't" else "is"} saved already); back on $prev unless it works within ${tryMs / 1000} s")
        deadline(mine, tryMs)
        later(mine, startDelayMs) {
            radio.armHotspot()
            val done = { r: Joined -> if (mine == run) joined(mine, r) }
            if (password.isEmpty() && saved) radio.useSaved(Network(name, -1), done) else radio.join(name, password, done)
        }
        onChange()
        return null
    }

    /** [p] is the change now: nothing of an earlier one answers or fires any more. */
    private fun begin(p: Pending): Int {
        cancelTimers()
        pending = p
        return ++run
    }

    /**
     * After the app starts: a change saved by a run that ended part way is finished as it would have been. Once Wi-Fi is
     * on, the panel gets [resumeMs] to show a network that counts ([look]); else back to the old one.
     */
    fun resume() {
        if (state !is State.Idle || pending != null) return
        val p = store.load() ?: return prefer()
        val mine = begin(p)
        if (p.step == Step.OVER) return overBefore(mine, clock() + PREFER_MS)
        state = when (p.step) {
            Step.TRYING -> State.Joining(p.target, p.previous, clock() + resumeMs)
            Step.OTHER -> State.Waiting(p.target, p.previous)
            Step.RETURNING, Step.OVER -> State.GoingBack(p.target, p.previous, p.why ?: Why.INTERRUPTED)
        }
        log("Wi-Fi change: picked up after a restart ($p); back on ${p.previous} unless it works within ${resumeMs / 1000} s of Wi-Fi being on")
        resumed(mine, clock() + offMs)
        onChange()
    }

    /**
     * After a restart, for a change that was over: only the cleanup is left. But for one case: on Android 6 and 7 a save
     * that was held leaves the new network on for the next boot, and the old one off. A panel that comes up there goes
     * back as it did before the reboot, unless Home Assistant answers.
     */
    private fun overBefore(mine: Int, until: Long) {
        val p = pending ?: return
        val boot = radio.boot()
        if (boot != null && boot == p.boot) return cleanUp(mine, WATCH_MS)
        val now = if (radio.on()) radio.current() else null
        when {
            now == null && clock() < until -> later(mine, checkEveryMs) { overBefore(mine, until) }
            now?.name == p.target -> {
                val back = p.copy(step = Step.RETURNING, boot = null)
                val m = begin(back)
                store.save(back)
                state = State.GoingBack(p.target, p.previous, p.why ?: Why.INTERRUPTED)
                resumed(m, clock() + offMs)
                onChange()
            }
            else -> cleanUp(mine, WATCH_MS, atStart = true)
        }
    }

    /**
     * What a change that is over still owes: its network forgotten, and that saved. Tried again after [wait], twice as
     * long each time, and no more after [WATCH_MAX_MS]: a held save only goes through after a reboot, and the next start
     * tries again. Nothing else: the panel isn't moved, and the hotspot isn't touched. Not while the panel is on that
     * network: somebody put it there.
     */
    private fun cleanUp(mine: Int, wait: Long, atStart: Boolean = false) {
        val p = pending ?: return
        val done = radio.on() && radio.current().let { it != null && it.name != p.target } && radio.settle(p, stays = false)
        when {
            done -> { clear(mine); if (atStart) prefer() }
            wait <= WATCH_MAX_MS -> later(mine, wait) { cleanUp(mine, wait * 2, atStart) }
        }
    }

    /** Nothing is left of the change. Saved again until it is, or a restart would take the change up again. */
    private fun clear(mine: Int) {
        pending = null
        uncleared = !store.save(null)
        if (!uncleared) return
        log("Wi-Fi change: couldn't clear the saved change; trying again")
        later(mine, WATCH_MS) { clear(mine) }
    }

    private var uncleared = false

    /** After a restart: wait for Wi-Fi, which can take its time after a reboot, and only then count [resumeMs]. */
    private fun resumed(mine: Int, offUntil: Long) {
        val p = pending ?: return
        if (!radio.on()) {
            if (clock() < offUntil) return later(mine, checkEveryMs) { resumed(mine, offUntil) }
            log("Wi-Fi change: Wi-Fi is off")
            return stuck(mine, p.why ?: Why.INTERRUPTED)
        }
        (state as? State.Joining)?.let { state = it.copy(untilMs = clock() + resumeMs) }
        deadline(mine, resumeMs)
        waitToSettle(mine)
    }

    private fun waitToSettle(mine: Int) {
        val p = pending ?: return
        val now = radio.current()
        (state as? State.Joining)?.let { if (now?.name == p.target && !it.joined) { state = it.copy(joined = true); onChange() } }
        look(mine) {
            // It was decided already that the target doesn't work: no need to wait on it, or on another without Home Assistant.
            if (p.step == Step.RETURNING && now != null) back(mine, p.why ?: Why.INTERRUPTED)
            else later(mine, checkEveryMs) { waitToSettle(mine) }
        }
    }

    /**
     * Once per boot: a panel that came up on the network its last change left, though the one it went to is in range, is
     * moved there again. That is a change like any other, saved before it starts, with the same check and the same way
     * back, so it can't strand the panel. It starts only when it can be judged fairly: once Home Assistant answers on the
     * network the panel is on, or hasn't for [ALONE_MS], when there is nothing to lose. After a power cut Home Assistant
     * may take longer to start than the panel: silent on both networks, it says nothing about the chosen one, and that is
     * tried again in this boot, after a longer pause each time ([AGAIN_MS]), so the panel doesn't hop between the two.
     */
    private fun prefer() {
        val c = store.choice() ?: return
        val boot = radio.boot() ?: return
        if (c.boot == boot) return
        cancelTimers()
        silent = 0
        prefer(++run, c, boot, clock() + PREFER_MS, null)
    }

    /** Rounds in this boot that found Home Assistant silent on both networks. */
    private var silent = 0

    /** The change under way is [prefer]'s, begun with Home Assistant silent: what to try again if it is silent there too. */
    private var again: Choice? = null

    private fun preferAgain(mine: Int, c: Choice) {
        val pause = AGAIN_MS.getOrNull(silent++) ?: return
        log("Wi-Fi change: Home Assistant is silent on both networks; the chosen one again in ${pause / 60_000} min, or once it answers")
        prefer(mine, c, c.boot ?: return, clock() + pause + PREFER_MS, clock())
    }

    private fun prefer(mine: Int, c: Choice, boot: String, until: Long, aloneSince: Long?) {
        if (mine != run) return
        fun again(alone: Long?) { if (clock() < until) later(mine, PREFER_EVERY_MS) { prefer(mine, c, boot, until, alone) } }
        val now = (if (radio.on()) radio.current() else null) ?: return again(aloneSince)
        // Where it should be, or somewhere the change knows nothing about: nothing to do in this boot.
        if (!now.same(c.previous)) { store.choose(c.copy(boot = boot)); return }
        val before = radio.before(c.target.name) ?: return again(aloneSince)
        if (before.kept.isEmpty()) { store.choose(null); return } // forgotten since, in Android's settings
        if (!radio.inRange(c.target.name)) return again(aloneSince)
        radio.reaches { ok ->
            if (mine != run) return@reaches
            val since = aloneSince ?: clock()
            if (!ok && clock() - since < (if (silent == 0) ALONE_MS else AGAIN_MS[silent - 1])) return@reaches again(since)
            // Android moved the panel while Home Assistant was asked: the way back would lead to the wrong network.
            if (radio.current()?.same(now) != true) return@reaches again(since)
            // Marked first: whatever happens, this boot doesn't try again.
            if (!store.choose(c.copy(boot = boot))) return@reaches
            val p = Pending(c.target.name, now, before)
            if (!store.save(p)) return@reaches
            log("Wi-Fi change: up on the network the last change left; selecting the chosen one again")
            val m = begin(p)
            // Home Assistant answers here: if it doesn't there, the choice was wrong. Else the next boot may try again.
            dropChoice = ok
            this.again = if (ok) null else c.copy(boot = boot)
            state = State.Joining(p.target, p.previous, clock() + tryMs)
            deadline(m, tryMs)
            radio.useSaved(c.target) { r -> if (m == run) joined(m, r) }
            onChange()
        }
    }

    /** The change under way is [prefer]'s, and the choice goes with it if it doesn't work. */
    private var dropChoice = false

    /** Whether the network the panel is on now settles the change; [no] when it doesn't, or there is none. */
    private fun look(mine: Int, no: () -> Unit) {
        val p = pending ?: return
        val now = radio.current()
        when {
            now == null -> no()
            // The newer join's network, and it is up: that join worked, as it would have without the restart.
            p.step == Step.OTHER && now.name == p.other -> ended(mine, null)
            now.same(p.previous) -> ended(mine, Last.Back(p.target, p.previous.name, p.why ?: Why.INTERRUPTED))
            else -> radio.reaches { ok ->
                if (mine != run) return@reaches
                if (ok && radio.current()?.name == now.name) ended(mine, if (now.name == p.target) Last.Joined(p.target) else null) else no()
            }
        }
    }

    /** The panel is on a network it stays on. The change is over once what it did is undone; until then it is watched. */
    private fun ended(was: Int, last: Last?) {
        if (was != run) return
        val p = pending ?: return
        val mine = begin(p)
        val stays = last is Last.Joined || p.otherIsTarget
        val settled = runCatching { radio.settle(p, stays) }.getOrDefault(false)
        when {
            last is Last.Joined -> store.choose(Choice(radio.current()?.takeIf { it.name == p.target } ?: Network(p.target, -1), p.previous, radio.boot()))
            // A newer join chose another network, or the chosen one doesn't work.
            p.step == Step.OTHER && last == null || dropChoice -> store.choose(null)
        }
        dropChoice = false
        val next = again.takeIf { settled && last is Last.Back && last.why == Why.NO_HOME_ASSISTANT }
        again = null
        val before = state
        state = State.Idle(if (last is Last.Joined) last.copy(saved = settled) else last)
        if (settled || stays) {
            if (!settled) log("Wi-Fi change: Android couldn't save the new network for the next restart")
            clear(mine)
        } else {
            log("Wi-Fi change: over, but not all of it is undone yet; trying again")
            val over = p.copy(step = Step.OVER, other = null, boot = radio.boot())
            pending = over
            if (!store.save(over)) log("Wi-Fi change: couldn't save that it is over")
            later(mine, WATCH_MS) { cleanUp(mine, WATCH_MS) }
        }
        if (state != before) onChange()
        if (next != null && !uncleared) preferAgain(mine, next)
    }

    /** The old network didn't come back: the setup hotspot may open, and the panel is watched until it is settled. */
    private fun stuck(was: Int, why: Why) {
        if (was != run) return
        val p = pending ?: return
        val mine = begin(p)
        again = null
        log("Wi-Fi change: the previous network didn't come back; the setup hotspot opens if the panel stays offline")
        // Not while Wi-Fi is parked: the hotspot may be on then, with someone using it, and arming it closes it. [watch]
        // arms it once Wi-Fi is back and the panel is offline.
        val on = radio.on()
        if (on) radio.armHotspot()
        armNext = !on
        state = State.Idle(Last.Stuck(p.target, p.previous.name, why))
        gap = WATCH_MS
        watch(mine, clock() + gap)
        onChange()
    }

    /** How long until the next way back while [watch]ing: longer each time, so a network that is gone isn't hunted for. */
    private var gap = WATCH_MS

    /** The hotspot isn't counting while [watch]ing: Wi-Fi was parked, or the panel has been on a network since. */
    private var armNext = false

    /**
     * Every minute until the change is settled: a network that counts ends it ([look]), as when the old one comes back by
     * itself. On another one, or offline, both networks get a turn from [backAt]: the target, in case the old one is gone
     * for good and Home Assistant is only up there now, then the old one again. Not while Wi-Fi is off or the setup
     * hotspot has the radio, and the turns are far enough apart for the hotspot to open in between. Nor while the app
     * can't tell which network the panel is on (location was switched off): nothing could settle it, so leaving one
     * that may work would never end.
     */
    private fun watch(mine: Int, backAt: Long) {
        later(mine, WATCH_MS) {
            val p = pending ?: return@later
            // A newer join's network gets time to come up by itself once Wi-Fi is back.
            val newer = p.step == Step.OTHER && !p.otherIsTarget
            if (!radio.on()) return@later watch(mine, if (newer) maxOf(backAt, clock() + WATCH_MS + resumeMs) else backAt)
            // Off a network it was on for a while: the hotspot stopped counting then, and counts again.
            val now = radio.current() != null
            if (armNext && !now) radio.armHotspot()
            armNext = now
            look(mine) {
                if (clock() < backAt || radio.block() != null) return@look watch(mine, backAt)
                val home = {
                    radio.goBack(p) { ok ->
                        if (mine != run) return@goBack
                        if (ok) return@goBack ended(mine, Last.Back(p.target, p.previous.name, p.why ?: Why.INTERRUPTED))
                        // The target came up for its turn, and the hotspot stopped counting.
                        if (armNext && radio.on() && radio.current() == null) { radio.armHotspot(); armNext = false }
                        gap = (gap * 2).coerceIn(WATCH_GAP_MS, WATCH_MAX_MS)
                        watch(mine, clock() + gap)
                    }
                }
                if (newer) home() else tryTarget(mine, p, home)
            }
        }
    }

    /** One look at [p]'s target for Home Assistant, which ends the change there; else [no], and the caller leaves it again. */
    private fun tryTarget(mine: Int, p: Pending, no: () -> Unit) {
        // Its password was wrong, or it isn't saved any more: it can't come up.
        if (p.why == Why.PASSWORD || radio.before(p.target)?.kept?.isEmpty() == true) return no()
        radio.useSaved(Network(p.target, -1)) { r ->
            if (mine != run) return@useSaved
            if (r != Joined.Ok) return@useSaved no()
            armNext = true
            radio.reaches { ok ->
                if (mine != run) return@reaches
                if (ok && radio.current()?.name == p.target) ended(mine, Last.Joined(p.target)) else no()
            }
        }
    }

    private fun joined(mine: Int, r: Joined) {
        val s = state as? State.Joining ?: return
        when (r) {
            Joined.Ok -> {
                log("Wi-Fi change: on the new network; asking Home Assistant")
                state = s.copy(joined = true)
                onChange()
                check(mine)
            }
            is Joined.Failed -> back(mine, r.why)
            Joined.Superseded -> {
                // Told by [otherJoinStarted] before, as a rule; if not, that join is the one now all the same.
                log("Wi-Fi change: other Wi-Fi details came in; that join is the one now")
                ended(mine, null)
            }
        }
    }

    /**
     * On the new network: Home Assistant answers there, or ask again until the deadline. The answer counts only while the
     * panel is still on the new network after it, so one that came over another network never keeps the change.
     */
    private fun check(mine: Int) {
        radio.reaches { ok ->
            if (mine != run) return@reaches
            val s = state as? State.Joining ?: return@reaches
            if (ok && radio.current()?.name == s.target) {
                log("Wi-Fi change: Home Assistant answers on the new network; it stays")
                ended(mine, Last.Joined(s.target))
            } else later(mine, checkEveryMs) { check(mine) }
        }
    }

    /**
     * Another channel (Bluetooth, Kiln, the setup page) starts a join of its own, to [name]: a change that isn't settled
     * stops here, before its deadline or its way back could undo that join. It stays saved, with that it was taken over,
     * so a restart meanwhile knows the newer network too.
     */
    fun otherJoinStarted(name: String) {
        again = null
        val p = pending?.takeIf { it.step != Step.OVER }?.copy(step = Step.OTHER, other = name)
        if (p == null) {
            // Nothing to take over: [prefer] and [cleanUp] only keep out of its way. Its own network isn't forgotten any more.
            run++
            cancelTimers()
            if (pending?.target == name) clear(run)
            return
        }
        dropChoice = false
        begin(p)
        if (!store.save(p)) log("Wi-Fi change: couldn't save that another join took over")
        state = State.Waiting(p.target, p.previous)
        log("Wi-Fi change: other Wi-Fi details came in; waiting for that join")
        onChange()
    }

    /** That join ended: it is the panel's network now when it [worked], else the panel goes back to the one it was on. */
    fun otherJoinEnded(worked: Boolean) {
        val s = state
        if (s is State.Waiting) return if (worked) ended(run, null) else back(run, Why.REPLACED)
        val over = pending?.step == Step.OVER
        if (pending != null && !over) return // a change that took over from that join
        if (worked) {
            // What an earlier change chose, and how it ended, says nothing about the network the panel is on now.
            store.choose(null)
            if (s is State.Idle && s.last != null) { state = State.Idle(); onChange() }
        }
        if (over) cleanUp(run, WATCH_MS) else if (uncleared) clear(run)
    }

    private fun cancelTimers() {
        cancelLater?.invoke(); cancelLater = null
        cancelDeadline?.invoke(); cancelDeadline = null
    }

    /**
     * The service is ending: nothing of this run answers or fires any more. A change under way stays saved, so the next
     * start finishes it ([resume]).
     */
    fun close() {
        run++
        cancelTimers()
    }

    private fun deadline(mine: Int, ms: Long) {
        cancelDeadline?.invoke()
        cancelDeadline = schedule(ms) {
            cancelDeadline = null
            if (mine != run) return@schedule
            when (val s = state) {
                is State.Joining -> {
                    log("Wi-Fi change: ${if (s.joined) "Home Assistant didn't answer on the new network" else "the join didn't finish"} in time")
                    if (!s.joined) radio.cancel()
                    back(mine, if (s.joined) Why.NO_HOME_ASSISTANT else Why.TIMED_OUT)
                }
                is State.Waiting -> back(mine, Why.REPLACED)
                is State.GoingBack -> back(mine, s.why)
                is State.Idle -> {}
            }
        }
    }

    private fun back(was: Int, why: Why) {
        if (was != run) return
        val p = (pending ?: return).copy(step = Step.RETURNING, why = why, other = null)
        val mine = begin(p)
        if (!store.save(p)) log("Wi-Fi change: couldn't save that the panel goes back")
        state = State.GoingBack(p.target, p.previous, why)
        log("Wi-Fi change: ${why.name.lowercase()}; going back to ${p.previous}")
        onChange()
        radio.goBack(p) { ok ->
            if (mine != run) return@goBack
            if (ok) {
                log("Wi-Fi change: back on the previous network")
                ended(mine, Last.Back(p.target, p.previous.name, why))
            } else stuck(mine, why)
        }
    }

    private fun later(mine: Int, ms: Long, f: () -> Unit) {
        cancelLater?.invoke()
        cancelLater = schedule(ms) { cancelLater = null; if (mine == run) f() }
    }

    companion object {
        /** From accepting a change to being back on the old network when it doesn't work: the words on both surfaces say 2 minutes. */
        const val BUDGET_MS = 2 * 60_000L

        /** Kept of [BUDGET_MS] for the way back: the provisioner gives a network 30 seconds to come up, asked every half second. */
        const val GO_BACK_MS = 32_000L

        /** How often a panel that isn't settled is looked at, and the longest between two tries of the way back. */
        const val WATCH_MS = 60_000L
        const val WATCH_MAX_MS = 10 * 60_000L

        /** The shortest time between two such tries after the first: longer than the 3 minutes the hotspot waits offline. */
        const val WATCH_GAP_MS = 4 * 60_000L

        /** After a boot, [prefer] looks this often and this long, and gives Home Assistant this long to answer first. */
        const val PREFER_EVERY_MS = 10_000L
        const val PREFER_MS = 15 * 60_000L
        const val ALONE_MS = 45_000L

        /** Then the pauses before the chosen network's next tries while Home Assistant is silent on both. After the last, the next boot. */
        val AGAIN_MS = longArrayOf(5, 10, 20, 40, 60).map { it * 60_000L }
    }
}

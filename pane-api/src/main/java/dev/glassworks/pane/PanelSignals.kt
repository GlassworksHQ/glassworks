/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pane

import java.util.concurrent.CopyOnWriteArrayList

/**
 * The panel's own keys and players, for whoever listens: installed shards (#2489). A pane or the core says what
 * happened here, and nothing more runs unless someone [listen]s for that kind, so a key press or a track change nobody
 * wants costs one volatile read. Process-wide; any thread.
 */
object PanelSignals {
    /** A kind of signal a listener asks for. */
    enum class Kind { KEYS, NOW_PLAYING }

    /** Hears the signals of the kinds it asked for, on the thread that raised them. */
    interface Listener {
        /** A key the frame exposes was pressed: [key] as its Home Assistant event entity says, [type] its event type. */
        fun key(key: String, type: String)

        /** What one of [players] plays may have changed: ask each again. */
        fun playersChanged()
    }

    /** What a player plays now. [title] and the rest are null where the player doesn't know them. */
    data class Playing(val state: State, val title: String? = null, val artist: String? = null, val album: String? = null) {
        enum class State { IDLE, PLAYING, PAUSED }
    }

    /** One of the panel's own players: [now] never blocks. */
    fun interface Player {
        fun now(): Playing
    }

    @Volatile private var listener: Listener? = null
    @Volatile private var kinds: Set<Kind> = emptySet()
    private val playerList = CopyOnWriteArrayList<Pair<String, Player>>()

    /** The players now, by name, in the order they were added. */
    val players: List<Pair<String, Player>> get() = playerList.toList()

    /** [l] hears [wanted] from now on; an empty set or a null listener stops them. One listener for the process. */
    fun listen(l: Listener?, wanted: Set<Kind>) {
        listener = l
        kinds = if (l == null) emptySet() else wanted.toSet()
    }

    /** Whether someone listens for [kind] now. */
    fun wants(kind: Kind): Boolean = kind in kinds

    /** A key was pressed; see [Listener.key]. */
    fun key(key: String, type: String) {
        if (Kind.KEYS !in kinds) return
        listener?.key(key, type)
    }

    /** Adds [player] under [name], replacing one of that name. Say [playerChanged] when what it plays changes. */
    fun addPlayer(name: String, player: Player) {
        playerList.removeAll { it.first == name }
        playerList += name to player
        playerChanged()
    }

    /** Removes the player [name] added, if it's still [player]. */
    fun removePlayer(name: String, player: Player) {
        if (playerList.removeAll { it.first == name && it.second === player }) playerChanged()
    }

    /** What a player plays may have changed. */
    fun playerChanged() {
        if (Kind.NOW_PLAYING !in kinds) return
        listener?.playersChanged()
    }
}

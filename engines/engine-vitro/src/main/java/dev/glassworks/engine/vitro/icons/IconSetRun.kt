/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.icons

/**
 * One look through a Home Assistant's scripts ([files]) for the icons [asked] for, by their full names (`phu:ard`), and for
 * those in use ([used]) whose set is no longer at the address it was read from ([known], by prefix): a new version. A set
 * is looked for where it was, then script by script until each is found: not in those an earlier run for the same names
 * read ([seen]), and last in those it couldn't ([unread]). Blocking.
 */
internal class IconSetRun(
    private val files: IconSetFiles,
    private val known: Map<String, String>,
    val asked: Set<String>,
    private val used: Set<String>,
    private val seen: Set<String>,
    private val unread: Set<String>,
) {
    /** What was found up to now, also by a run that was stopped: the icons, and the script of each set. */
    val icons = HashMap<String, SetIcon>()
    val scripts = HashMap<String, String>()

    /** The scripts read with all of the set's files the names are in, and those of which something couldn't be. */
    val nowSeen = HashSet<String>()
    val nowUnread = HashSet<String>()

    /** Every script there is now. */
    var here = emptyList<String>()
        private set

    fun read() {
        here = files.scripts()
        val moved = known.filterValues { it !in here }.keys
        val names = (asked + used.filter { prefix(it) in moved }).groupBy(::prefix) { it.substringAfter(':') }.mapValues { it.value.toSet() }
        val open = names.keys.toMutableSet()
        val places = open.mapNotNull { known[it] }.toSet()
        for (script in here.filter { it !in seen }.sortedBy { if (it in unread) 2 else if (it in places) 0 else 1 }) {
            if (open.isEmpty()) return
            nowUnread += script
            val failed = files.failed.size
            look(script, open, names)
            if (files.failed.size > failed) continue
            nowUnread -= script
            nowSeen += script
        }
    }

    /** Reads the sets among [open] that [script] registers, and takes them out of it. */
    private fun look(script: String, open: MutableSet<String>, names: Map<String, Set<String>>) {
        val found = files.read(script) { text -> IconSetText.read(text, open, open.flatMapTo(HashSet()) { names.getValue(it) }) } ?: return
        for (set in found.registers) {
            open -= set
            scripts[set] = script
            val mine = names.getValue(set)
            keep(set, mine, found)
            val parts = found.files.filterKeys { it in mine }.entries.groupBy({ it.value }, { it.key })
            for ((file, its) in parts) {
                val address = files.beside(script, file) ?: continue
                files.read(address) { text -> IconSetText.read(text, emptySet(), its.toSet()) }?.let { keep(set, mine, it) }
            }
        }
    }

    private fun keep(set: String, names: Set<String>, found: IconSetText.Found) {
        for ((name, icon) in found.icons) if (name in names) icons["$set:$name"] = icon
    }

    private fun prefix(name: String) = name.substringBefore(':')
}

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

/** Only ha-panel-calendar supplies a week toggle, a picker and a way straight to the web page. */
internal class CalendarPanelOptions(
    val all: List<String>,
    val excluded: Set<String>,
    var wide: Boolean,
    val modernOrder: Boolean,
    val name: (String) -> String,
    val colors: ((String) -> Int) -> Unit,
    val frontend: () -> Unit,
) {
    var initialView = if (wide) CalendarCardView.MONTH else CalendarCardView.LIST
    var anchor: Long? = null
}

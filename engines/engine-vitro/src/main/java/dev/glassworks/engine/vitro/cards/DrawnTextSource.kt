/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

/**
 * A view that draws text on its own canvas and reports each laid-out run ([EntityRowView.DrawnText]) for both parity
 * readers — device (`VitroDump`) and host (`ParityViews.drawnTexts`) — so the two share one source list and cannot
 * drift (#3441).
 */
internal interface DrawnTextSource {
    fun drawnTexts(): List<EntityRowView.DrawnText>
}

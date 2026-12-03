/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import dev.glassworks.engine.vitro.model.CardConfig

/** Builds one child card through `VitroView.buildCard`, visibility included. Containers get it from the view. */
typealias CardBuilder = (CardConfig) -> View

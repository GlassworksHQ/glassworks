/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

/** An entities card's picture header or footer (#861): a stub the failing tests compile against. */
class PictureHeaderFooterView(ctx: VitroCardContext, config: JSONObject) : View(ctx.context)

/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View

/**
 * A view of its own inside the More Info dialog, as HA's `show-child-view` opens one (`ha-more-info-dialog`'s
 * `_childViewStack`): a vacuum's clean-areas view. While it shows, the header's Close is HA's back chevron (`ha-icon-button-prev`) ("Back to
 * info"), its title is [title] over the entity's whole name, the History button goes, and [headerAction] (HA's
 * `viewHeaderTag`) takes its place. [content] fills the dialog's body with no padding of the sheet's (HA's child view
 * has none), [footer] is its sticky footer, [bind] hears the entity's state (and every redraw of the cards, as display
 * data arrives), and [release] runs when it goes. Back, Escape and the arrow go back to the
 * dialog ([MoreInfoHost.closeChild]), as does the child itself when it's done (HA's `close-child-view`).
 */
internal class MoreInfoChild(
    val title: String,
    val content: View,
    val footer: View? = null,
    val headerAction: View? = null,
    val bind: (dev.glassworks.engine.vitro.data.EntityState?) -> Unit = {},
    val release: () -> Unit = {},
    val rebuild: (() -> Unit)? = null,
)

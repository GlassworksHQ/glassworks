/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.view.View
import dev.glassworks.auth.PanelAccountCoordinator
import dev.glassworks.i18n.Catalog

private val T = Catalog("onboarding")

/**
 * Draws the "Give this panel its own account?" setup step through [SetupScene] (matching the
 * approved S1 and 480x480 mockups). Works at 480x480, large text, TalkBack, keyboard, and RTL.
 */
internal class PanelAccountScene(
    private val scenes: SetupScene,
    private val onCreate: () -> Unit,
    private val onRetryRevoke: () -> Unit,
    private val onDismiss: () -> Unit,
) {
    fun bind(state: PanelAccountCoordinator.UiState, waits: (String) -> View) {
        when (state) {
            is PanelAccountCoordinator.UiState.Offer -> {
                scenes.title(T("onboarding.account.title"))
                scenes.body(T("onboarding.account.body"))
                if (state.adminOnlyDashboard) {
                    val note = state.dashboardTitle?.takeIf { it.isNotBlank() }?.let {
                        T("onboarding.account.admin_dashboard_named", "name" to it)
                    } ?: T("onboarding.account.admin_dashboard")
                    scenes.line(note, bad = false)
                }
                scenes.go(T("onboarding.account.create"), onCreate)
                scenes.quiet(T("onboarding.account.use_mine"), onDismiss)
                scenes.more(
                    T("onboarding.account.more.title"),
                    listOf(
                        SetupMore.Item(T("onboarding.account.more.open.lead"), T("onboarding.account.more.open.body")),
                        SetupMore.Item(T("onboarding.account.more.work.lead"), T("onboarding.account.more.work.body")),
                        SetupMore.Item(T("onboarding.account.more.undo.lead"), T("onboarding.account.more.undo.body")),
                    ),
                )
            }
            PanelAccountCoordinator.UiState.Working -> {
                scenes.title(T("onboarding.account.working.title"))
                scenes.body(T("onboarding.account.working.body"))
                scenes.seeks()
                scenes.content(waits(T("onboarding.account.working.wait")))
            }
            is PanelAccountCoordinator.UiState.Done -> {
                scenes.title(T("onboarding.account.done.title"))
                scenes.body(T("onboarding.account.done.body", "name" to state.displayName))
                scenes.go(T("onboarding.continue"), onDismiss)
            }
            PanelAccountCoordinator.UiState.FailedClean -> {
                scenes.title(T("onboarding.account.failed.title"))
                scenes.body(T("onboarding.account.failed.body"))
                scenes.go(T("onboarding.again"), onCreate)
                scenes.quiet(T("onboarding.account.use_mine"), onDismiss)
            }
            is PanelAccountCoordinator.UiState.FailedLeftover -> {
                scenes.title(T("onboarding.account.failed.title"))
                scenes.body(
                    if (state.maybeOtherPanel) T("onboarding.account.failed.leftover_uncertain", "name" to state.displayName)
                    else T("onboarding.account.failed.leftover", "name" to state.displayName),
                )
                scenes.go(T("onboarding.again"), onCreate)
                scenes.quiet(T("onboarding.account.use_mine"), onDismiss)
            }
            is PanelAccountCoordinator.UiState.SupersededLeftover -> {
                scenes.title(T("onboarding.account.failed.title"))
                scenes.body(
                    if (state.maybeOtherPanel) T("onboarding.account.failed.superseded_leftover_uncertain", "name" to state.displayName)
                    else T("onboarding.account.failed.superseded_leftover", "name" to state.displayName),
                )
                scenes.go(T("onboarding.continue"), onDismiss)
            }
            is PanelAccountCoordinator.UiState.RevokeUnconfirmed -> {
                scenes.title(T("onboarding.account.not_ended.title"))
                scenes.body(
                    if (state.switchConfirmed) T("onboarding.account.not_ended.body")
                    else T("onboarding.account.not_ended.uncertain"),
                )
                if (state.busy) {
                    scenes.seeks()
                } else {
                    scenes.go(T("onboarding.again"), onRetryRevoke)
                    scenes.quiet(T("onboarding.continue"), onDismiss)
                }
            }
            PanelAccountCoordinator.UiState.Idle -> {
                scenes.title(T("onboarding.account.title"))
                scenes.body(T("onboarding.account.body"))
                scenes.go(T("onboarding.continue"), onDismiss)
            }
        }
    }
}

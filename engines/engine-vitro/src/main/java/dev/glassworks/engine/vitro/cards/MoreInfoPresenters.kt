/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

/**
 * Every [MoreInfoPresenter], one line each: which domains the More Info sheet draws, how, and with which padding and
 * History button. A domain with no presenter gets HA's default dialog ([fallback]). A plain list of objects, as
 * [CardSpecs], and the one place these facts live: [MoreInfoRoute] and [MoreInfoSheet] both read it.
 */
internal object MoreInfoPresenters {
    private val ALL: List<MoreInfoPresenter> = listOf(
        MoreInfoSheet.Presenters.LIGHT,
        MoreInfoSheet.Presenters.TOGGLE,
        MoreInfoSheet.Presenters.SIREN,
        MoreInfoSheet.Presenters.HA_DIALOG_TOGGLE,
        MoreInfoSheet.Presenters.FAN,
        MoreInfoSheet.Presenters.CAMERA,
        MoreInfoSheet.Presenters.CLIMATE,
        MoreInfoCoverPresenter,
        MoreInfoTimerPresenter,
        MoreInfoAutomationPresenter,
        MoreInfoWeatherPresenter,
        MoreInfoSheet.Presenters.LOCK,
        MoreInfoSheet.Presenters.MEDIA_PLAYER,
        MoreInfoSheet.Presenters.ALARM,
        MoreInfoSheet.Presenters.ACTION,
        MoreInfoSheet.Presenters.SCENE,
        MoreInfoSheet.Presenters.STATE_ROW,
        MoreInfoVacuumPresenter,
        MoreInfoUpdatePresenter,
    )

    private val byDomain: Map<String, MoreInfoPresenter> = HashMap<String, MoreInfoPresenter>().also { m ->
        for (p in ALL) for (d in p.domains) check(m.put(d, p) == null) { "two MoreInfoPresenters for $d" }
    }

    /** [domain]'s presenter, or null when the sheet draws HA's default dialog for it. */
    operator fun get(domain: String): MoreInfoPresenter? = byDomain[domain]

    /** What the sheet draws for [domain]: its presenter, else HA's default dialog. */
    fun forDomain(domain: String): MoreInfoPresenter = byDomain[domain] ?: fallback

    /** HA's default dialog: the state row, the history and the Activity section, without a History button. */
    val fallback: MoreInfoPresenter get() = MoreInfoSheet.Presenters.DEFAULT

    val all: List<MoreInfoPresenter> get() = ALL

    /** Every domain with a presenter. */
    val domains: Set<String> get() = byDomain.keys
}

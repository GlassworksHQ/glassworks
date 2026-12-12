/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.PluralRules
import org.json.JSONObject

internal val manageText = Catalog("manage")

/**
 * All panels is the only scripted page. The catalog resolves fallback here and leaves arguments
 * the browser alone knows as {name} etc. Send a whole sentence for each integer plural category.
 */
internal fun panelWords(): JSONObject {
    val language = manageText.language()
    val samples = (0L..200L).associateBy { PluralRules.select(language, it) }
    fun forms(render: (Long) -> String) = JSONObject().apply {
        for ((category, n) in samples) put(category, render(n))
    }
    return JSONObject().apply {
        put("onOff", manageText("manage.panels.onOff"))
        put("missing", manageText("manage.panels.missing"))
        put("down", manageText("manage.panels.down"))
        put("stranger", manageText("manage.panels.stranger"))
        put("remote", manageText("manage.panels.remote"))
        put("unchecked", manageText("manage.panels.unchecked"))
        put("checking", manageText("manage.panels.checking"))
        put("timeout", manageText("manage.panels.timeout"))
        put("unavailable", manageText("manage.panels.unavailable"))
        put("noResponse", manageText("manage.panels.noResponse"))
        put("denied", manageText("manage.panels.denied"))
        put("panelUnavailable", manageText("manage.panels.panelUnavailable"))
        put("ended", manageText("manage.panels.ended"))
        put("stale", manageText("manage.panels.stale"))
        put("reloadPage", manageText("manage.panels.reloadPage"))
        put("haUnavailable", manageText("manage.panels.haUnavailable"))
        put("failure", manageText("manage.panels.failure"))
        put("canceled", manageText("manage.panels.canceled"))
        put("expired", manageText("manage.panels.expired"))
        put("heading", manageText("manage.panels.heading"))
        put("signingOut", manageText("manage.panels.signingOut"))
        put("signOutBusy", manageText("manage.panels.signOutBusy"))
        put("retry", manageText("manage.panels.retry"))
        put("addressChanged", manageText("manage.panels.addressChanged"))
        put("startOver", manageText("manage.panels.startOver"))
        put("outdated", manageText("manage.panels.outdated"))
        put("reload", manageText("manage.panels.reload"))
        put("manageEnded", manageText("manage.panels.manageEnded"))
        put("signIn", manageText("manage.panels.signIn"))
        put("unconfirmed", manageText("manage.panels.unconfirmed"))
        put("haTimeout", manageText("manage.panels.haTimeout"))
        put("haOffline", manageText("manage.panels.haOffline"))
        put("asking", manageText("manage.panels.asking"))
        put("online", manageText("manage.panels.online"))
        put("offline", manageText("manage.panels.offline"))
        put("refused", manageText("manage.panels.refused"))
        put("busy", manageText("manage.panels.busy"))
        put("noAnswer", manageText("manage.panels.noAnswer"))
        put("notPanel", manageText("manage.panels.notPanel"))
        put("notLocal", manageText("manage.panels.notLocal"))
        put("noArea", manageText("manage.panels.noArea"))
        put("self", manageText("manage.panels.self"))
        put("manage", manageText("manage.panels.manage"))
        put("signOut", manageText("manage.panels.signOut"))
        put("empty", manageText("manage.panels.empty"))
        put("copy", manageText("manage.panels.copy"))
        put("skip", manageText("manage.panels.skip"))
        put("own", manageText("manage.panels.own"))
        put("copied", manageText("manage.panels.copied"))
        put("pending", manageText("manage.panels.pending"))
        put("asks", manageText("manage.panels.asks"))
        put("nothing", manageText("manage.panels.nothing"))
        put("confirm", manageText("manage.panels.confirm"))
        put("copyHint", manageText("manage.panels.copyHint"))
        put("from", manageText("manage.panels.from"))
        put("to", manageText("manage.panels.to"))
        put("unreachable", manageText("manage.panels.unreachable"))
        put("continue", manageText("manage.panels.continue"))
        put("prompt", manageText("manage.panels.prompt"))
        put("finding", manageText("manage.panels.finding"))
        put("requesting", manageText("manage.panels.requesting"))
        put("refusal", manageText("manage.panels.refusal"))
        put("refusalReason", manageText("manage.panels.refusalReason"))
        put("unknown", manageText("manage.panels.unknown"))
        put("requestFailed", manageText("manage.panels.requestFailed"))
        put("notTaken", manageText("manage.panels.notTaken"))
        put("refusedStatus", manageText("manage.panels.refusedStatus"))
        put("untrusted", manageText("manage.panels.untrusted"))
        put("writeTimeout", manageText("manage.panels.writeTimeout"))
        put("cantReach", manageText("manage.panels.cantReach"))
        put("stopped", manageText("manage.panels.stopped"))
        put("user", manageText("manage.panels.user"))
        put("unsupported", manageText("manage.panels.unsupported"))
        put("cant", manageText("manage.panels.cant"))
        put("restart", manageText("manage.panels.restart"))
        put("copyTo", manageText("manage.panels.copyTo"))
        put("questions", manageText("manage.panels.questions"))
        put("noMore", manageText("manage.panels.noMore"))
        put("notAdmin", manageText("manage.panels.notAdmin"))
        put("same", forms { n -> manageText("manage.panels.same", "n" to n) })
        put("summary", forms { n -> manageText("manage.panels.summary", "n" to n) })
    }
}

internal fun String.inPanelLanguage() =
    replaceFirst("<html lang=\"en\">", """<html lang="${manageText.language()}">""")

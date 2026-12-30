/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import dev.glassworks.auth.SignInServer.Response
import dev.glassworks.i18n.Catalog
import dev.glassworks.web.PageShell
import dev.glassworks.web.PageShell.Look
import dev.glassworks.web.PageShell.esc

/** The clean page after OAuth. Only the two buttons can send a POST. Refreshes are always reads. */
internal object PanelPage {
    enum class State { CHECKING, OFFER, WORKING, DONE, MANUAL, UNCONFIRMED, LATER, DIFFERENT, SIGNED_IN }
    private val T = Catalog("auth")
    private const val PATH = PanelApproval.PATH
    private val headers = PageShell.securityHeaders() + mapOf(
        "Content-Type" to "text/html; charset=utf-8", "Cache-Control" to "no-store",
    )

    fun start(cookie: String) = Response(200, headers + mapOf("Set-Cookie" to cookie, "Referrer-Policy" to "no-referrer"),
        PageShell.document(PageShell.PRODUCT_NAME, "", """<meta http-equiv="refresh" content="0;url=$PATH">""").toByteArray())

    fun redirect() = Response(303, headers + ("Location" to PATH), ByteArray(0))
    fun closed() = Response(403, headers, draw(State.MANUAL, base = "").body)

    fun draw(state: State, base: String, name: String = "", home: String = "", nonce: String = "", entry: String? = null): Response {
        val (heading, body) = when (state) {
            State.SIGNED_IN -> return SignInServer.signedInPage(base)
            State.CHECKING -> T("auth.page.done.title") to T("auth.add.checking")
            State.OFFER -> T("auth.add.title") to T("auth.add.body", "panel" to name, "home" to home)
            State.WORKING -> T("auth.add.working") to T("auth.add.wait")
            State.DONE -> T("auth.add.done") to T("auth.add.success", "panel" to name, "home" to home)
            State.LATER -> T("auth.page.done.title") to T("auth.add.later.body")
            State.MANUAL -> T("auth.add.manual") to T("auth.add.steps")
            State.UNCONFIRMED -> T("auth.add.unconfirmed") to T("auth.add.steps")
            State.DIFFERENT -> T("auth.add.different") to T("auth.add.remove", "entry" to entry.orEmpty())
        }
        val look = when (state) {
            State.DIFFERENT, State.UNCONFIRMED -> Look.PROBLEM
            State.DONE, State.LATER -> Look.DONE
            else -> Look.START
        }
        val form = if (state != State.OFFER) "" else """
            <form method="post" action="$PATH" autocomplete="off">
              <input type="hidden" name="nonce" value="${esc(nonce)}">
              <button class="btn" type="submit" name="action" value="add">${esc(T("auth.add.yes"))}</button>
              <button class="btn secondary" type="submit" name="action" value="later">${esc(T("auth.add.later"))}</button>
            </form>"""
        val reload = state == State.WORKING || state == State.CHECKING
        val html = PageShell.qrPage(PageShell.PRODUCT_NAME, heading, esc(body), look, button = form,
            extraCss = """form{display:grid;grid-auto-rows:1fr;gap:12px}button.btn{width:100%;min-height:54px;font-weight:600}
            button.secondary{background:var(--glass);color:var(--fg);border:1px solid var(--edge)}
            .copy{overflow-wrap:anywhere}""")
        return Response(200, if (reload) headers + ("Refresh" to "1; url=$PATH") else headers, html.toByteArray())
    }
}

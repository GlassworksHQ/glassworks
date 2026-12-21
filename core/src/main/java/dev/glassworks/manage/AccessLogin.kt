/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.i18n.Catalog
import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.PageShell
import dev.glassworks.web.PageShell.esc
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal val accessText = Catalog("access")

/**
 * The Manage page's sign-in with the panel's access code ([AccessCode]), in front of [ManageServer]: a browser
 * without a session gets this page for every address, and a right code gives it a Manage session ([SessionStore]) as
 * a code from the panel's screen did. Everything else, and every browser that is signed in, goes to [server].
 * The page has no scripts. The host is checked as [ManageServer] checks it (DNS rebinding), and a POST must come
 * from this page.
 */
class AccessLogin(
    private val access: AccessCode,
    private val sessions: SessionStore,
    private val server: ManageServer,
    private val haBase: () -> String?,
    private val ownHosts: () -> Set<String>,
    private val packageName: String,
    private val event: (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** The answer for [req], or null when [server] should answer it. */
    fun handle(req: HttpRequest): HttpResponse? {
        if (!hostAllowed(req.headers["host"])) return null
        if (req.path == "/favicon.ico" || server.signedIn(req)) return null
        return when (req.method) {
            "POST" -> if (req.path == CODE_PATH) submit(req) else null
            "GET", "HEAD" -> page(ManageServer.safeNext(req.path), null, 200)
            else -> null
        }
    }

    private fun submit(req: HttpRequest): HttpResponse {
        if (!ManageServer.sameOrigin(req.headers)) return HttpResponse.text(403, manageText("manage.error.form"))
        val next = ManageServer.safeNext(req.form["next"])
        val remember = req.form["remember"] == "1"
        return when (val c = access.check(req.form["code"].orEmpty())) {
            AccessCode.Check.Ok -> {
                val browser = SessionStore.browserName(req.headers["user-agent"])
                val (token, s) = sessions.create(null, SignedInWith.PANEL_CODE, browser, remember, haBase())
                event("A browser signed in with the access code (${s.browser})")
                HttpResponse.seeOther(next, mapOf("Set-Cookie" to sessionCookie(token, remember)))
            }
            is AccessCode.Check.Wrong -> {
                event("Wrong access code typed to sign in")
                page(next, accessText("access.wrong", "count" to c.triesLeft), 401)
            }
            is AccessCode.Check.Locked -> {
                event("Access code entry is locked after too many wrong codes")
                val wait = ((c.untilMs - clock()) / 1000).coerceAtLeast(1)
                page(next, accessText("access.locked", "time" to hhmm(c.untilMs)), 429, mapOf("Retry-After" to wait.toString()))
            }
        }
    }

    private fun page(next: String, problem: String?, status: Int, extra: Map<String, String> = emptyMap()): HttpResponse {
        val command = "adb shell am start -n $packageName/dev.glassworks.manage.CodeActivity"
        val error = if (problem != null) """<p class="err" role="alert">${esc(problem)}</p>""" else ""
        val body = """<div class="wrap"><main class="card">
<div class="hd">${PageShell.mark(PageShell.Look.START, "lg")}<div><h1>${esc(accessText("access.title"))}</h1><p class="sub">${esc(accessText("access.subtitle"))}</p></div></div>
<form method="post" action="$CODE_PATH">
<input type="hidden" name="next" value="${esc(next)}">
$error
<label for="code">${esc(accessText("access.label"))}</label>
<input class="code" id="code" name="code" type="text" inputmode="numeric" autocomplete="one-time-code" pattern="[0-9 ]{6,7}" maxlength="7" required autofocus>
<div class="rem"><input id="rem" type="checkbox" name="remember" value="1" checked><label for="rem">${esc(accessText("access.remember"))}</label></div>
<button type="submit">${esc(accessText("access.signIn"))}</button>
<p class="hint">${esc(accessText("access.hint", "command" to command))}</p>
</form></main></div>"""
        val document = PageShell.document(server.name(), CSS, body).inPanelLanguage()
        return server.html(status, document, extra = extra)
    }

    private fun hostAllowed(header: String?): Boolean {
        val raw = header?.trim()?.lowercase() ?: return false
        val host = if (raw.startsWith("[")) raw.substringAfter('[').substringBefore(']') else raw.substringBefore(':')
        return host in ownHosts()
    }

    private fun hhmm(ms: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

    /** The same cookie [ManageServer] sets for a code sign-in. */
    private fun sessionCookie(token: String, remember: Boolean) =
        "${ManageServer.SESSION}=$token; Path=/; HttpOnly; SameSite=Strict" + if (remember) "; Max-Age=${30L * 24 * 3600}" else ""

    companion object {
        const val CODE_PATH = "/manage/code"

        private const val CSS = """
:root{color-scheme:light dark;--bg:#0a0b0f;--fg:#f4f4f5;--mu:#a1a1aa;--card:#14151a;--line:#26272e;--acc:#3b82f6;--bad:#f87171}
@media (prefers-color-scheme: light){:root{--bg:#f6f7f9;--fg:#15161a;--mu:#5b5e68;--card:#fff;--line:#e2e4ea;--bad:#c62828}}
body{margin:0;background:var(--bg);color:var(--fg);font:16px/1.5 system-ui,sans-serif}
.wrap{min-height:100vh;display:flex;align-items:center;justify-content:center;padding:24px;box-sizing:border-box}
.card{width:100%;max-width:420px;background:var(--card);border:1px solid var(--line);border-radius:18px;padding:28px}
.hd{display:flex;gap:14px;align-items:center;margin-bottom:22px}
.hd svg{width:44px;height:44px;flex:none}
h1{font-size:20px;margin:0}
.sub{margin:2px 0 0;color:var(--mu);font-size:14px}
label{display:block;font-size:14px;color:var(--mu);margin-bottom:6px}
input.code{width:100%;box-sizing:border-box;font:600 28px/1.2 ui-monospace,monospace;letter-spacing:.3em;text-align:center;padding:12px;border-radius:12px;border:1px solid var(--line);background:transparent;color:var(--fg)}
input.code:focus{outline:2px solid var(--acc);outline-offset:1px}
.rem{display:flex;gap:8px;align-items:center;margin:14px 0;color:var(--mu);font-size:14px}
.rem label{margin:0}
button{width:100%;padding:12px;border:0;border-radius:12px;background:var(--acc);color:#fff;font:600 16px system-ui,sans-serif;cursor:pointer}
.err{color:var(--bad);font-size:14px;margin:0 0 12px}
.hint{color:var(--mu);font-size:13px;margin:16px 0 0;word-break:break-word}
"""
    }
}

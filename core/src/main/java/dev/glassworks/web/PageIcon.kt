/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.web

/**
 * The browser tab's icon on every page the panel serves (Manage, `/setup`, the QR-code pages): glassworks.dev's favicon,
 * which follows the browser's light or dark theme, a small ICO for browsers that take no SVG, and the picture for a page
 * put on a home screen. One set in the app's assets (`manage/`, made by `tools/branding/page-icons.mjs`), which whichever
 * server answers the port reads. It says nothing about the panel, so it needs no session and sets no cookie.
 */
object PageIcon {
    /** For a page's `<head>`. Its `img-src` must allow `'self'`: browsers hold an icon to it. */
    val HEAD: String by lazy { PageIcon::class.java.getResource("/dev/glassworks/web/icons.html")!!.readText().trim() }

    private val TYPES = mapOf("/favicon.svg" to "image/svg+xml", "/favicon.ico" to "image/x-icon", "/apple-touch-icon.png" to "image/png")

    /** The icon at [path], from [files] by name; null when [path] is no icon of the pages. */
    fun answer(method: String, path: String, files: (String) -> ByteArray?): HttpResponse? {
        val type = TYPES[path] ?: return null
        if (method != "GET" && method != "HEAD") return HttpResponse.text(405, "")
        val bytes = files(path.removePrefix("/")) ?: return HttpResponse.text(404, "")
        // The SVG is a document when opened by itself: it may use its own style and nothing else.
        return HttpResponse(200, PageShell.securityHeaders("'none'") + mapOf("Content-Type" to type, "Cache-Control" to "public,max-age=86400"), bytes)
    }
}

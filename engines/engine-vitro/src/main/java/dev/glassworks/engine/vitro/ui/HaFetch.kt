/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import java.net.HttpURLConnection
import java.net.URL

/**
 * The image loader's `GET`s ([VitroCardContext]'s pictures, SVG icons and REST answers) to Home Assistant at [haBase]
 * and the hosts its pictures name. Redirects are followed here rather than in the platform's HTTP stack, so each hop
 * decides its own credentials: the panel's token ([accessToken]) goes only to HA's own origin ([token]), never to a
 * host, port or scheme a redirect leads to (#1826: whether the platform's own following forwards an `Authorization`
 * header to another host is its implementation's choice). Once a chain has left HA's origin it carries the token no more,
 * even on a hop back to HA (#1846): the browser sends an `img` no bearer token at all, so a third-party host shouldn't be
 * able to make the panel send a signed-in request to HA by redirecting there.
 */
internal class HaFetch(private val haBase: () -> String, private val accessToken: () -> String?) {
    /** The panel's token for [url] on Home Assistant's own origin (scheme, host and effective port); none elsewhere. */
    fun token(url: String): String? {
        if (!VitroCardContext.sameOrigin(url, haBase())) return null
        return accessToken()?.takeIf { it.isNotEmpty() }
    }

    /**
     * `GET`s [url] ([configure] sets its headers), with the token when [withToken] on each hop while every hop so far,
     * this one included, is on HA's origin. Up to
     * [MAX_REDIRECTS] redirects, http(s) only, as the browser follows them (across schemes too). The connection whose
     * response isn't a redirect, its code read; null when the chain ends nowhere (too many hops, another scheme, no
     * `Location`).
     */
    fun open(url: String, withToken: Boolean, configure: HttpURLConnection.() -> Unit = {}): HttpURLConnection? {
        var target = URL(url)
        // Every hop so far on HA's origin: the token's, until the chain leaves it.
        var stillOnHa = withToken
        repeat(MAX_REDIRECTS + 1) {
            if (target.protocol != "http" && target.protocol != "https") return null
            val conn = (target.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 5_000
                readTimeout = 8_000
                configure()
                stillOnHa = stillOnHa && VitroCardContext.sameOrigin(target.toString(), haBase())
                if (stillOnHa) token(target.toString())?.let { setRequestProperty("Authorization", "Bearer $it") }
            }
            // The caller's to close once it's the answer; this hop's, here, if it's a redirect or reading it failed.
            var answer = false
            val location = try {
                if (conn.responseCode !in REDIRECT_CODES) {
                    answer = true
                    return conn
                }
                conn.getHeaderField("Location")
            } finally {
                if (!answer) conn.disconnect()
            }
            // Relative to the hop that sent it, as the browser resolves it.
            target = URL(target, location ?: return null)
        }
        return null
    }

    private companion object {
        /** The redirects [open] follows, and how many in a row (the browser's limit is 20; a picture's needs few). */
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        const val MAX_REDIRECTS = 5
    }
}

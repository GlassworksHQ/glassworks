/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.gecko.GeckoEngine
import dev.glassworks.engine.vitro.VitroEngine
import dev.glassworks.engine.vitro.data.HaToken
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * End-to-end emulator verification for #4793:
 * 1. Fake HA starts in `STARTING` with `/` lacking the custom card and `card-mod` (and `lovelace/resources` = `[]`),
 *    then transitions to `RUNNING` on the same connection (`core_config_updated` + `component_loaded`) with
 *    `slow-hang.js` (30 s hang), `missing-404.js` (404), `hello-extra-card.js?v=1`, and delayed `card-mod.js?v=1`.
 * 2. `hello-extra-card` renders a nested `<ha-card>` with `card_mod` BEFORE delayed `card-mod.js` arrives (past
 *    `CARD_MOD_WAIT_MS`), verifying both late HA-startup recovery and late nested `card_mod` styling on real GeckoView.
 *
 * Optional `am instrument` arguments:
 * - `extraModulesShot`: filename under the app's external files directory to save a PNG screenshot.
 * - `extraModulesExpectMissing`: `"true"` for capturing the pre-fix baseline where the card never loads.
 */
class ExtraModulesDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private class Host(private val origin: String) : PageHost {
        @Volatile var painted = false
        override fun onPageStart(url: String) {}
        override fun onPageStop(success: Boolean) {}
        override fun onFirstPaint() { painted = true }
        override fun onLocationChange(url: String?) {}
        override fun redirect(url: String): String? = null
        override fun onContentGone(killed: Boolean) { Log.w(TAG, "content gone killed=$killed") }
        override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) = answer(false)
        override fun trusts(url: String): Boolean = url.startsWith(origin)
        override fun onConnect(port: PagePort) {}
        override fun onPortMessage(port: PagePort, message: JSONObject) {}
    }

    @Test
    fun extraModuleCardAndLateNestedCardModRenderAfterHaStartup() {
        val args = InstrumentationRegistry.getArguments()
        val shotName = args.getString("extraModulesShot")
        val expectMissing = args.getString("extraModulesExpectMissing") == "true"

        val fake = FakeExtraModuleHa()
        fake.start()
        val origin = "http://127.0.0.1:${fake.port}"
        val url = "$origin/lovelace/0"
        val settings = EngineSettings(secureHosts = listOf("127.0.0.1"), zoom = 0f, remoteDebugging = false, dashboard = url)
        var vitroRef: VitroEngine? = null
        val gecko = GeckoEngine(
            settings = { c -> vitroRef?.let { settings.copy(localOrigin = it.islandOrigin(c)) } ?: settings },
            extension = GeckoEngine.Extension("resource://android/assets/parity-extension/", "device-parity@glassworks.dev", nativeApp = "glassworks-parity"),
            logTag = TAG,
            generatedBy = TAG,
        )
        val vitro = VitroEngine(
            fallback = gecko,
            settings = { settings },
            enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok("device-parity")) },
            testDashboard = { null },
            logTag = "$TAG.Vitro",
        ).also { vitroRef = it }

        val host = Host(origin)
        val activity = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as ParityActivity
        var page: Page? = null
        try {
            instrumentation.runOnMainSync {
                activity.nightMode(false)
                page = vitro.open(activity, host, Color.WHITE).also {
                    activity.root.addView(it.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                    it.load(url)
                }
            }
            // Wait for initial STARTING connect, then finish HA startup on the same connection so the modules appear late.
            waitUntil(15_000) { host.painted && fake.wsSubscribed.get() }
            SystemClock.sleep(1_500)
            fake.finishStartup()

            if (expectMissing) {
                SystemClock.sleep(10_000)
                val shot = instrumentation.uiAutomation.takeScreenshot()
                try {
                    val green = countColorPixels(shot, 46, 125, 50)
                    val blue = countColorPixels(shot, 21, 101, 192)
                    Log.i(TAG, "baseline: cardJs=${fake.cardRequested.get()} greenPx=$green bluePx=$blue")
                    saveShot(shot, shotName)
                    assertFalse("baseline should not fetch hello-extra-card.js", fake.cardRequested.get())
                    assertEquals("baseline should not paint custom card badge", 0, green)
                    assertEquals("baseline should not paint nested card-mod box", 0, blue)
                } finally {
                    shot.recycle()
                }
            } else {
                val startedAt = SystemClock.elapsedRealtime()
                val rendered = fake.renderedValues.poll(22, TimeUnit.SECONDS)
                val elapsedMs = SystemClock.elapsedRealtime() - startedAt
                assertEquals("hello-extra-card did not render live state after HA reached RUNNING", "21.5 °C", rendered)
                assertTrue("card waited for 30 s slow-hang.js ($elapsedMs ms)", elapsedMs < 25_000)

                // Wait for both the card's #2e7d32 badge AND late card-mod's #1565c0 style on the nested ha-card.
                val deadline = SystemClock.elapsedRealtime() + 10_000
                var green = 0
                var blue = 0
                var captured: Bitmap? = null
                while (SystemClock.elapsedRealtime() < deadline) {
                    captured?.recycle()
                    val shot = instrumentation.uiAutomation.takeScreenshot()
                    green = countColorPixels(shot, 46, 125, 50)
                    blue = countColorPixels(shot, 21, 101, 192)
                    captured = shot
                    if (green >= 100 && blue >= 100) break
                    SystemClock.sleep(200)
                }
                try {
                    Log.i(TAG, "after: rendered=$rendered in ${elapsedMs}ms slowReq=${fake.slowRequested.get()} missingReq=${fake.missingRequested.get()} cardReq=${fake.cardRequested.get()} cardModReq=${fake.cardModRequested.get()} es5Req=${fake.es5Requested.get()} greenPx=$green bluePx=$blue")
                    if (captured != null) saveShot(captured, shotName)
                    assertTrue("custom card badge pixels did not paint (greenPx=$green)", green >= 100)
                    assertTrue("late nested card-mod ha-card style did not paint (bluePx=$blue)", blue >= 100)
                    assertTrue("hello-extra-card.js should be fetched", fake.cardRequested.get())
                    assertTrue("card-mod.js should be fetched", fake.cardModRequested.get())
                    assertFalse("ES5 fallback should not be fetched", fake.es5Requested.get())
                } finally {
                    captured?.recycle()
                }
            }
        } finally {
            instrumentation.runOnMainSync {
                activity.root.removeAllViews()
                page?.close()
                activity.finish()
            }
            fake.stop()
        }
    }

    private fun waitUntil(timeoutMs: Long, predicate: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < until) {
            if (predicate()) return
            SystemClock.sleep(100)
        }
    }

    private fun countColorPixels(bitmap: Bitmap, tr: Int, tg: Int, tb: Int): Int {
        var count = 0
        val w = bitmap.width
        val h = bitmap.height
        val row = IntArray(w)
        for (y in 0 until h step 2) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w step 2) {
                val c = row[x]
                if (kotlin.math.abs(Color.red(c) - tr) <= 14 &&
                    kotlin.math.abs(Color.green(c) - tg) <= 14 &&
                    kotlin.math.abs(Color.blue(c) - tb) <= 14
                ) {
                    count++
                }
            }
        }
        return count
    }

    private fun saveShot(bitmap: Bitmap, name: String?) {
        if (name.isNullOrBlank()) return
        val dir = instrumentation.targetContext.getExternalFilesDir(null) ?: instrumentation.targetContext.filesDir
        dir.mkdirs()
        val file = File(dir, name)
        FileOutputStream(file).use { out -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, out) }
        Log.i(TAG, "saved screenshot: ${file.absolutePath} (${file.length()} bytes)")
    }

    private class FakeExtraModuleHa {
        private val pool = Executors.newCachedThreadPool()
        private val stopped = AtomicBoolean(false)
        private val running = AtomicBoolean(false)
        private lateinit var server: ServerSocket
        private val eventListeners = CopyOnWriteArrayList<Pair<String, (JSONObject) -> Unit>>()
        val port: Int get() = server.localPort
        val wsSubscribed = AtomicBoolean(false)
        val slowRequested = AtomicBoolean(false)
        val missingRequested = AtomicBoolean(false)
        val cardRequested = AtomicBoolean(false)
        val cardModRequested = AtomicBoolean(false)
        val es5Requested = AtomicBoolean(false)
        val renderedValues = LinkedBlockingQueue<String>()

        fun start() {
            server = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
            pool.execute {
                while (!stopped.get()) {
                    val sock = try { server.accept() } catch (_: Exception) { break }
                    pool.execute { handle(sock) }
                }
            }
        }

        fun finishStartup() {
            running.set(true)
            for ((eventType, emit) in eventListeners) {
                if (eventType == "core_config_updated") runCatching { emit(JSONObject()) }
                if (eventType == "component_loaded") runCatching { emit(JSONObject().put("component", "acme_card")) }
            }
        }

        fun stop() {
            stopped.set(true)
            runCatching { server.close() }
            pool.shutdownNow()
        }

        private fun handle(sock: Socket) {
            sock.use { s ->
                s.soTimeout = 35_000
                val input = BufferedInputStream(s.getInputStream())
                val out = s.getOutputStream()
                val reqLine = readLine(input) ?: return
                val parts = reqLine.split(' ')
                if (parts.size < 2) return
                val path = parts[1].substringBefore('?')
                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: return
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
                }
                if (path == "/api/websocket" && headers["upgrade"]?.equals("websocket", ignoreCase = true) == true) {
                    val key = headers["sec-websocket-key"].orEmpty()
                    val digest = MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray())
                    val accept = Base64.encodeToString(digest, Base64.NO_WRAP)
                    val upgrade = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n"
                    out.write(upgrade.toByteArray(Charsets.US_ASCII))
                    out.flush()
                    handleWs(DataInputStream(input), out)
                    return
                }
                when {
                    path == "/" || path == "/lovelace" || path == "/lovelace/0" ->
                        sendHttp(out, 200, "text/html; charset=utf-8", if (running.get()) INDEX_RUNNING_HTML else INDEX_STARTING_HTML)
                    path == "/acme_card/slow-hang.js" -> {
                        slowRequested.set(true)
                        val until = SystemClock.elapsedRealtime() + 30_000
                        while (!stopped.get() && SystemClock.elapsedRealtime() < until) SystemClock.sleep(100)
                        if (!stopped.get()) sendHttp(out, 200, "application/javascript; charset=utf-8", "// slow module\n")
                    }
                    path == "/acme_card/missing-404.js" -> {
                        missingRequested.set(true)
                        sendHttp(out, 404, "text/plain; charset=utf-8", "not found")
                    }
                    path == "/acme_card/hello-extra-card.js" -> {
                        cardRequested.set(true)
                        sendHttp(out, 200, "application/javascript; charset=utf-8", CARD_JS)
                    }
                    path == "/hacsfiles/lovelace-card-mod/card-mod.js" -> {
                        cardModRequested.set(true)
                        // Deliberately arrive after CARD_MOD_WAIT_MS (1000 ms) to prove late nested ha-card styling works.
                        val until = SystemClock.elapsedRealtime() + 1_300
                        while (!stopped.get() && SystemClock.elapsedRealtime() < until) SystemClock.sleep(50)
                        if (!stopped.get()) sendHttp(out, 200, "application/javascript; charset=utf-8", CARD_MOD_JS)
                    }
                    path == "/acme_card/hello-extra-card-es5.js" -> {
                        es5Requested.set(true)
                        sendHttp(out, 200, "application/javascript; charset=utf-8", "// es5\n")
                    }
                    path == "/frontend_latest/app.f3f3475f96e7d7cd.js" ->
                        sendHttp(out, 200, "application/javascript; charset=utf-8", APP_JS)
                    path.startsWith("/static/translations/") ->
                        sendHttp(out, 200, "application/json; charset=utf-8", "{}")
                    else -> sendHttp(out, 404, "text/plain; charset=utf-8", "not found")
                }
            }
        }

        private fun readLine(input: BufferedInputStream): String? {
            val buf = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b == -1) return if (buf.size() == 0) null else buf.toString("UTF-8")
                if (b == '\n'.code) {
                    val bytes = buf.toByteArray()
                    val len = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
                    return String(bytes, 0, len, Charsets.UTF_8)
                }
                buf.write(b)
            }
        }

        private fun sendHttp(out: OutputStream, code: Int, contentType: String, body: String) {
            val bytes = body.toByteArray(Charsets.UTF_8)
            val status = if (code == 200) "OK" else "Not Found"
            val hdr = "HTTP/1.1 $code $status\r\nContent-Type: $contentType\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
            out.write(hdr.toByteArray(Charsets.US_ASCII))
            out.write(bytes)
            out.flush()
        }

        private fun wsSend(out: OutputStream, obj: JSONObject) {
            val data = obj.toString().toByteArray(Charsets.UTF_8)
            val hdr = ByteArrayOutputStream()
            hdr.write(0x81)
            when {
                data.size < 126 -> hdr.write(data.size)
                data.size < 65536 -> {
                    hdr.write(126)
                    hdr.write((data.size ushr 8) and 0xFF)
                    hdr.write(data.size and 0xFF)
                }
                else -> {
                    hdr.write(127)
                    val len = data.size.toLong()
                    for (shift in 56 downTo 0 step 8) hdr.write(((len ushr shift) and 0xFF).toInt())
                }
            }
            synchronized(out) {
                out.write(hdr.toByteArray())
                out.write(data)
                out.flush()
            }
        }

        private fun wsRecv(input: DataInputStream, out: OutputStream): String? {
            val b1 = input.read()
            if (b1 == -1) return null
            val b2 = input.read()
            if (b2 == -1) return null
            val op = b1 and 0x0F
            val masked = (b2 and 0x80) != 0
            var len = (b2 and 0x7F).toLong()
            if (len == 126L) len = input.readUnsignedShort().toLong()
            else if (len == 127L) len = input.readLong()
            val mask = if (masked) ByteArray(4).also { input.readFully(it) } else null
            val payload = ByteArray(len.toInt())
            input.readFully(payload)
            if (mask != null) for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
            if (op == 8) return null
            if (op == 9) {
                synchronized(out) { out.write(byteArrayOf(0x8A.toByte(), 0)); out.flush() }
                return ""
            }
            return String(payload, Charsets.UTF_8)
        }

        private fun handleWs(input: DataInputStream, out: OutputStream) {
            try {
                wsSend(out, JSONObject().put("type", "auth_required").put("ha_version", "2026.12.2"))
                while (!stopped.get()) {
                    val raw = wsRecv(input, out) ?: break
                    if (raw.isEmpty()) continue
                    val msg = JSONObject(raw)
                    val type = msg.optString("type")
                    val id = msg.optInt("id", -1)
                    fun ok(result: Any? = JSONObject.NULL) = wsSend(out, JSONObject().put("id", id).put("type", "result").put("success", true).put("result", result))
                    when (type) {
                        "auth" -> wsSend(out, JSONObject().put("type", "auth_ok").put("ha_version", "2026.12.2"))
                        "ping" -> wsSend(out, JSONObject().put("id", id).put("type", "pong"))
                        "get_config" -> ok(JSONObject()
                            .put("version", "2026.12.2")
                            .put("state", if (running.get()) "RUNNING" else "STARTING")
                            .put("location_name", "Demo")
                            .put("time_zone", "UTC").put("language", "en")
                            .put("components", JSONArray().put("lovelace").put("light").put("sensor"))
                            .put("unit_system", JSONObject().put("temperature", "°C")))
                        "auth/current_user" -> ok(JSONObject().put("id", "demo-user").put("name", "Demo").put("is_admin", true).put("is_owner", true))
                        "get_panels" -> ok(JSONObject().put("lovelace", JSONObject()
                            .put("component_name", "lovelace").put("url_path", "lovelace").put("title", "Overview")
                            .put("config", JSONObject().put("mode", "storage"))))
                        "lovelace/dashboards/list" -> ok(JSONArray())
                        "lovelace/resources" -> ok(JSONArray())
                        "lovelace/config" -> ok(dashboardConfig())
                        "frontend/get_themes" -> ok(JSONObject().put("default_theme", "default").put("default_dark_theme", JSONObject.NULL).put("themes", JSONObject()))
                        "frontend/get_user_data" -> ok(JSONObject().put("value", JSONObject.NULL))
                        "frontend/subscribe_user_data" -> {
                            ok()
                            wsSend(out, JSONObject().put("id", id).put("type", "event").put("event", JSONObject().put("value", JSONObject.NULL)))
                        }
                        "subscribe_entities" -> {
                            ok()
                            val requested = msg.optJSONArray("entity_ids")
                            val subset = JSONObject()
                            val all = states()
                            val keys = all.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                if (requested == null || (0 until requested.length()).any { requested.optString(it) == k }) {
                                    subset.put(k, all.getJSONObject(k))
                                }
                            }
                            wsSend(out, JSONObject().put("id", id).put("type", "event").put("event", JSONObject().put("a", subset)))
                        }
                        "config/entity_registry/list_for_display" -> ok(JSONObject().put("entities", JSONArray()))
                        "config/device_registry/list", "config/area_registry/list", "config/floor_registry/list", "config/entity_registry/list" -> ok(JSONArray())
                        "frontend/get_translations" -> ok(JSONObject().put("resources", JSONObject()))
                        "subscribe_events" -> {
                            ok()
                            val evType = msg.optString("event_type")
                            if (evType == "core_config_updated" || evType == "component_loaded") {
                                wsSubscribed.set(true)
                                eventListeners += evType to { data ->
                                    wsSend(out, JSONObject().put("id", id).put("type", "event")
                                        .put("event", JSONObject().put("event_type", evType).put("data", data)))
                                }
                            }
                        }
                        "unsubscribe_events" -> ok()
                        "get_services" -> ok(JSONObject())
                        "probe/rendered" -> {
                            renderedValues.offer(msg.optString("value"))
                            ok()
                        }
                        else -> wsSend(out, JSONObject().put("id", id).put("type", "result").put("success", false)
                            .put("error", JSONObject().put("code", "unknown_command").put("message", "unknown $type")))
                    }
                }
            } catch (_: Exception) {
                // Socket closed during teardown.
            }
        }
    }

    companion object {
        private const val TAG = "ExtraModulesDeviceTest"

        // Minimal faithful card-mod stub: patches ha-card.prototype.firstUpdated to apply host._config.card_mod.style.
        private val CARD_MOD_JS = """
            class CardModElement extends HTMLElement {
              static applyToElement(el, _type, mod) {
                const css = mod && mod.style;
                if (!css || !el) return Promise.resolve();
                const root = el.shadowRoot || el;
                const s = document.createElement('style');
                s.textContent = css;
                root.appendChild(s);
                el._cardMod = [s];
                return Promise.resolve();
              }
            }
            const HaCard = customElements.get('ha-card');
            if (HaCard) {
              HaCard.prototype.firstUpdated = function () {
                const host = this.parentNode && this.parentNode.host;
                const css = host && host._config && host._config.card_mod && host._config.card_mod.style;
                if (!css) return;
                const s = document.createElement('style');
                s.textContent = css;
                this.shadowRoot.appendChild(s);
              };
            }
            if (!customElements.get('card-mod')) {
              customElements.define('card-mod', CardModElement);
            }
        """.trimIndent()

        private val CARD_JS = """
            class HelloNestedCard extends HTMLElement {
              setConfig(c) { this._config = c; }
              connectedCallback() {
                if (this.shadowRoot) return;
                const root = this.attachShadow({ mode: 'open' });
                root.innerHTML = '<ha-card style="padding:14px 16px;margin-top:12px;"><div style="font-weight:600;color:#ffffff;">Nested ha-card styled by late card-mod</div></ha-card>';
              }
            }
            if (!customElements.get('hello-nested-card')) {
              customElements.define('hello-nested-card', HelloNestedCard);
            }
            class HelloExtraCard extends HTMLElement {
              setConfig(config) { this._config = config || {}; }
              set hass(hass) { this._hass = hass; this._render(); }
              _render() {
                if (!this.shadowRoot) this.attachShadow({ mode: 'open' });
                const id = (this._config && this._config.entity) || 'sensor.studio_temp';
                const st = this._hass && this._hass.states && this._hass.states[id];
                const val = st ? `${'$'}{st.state} ${'$'}{(st.attributes && st.attributes.unit_of_measurement) || ''}`.trim() : 'no state';
                if (!this._built) {
                  this._built = true;
                  this.shadowRoot.innerHTML = `
                    <ha-card style="display:block;padding:20px;border-radius:12px;border:3px solid #2e7d32;">
                      <div style="display:flex;align-items:center;justify-content:space-between;gap:12px;">
                        <div>
                          <div style="font-size:18px;font-weight:600;">Acme Extra Module Card</div>
                          <div style="font-size:13px;opacity:0.75;margin-top:4px;">Registered via add_extra_js_url (lovelace/resources = [])</div>
                        </div>
                        <div id="pill" style="background:#2e7d32;color:#ffffff;padding:8px 16px;border-radius:999px;font-weight:600;font-size:14px;"></div>
                      </div>
                      <div id="nested"></div>
                    </ha-card>
                  `;
                  const nested = document.createElement('hello-nested-card');
                  nested.setConfig({ card_mod: { style: ':host { background: #1565c0 !important; border-color: #1565c0 !important; }' } });
                  this.shadowRoot.getElementById('nested').appendChild(nested);
                }
                const pill = this.shadowRoot.getElementById('pill');
                if (pill) pill.textContent = val;
                if (st && !this._reported && this._hass && typeof this._hass.callWS === 'function') {
                  this._reported = true;
                  this._hass.callWS({ type: 'probe/rendered', value: val }).catch(() => {});
                }
              }
              getCardSize() { return 3; }
            }
            if (!customElements.get('hello-extra-card')) {
              customElements.define('hello-extra-card', HelloExtraCard);
            }
        """.trimIndent()

        private fun startPageHtml(extraImports: List<String>): String {
            val body = extraImports.joinToString("\n") { u ->
                """                import("$u").catch(function (err) { console.error(err); });"""
            }
            return """
                <!DOCTYPE html>
                <html>
                <head><title>Home Assistant</title></head>
                <body>
                <home-assistant></home-assistant>
                <script crossorigin="use-credentials">isModern&&(import("/frontend_latest/core.a28be712a3d6952a.js"),import("/frontend_latest/app.f3f3475f96e7d7cd.js"),window.customPanelJS="/frontend_latest/custom-panel.d99be79437f83cb6.js",window.latestJS=!0)</script>
                <script>window.latestJS||function(){function t(){_ls("/frontend_es5/core.f1176acb68c133c2.js",!0),_ls("/frontend_es5/app.63de27300360b3e4.js",!0)}t()}()</script>
                <script>
                  window.__haLoadExtraModules = function () {
                $body
                    if (!window.latestJS) { _ls("/acme_card/hello-extra-card-es5.js"); }
                  };
                  if (window.__haScopedRegistryReady) { window.__haLoadExtraModules(); }
                </script>
                </body>
                </html>
            """.trimIndent()
        }

        private val INDEX_STARTING_HTML = startPageHtml(listOf("/acme_card/slow-hang.js", "/acme_card/missing-404.js"))
        private val INDEX_RUNNING_HTML = startPageHtml(
            listOf(
                "/acme_card/slow-hang.js",
                "/acme_card/missing-404.js",
                "/acme_card/hello-extra-card.js?v=1",
                "/hacsfiles/lovelace-card-mod/card-mod.js?v=1",
            ),
        )

        private const val APP_JS = """let x=1;const r=JSON.parse('{"fragments":["lovelace"],"translations":{"en":{"nativeName":"English","hash":"e1"}}}');"""

        private fun dashboardConfig() = JSONObject()
            .put("title", "Extra Module Check (#4793)")
            .put("views", JSONArray().put(JSONObject()
                .put("title", "Demo").put("path", "0").put("type", "sections").put("max_columns", 2)
                .put("sections", JSONArray().put(JSONObject()
                    .put("type", "grid")
                    .put("cards", JSONArray()
                        .put(JSONObject().put("type", "heading").put("heading", "Vitro #4793 Emulator Verification"))
                        .put(JSONObject().put("type", "tile").put("entity", "light.studio").put("name", "Studio Light (Native Tile)"))
                        .put(JSONObject().put("type", "custom:hello-extra-card").put("entity", "sensor.studio_temp")))))))

        private fun states() = JSONObject()
            .put("light.studio", JSONObject().put("s", "on")
                .put("a", JSONObject().put("friendly_name", "Studio Light").put("brightness", 204))
                .put("lc", 1764000000).put("lu", 1764000000))
            .put("sensor.studio_temp", JSONObject().put("s", "21.5")
                .put("a", JSONObject().put("friendly_name", "Studio Temp").put("unit_of_measurement", "°C"))
                .put("lc", 1764000000).put("lu", 1764000000))
    }
}

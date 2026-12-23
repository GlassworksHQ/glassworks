/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.content.Intent
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.gecko.GeckoEngine
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * What a finger's tap does to a small SVG point in GeckoView: how far from it a tap still reaches it, and whether its
 * `mouseover` and `:hover` stay until the next tap (docs/research/vitro-mini-graph.md). The page is mini-graph-card's
 * own arrangement: an `<svg>` with a click listener, circles of 5 px with `cursor: pointer` in a group at opacity 0, and
 * a bar. Emulator only, with its own page on a loopback port; writes to logcat (`TouchPointProbe`). Skipped without
 * `touchPoint`, so the device parity run never runs it.
 *
 *   adb shell am instrument -w -e touchPoint 1 -e class dev.glassworks.engine.vitro.device.TouchPointProbe \
 *       dev.glassworks.engine.vitro.test/androidx.test.runner.AndroidJUnitRunner
 */
class TouchPointProbe {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private class Host(private val origin: String) : PageHost {
        override fun onPageStart(url: String) {}
        override fun onPageStop(success: Boolean) {}
        override fun onFirstPaint() {}
        override fun onLocationChange(url: String?) {}
        override fun redirect(url: String): String? = null
        override fun onContentGone(killed: Boolean) {}
        override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) = answer(false)
        override fun trusts(url: String): Boolean = url.startsWith(origin)
        override fun onConnect(port: PagePort) {}
        override fun onPortMessage(port: PagePort, message: JSONObject) {}
    }

    @Test
    fun taps() {
        assumeTrue("no touchPoint argument", InstrumentationRegistry.getArguments().getString("touchPoint") != null)
        val said = LinkedBlockingQueue<String>()
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val origin = "http://127.0.0.1:${server.localPort}"
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { s ->
                    val path = s.getInputStream().bufferedReader().readLine().orEmpty().split(' ').getOrElse(1) { "/" }
                    if (path.startsWith("/say?")) said += java.net.URLDecoder.decode(path.removePrefix("/say?"), "UTF-8")
                    val body = (if (path == "/") PAGE else "").toByteArray()
                    s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body)
                }
            }
        }
        val engine = GeckoEngine(
            settings = { EngineSettings(secureHosts = listOf("127.0.0.1"), zoom = 1.5f, remoteDebugging = false, dashboard = origin, localOrigin = origin) },
            extension = GeckoEngine.Extension("resource://android/assets/parity-extension/", "device-parity@glassworks.dev", nativeApp = "glassworks-parity"),
            logTag = TAG, generatedBy = TAG,
        )
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ParityActivity
        try {
            instrumentation.runOnMainSync {
                engine.open(activity, Host(origin), Color.WHITE).also {
                    activity.root.addView(it.view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                    it.load("$origin/")
                }
            }
            val ready = said.poll(40, TimeUnit.SECONDS) ?: error("the page never loaded")
            val dpr = ready.substringAfter("dpr=").toFloat()
            Log.i(TAG, ready)
            SystemClock.sleep(1000)
            fun tap(what: String, x: Float, y: Float) {
                said.clear()
                val at = IntArray(2)
                instrumentation.runOnMainSync { activity.root.getLocationOnScreen(at) }
                val down = SystemClock.uptimeMillis()
                for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val ev = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at[0] + x * dpr, at[1] + y * dpr, 0)
                    ev.source = InputDevice.SOURCE_TOUCHSCREEN
                    instrumentation.sendPointerSync(ev)
                    ev.recycle()
                    if (action == MotionEvent.ACTION_DOWN) SystemClock.sleep(60)
                }
                SystemClock.sleep(700)
                if (what != "away") Log.i(TAG, "$what: " + (said.toList().lastOrNull() ?: "nothing"))
            }
            // The point's middle is at 150,150 CSS px, 5 px in radius with a 2.5 px stroke.
            tap("on the point", 150f, 150f)
            for ((side, dx, dy) in listOf(Triple("right of", 1, 0), Triple("left of", -1, 0), Triple("over", 0, -1), Triple("under", 0, 1))) {
                for (d in listOf(8, 12, 16, 20, 24, 28, 32, 40)) {
                    tap("away", 20f, 420f)
                    tap("$d px $side the point", 150f + dx * d, 150f + dy * d)
                }
            }
            for (d in listOf(2, 4, 8)) { tap("away", 20f, 420f); tap("$d px left of the bar", 240f - d, 250f) }
            for (d in listOf(2, 4, 8)) { tap("away", 20f, 420f); tap("$d px over the bar", 250f, 100f - d) }
            tap("the bar", 250f, 180f)
            SystemClock.sleep(2500)
            tap("the same again, 2.5 s later", 250f, 180f)
            tap("the graph beside it", 320f, 60f)
            tap("away from the card", 20f, 420f)
        } finally {
            instrumentation.runOnMainSync { activity.root.removeAllViews(); activity.finish() }
            server.close()
        }
    }

    private companion object {
        const val TAG = "TouchPointProbe"
        val PAGE = """<!doctype html><meta name=viewport content="width=device-width"><style>body{margin:0;height:900px}#c{width:400px;height:300px}
g{opacity:0}#c:hover g{opacity:1}circle{cursor:pointer}</style><div id=c><svg width=400 height=300 viewBox="0 0 400 300">
<rect id=bar x=240 y=100 width=20 height=200 fill=red /><g><circle id=p cx=150 cy=150 r=5 stroke-width=2.5 stroke=blue /></g></svg></div><script>
let tip='none',log=[];const byId=(i)=>document.getElementById(i),svg=document.querySelector('svg');
svg.addEventListener('click',(e)=>e.stopPropagation());byId('c').addEventListener('click',()=>log.push('card click'));
for(const i of ['p','bar']){byId(i).addEventListener('mouseover',()=>{tip=i;log.push('over '+i)});byId(i).addEventListener('mouseout',()=>{tip='none';log.push('out '+i)})}
addEventListener('pointerup',()=>setTimeout(()=>{fetch('/say?'+encodeURIComponent('tip='+tip+' hover='+['c','p','bar'].filter((i)=>byId(i).matches(':hover'))+' opacity='+getComputedStyle(document.querySelector('g')).opacity+' events='+log));log=[]},400),true);
onload=()=>fetch('/say?dpr='+devicePixelRatio);</script>"""
    }
}

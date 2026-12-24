package dev.glassworks.avtransport

import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * A DLNA-compatible media renderer: a UPnP AV MediaRenderer with the AVTransport, RenderingControl and
 * ConnectionManager services. Control points (Home Assistant's DLNA integration, VLC, BubbleUPnP) find it over
 * SSDP, read its description, and tell it what to play, when to pause, where to seek and how loud to be. [Listener]
 * hands you each request; playing the media is yours. Tell the renderer how playback goes with [transportChanged]
 * and [volumeChanged], and it keeps every subscribed control point up to date (GENA events, LastChange).
 *
 * Anyone on the network can control a UPnP renderer: the protocol has no pairing and no passwords. Decide in
 * [Listener.onSetUri] what you're willing to play, and offer a way to turn the renderer off.
 *
 * Threading: [Listener] calls come on one thread of their own, in the order the requests arrived, with no locks
 * held, so a listener may call the renderer back. Every other method may be called from any thread.
 *
 * @param name the friendly name control points show.
 * @param uuid the device's UUID, without or with `uuid:`. Keep it the same across restarts, or control points see a
 *   new device each time: [deviceUuid] makes one from something stable.
 * @param manufacturer and [modelName] go in the device description.
 * @param product the product token of the SERVER header, `name/version`.
 * @param sinkProtocolInfo what the renderer says it plays, as UPnP protocol info strings (`http-get:*:video/mp4:*`).
 *   [Listener.onSetUri] still gets anything with a MIME type of the same kind (audio, video, image).
 * @param maxSubscriptions how many event subscriptions are kept at once. One more replaces the one made longest
 *   ago, so a control point that vanished without unsubscribing never blocks the next.
 * @param allowCallbacksToOtherHosts lets a control point have its events sent to another address than its own: one
 *   behind NAT, or in a container that names the host's address as its callback. Off by default, and even on, events
 *   never go to a loopback, link-local, wildcard or multicast address the control point isn't on itself, so nobody on
 *   the network can make the device send requests to its own local services.
 */
public class AvTransportRenderer(
    private val name: String,
    uuid: String,
    private val listener: Listener,
    private val manufacturer: String = "Glassworks",
    private val modelName: String = "Glassworks",
    product: String = "Glassworks/1.0",
    private val sinkProtocolInfo: List<String> = DEFAULT_SINK_PROTOCOL_INFO,
    private val maxSubscriptions: Int = 32,
    private val allowCallbacksToOtherHosts: Boolean = false,
) {
    /** What control points ask for. Calls come on one thread, in the order they arrived, with no locks held. */
    public interface Listener {
        /**
         * Load [uri] (an `http` or `https` URL) and get ready to play it, replacing whatever was loaded. [metadata]
         * is what the control point said about it, when it said anything. Report `STOPPED` with its duration when
         * it's ready, or call [error] if you can't or won't play it. When something was playing, [onPlay] follows.
         */
        public fun onSetUri(uri: String, metadata: MediaMetadata?)

        /** The control point queued [uri] to play after the current one, or cleared it (null). See [mediaEnded]. */
        public fun onSetNextUri(uri: String?, metadata: MediaMetadata?) {}

        /** Play, or carry on from where it paused. Report `PLAYING` once it does. */
        public fun onPlay()

        /** Pause where it is. */
        public fun onPause() {}

        /** Stop and go back to the start. */
        public fun onStop() {}

        /** Jump to [positionMs] into the media. */
        public fun onSeek(positionMs: Long) {}

        /** Set the volume, 0 to 100. Report the volume you end up at with [volumeChanged]. */
        public fun onVolume(volume: Int) {}

        /** Mute or unmute. */
        public fun onMute(muted: Boolean) {}
    }

    /** The device's UDN: `uuid:` and its UUID. */
    public val udn: String = "uuid:" + uuid.removePrefix("uuid:").also {
        require(UUID_TOKEN.matches(it)) { "uuid must be 1 to 64 letters, digits, dots, dashes or underscores" }
    }

    private val server = "${token(System.getProperty("os.name"), "Linux")}/${token(System.getProperty("os.version"), "1.0")} UPnP/1.0 ${token(product, "Glassworks/1.0")}"
    private val sinkMimes: Set<String> =
        sinkProtocolInfo.mapNotNull { it.split(':').getOrNull(2)?.substringBefore(';')?.trim()?.lowercase() }.toSet()

    private val lock = Any()
    private val lifecycle = Any() // held through all of start() and stop(), so they never interleave
    private var http: HttpServer? = null
    private var ssdp: Ssdp? = null
    private var timer: ScheduledExecutorService? = null
    private var notifier: ThreadPoolExecutor? = null
    private var callbacks: ExecutorService? = null
    private var boundSsdpPort = -1
    private var currentLocation: String? = null

    // Transport state, guarded by lock.
    private var state = TransportState.NO_MEDIA
    private var errorOccurred = false
    private var uri = ""
    private var uriMetadata = ""
    private var metadata: MediaMetadata? = null
    private var nextUri = ""
    private var nextUriMetadata = ""
    private var nextMetadata: MediaMetadata? = null
    private var positionMs = 0L
    private var positionAtNanos = 0L
    private var durationMs = 0L
    private var currentVolume = 50
    private var currentMuted = false
    private var loadGeneration = 0L // counts URIs loaded: a play that follows one checks it's still the one loaded
    private val loadInCallback = ThreadLocal<Long>() // the load whose onSetUri runs on this thread, if any

    // Eventing, guarded by lock.
    private val subscriptions = LinkedHashMap<String, Subscription>() // by SID, oldest first
    private val sent = HashMap<Service, Map<String, String>>()
    private var flushPending = false
    private val starved = LinkedHashSet<Subscription>() // live, but the notify queue was full when their turn came

    /** Where SSDP announcements go. Tests point it at a socket of their own. */
    internal var notifyTarget: InetSocketAddress = InetSocketAddress(Ssdp.GROUP, Ssdp.PORT)

    /** Whether [start] joins the SSDP multicast group. Tests on loopback search by unicast instead. */
    internal var joinGroup: Boolean = true

    /** How many threads deliver events, and how many delivery tasks may wait for one (null: twice maxSubscriptions). */
    internal var notifyThreads: Int = NOTIFY_THREADS
    internal var notifyQueue: Int? = null

    /** How long a client has to send its whole HTTP request. */
    internal var requestDeadlineMs: Long = HttpServer.REQUEST_DEADLINE_MS

    /** How long state changes gather before one LastChange event carries them all. */
    internal var eventDelayMs: Long = 200

    /** The device description's URL, once started: what SSDP announces. */
    public val location: String? get() = synchronized(lock) { currentLocation }

    /** The SSDP port the renderer listens on once started, or -1. */
    internal val ssdpPort: Int get() = synchronized(lock) { boundSsdpPort }

    /** The transport state control points see now. */
    public val transportState: TransportState get() = synchronized(lock) { state }

    /** The volume control points see now, 0 to 100. */
    public val volume: Int get() = synchronized(lock) { currentVolume }

    /** Whether control points see it muted. */
    public val muted: Boolean get() = synchronized(lock) { currentMuted }

    /**
     * Starts the HTTP server on [address]:[httpPort] (0 picks a free port) and SSDP on [ssdpPort], and announces the
     * renderer. Returns the HTTP port.
     *
     * [address] is the device's address on the network control points are on: it goes in the description URL that
     * SSDP hands out. [networkInterface] is the interface it belongs to, for SSDP's multicast group; with null, the
     * system picks one. On Android, hold a `WifiManager.MulticastLock` while the renderer runs, or multicast
     * searches never reach it.
     */
    public fun start(address: InetAddress, networkInterface: NetworkInterface? = null, httpPort: Int = 0, ssdpPort: Int = SSDP_PORT): Int = synchronized(lifecycle) {
        synchronized(lock) { check(http == null) { "already started" } }
        val t = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "avtransport-timer").apply { isDaemon = true } }
        // Each subscriber has at most one delivery task at a time, so a few threads keep a slow one from holding up
        // the rest, and the queue holds at most one task per subscription.
        // A removed subscription's queued task is taken out of the queue (forget), so it holds at most one task per
        // live subscription; a task the queue refuses anyway is retried when a delivery ends (starved).
        val queue = notifyQueue ?: (maxSubscriptions.coerceAtLeast(1) * 2)
        val n = ThreadPoolExecutor(notifyThreads, notifyThreads, 30, TimeUnit.SECONDS, LinkedBlockingQueue(queue)) { r ->
            Thread(r, "avtransport-notify").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }
        val c = Executors.newSingleThreadExecutor { r -> Thread(r, "avtransport-listener").apply { isDaemon = true } }
        val h = HttpServer(::handle).also { it.requestDeadlineMs = requestDeadlineMs }
        try {
            val port = h.start(address, httpPort)
            val loc = "http://${hostLiteral(address)}:$port${Descriptions.DEVICE_PATH}"
            val s = Ssdp(udn, loc, server, t, notifyTarget)
            synchronized(lock) {
                http = h; timer = t; notifier = n; callbacks = c; ssdp = s; currentLocation = loc
                sent[Service.AV_TRANSPORT] = vars(Service.AV_TRANSPORT)
                sent[Service.RENDERING_CONTROL] = vars(Service.RENDERING_CONTROL)
            }
            val sp = s.start(ssdpPort, networkInterface, joinGroup)
            synchronized(lock) { boundSsdpPort = sp }
            t.scheduleWithFixedDelay({ expire() }, 60, 60, TimeUnit.SECONDS)
            port
        } catch (e: Exception) {
            stop()
            h.stop(); t.shutdownNow(); n.shutdownNow(); c.shutdownNow()
            throw e
        }
    }

    /** Says goodbye over SSDP, stops serving and drops every subscription. Listener calls already queued still run. */
    public fun stop(): Unit = synchronized(lifecycle) {
        val s: Ssdp?
        val h: HttpServer?
        val t: ScheduledExecutorService?
        val n: ExecutorService?
        val c: ExecutorService?
        synchronized(lock) {
            s = ssdp; h = http; t = timer; n = notifier; c = callbacks
            ssdp = null; http = null; timer = null; notifier = null; callbacks = null
            currentLocation = null; boundSsdpPort = -1; flushPending = false
            subscriptions.clear()
            starved.clear()
        }
        s?.stop()
        h?.stop()
        t?.shutdownNow()
        n?.shutdownNow()
        c?.shutdown()
    }

    /**
     * Tells control points where playback is. Call it when the state changes, after a seek, and when you learn the
     * duration. Between calls, the position control points read moves on by itself while [state] is `PLAYING`.
     *
     * @param positionMs where playback is, in milliseconds.
     * @param durationMs how long the media is, or 0 when you don't know (the metadata's duration is used, if any).
     */
    public fun transportChanged(state: TransportState, positionMs: Long = 0, durationMs: Long = 0): Unit = synchronized(lock) {
        this.state = state
        if (state == TransportState.NO_MEDIA) clearMedia()
        this.positionMs = positionMs.coerceAtLeast(0)
        positionAtNanos = System.nanoTime()
        this.durationMs = if (durationMs > 0) durationMs else metadata?.durationMs ?: 0
        if (state == TransportState.PLAYING) errorOccurred = false
        changed()
    }

    /** Tells control points the volume (0 to 100) and mute: after [Listener.onVolume], or when it changes on the device. */
    public fun volumeChanged(volume: Int, muted: Boolean): Unit = synchronized(lock) {
        currentVolume = volume.coerceIn(0, 100)
        currentMuted = muted
        changed()
    }

    /**
     * Tells control points the media couldn't be played: the transport stops and its status says an error occurred
     * until something plays again. UPnP has no way to say why.
     *
     * Called from [Listener.onSetUri], it refuses that URI, and once a newer URI has replaced it, it's ignored: a slow
     * refusal never cancels the load that came after it. Called from anywhere else, it's about what's loaded now.
     */
    public fun error(): Unit = synchronized(lock) {
        val load = loadInCallback.get()
        if (load != null && load != loadGeneration) return // a URI that has been replaced since
        errorOccurred = true
        if (state != TransportState.NO_MEDIA) state = TransportState.STOPPED
        positionMs = 0
        positionAtNanos = System.nanoTime()
        changed()
    }

    /**
     * Tells the renderer the media played to its end. If a control point queued a next URI, it becomes the current
     * one and plays ([Listener.onSetUri], then [Listener.onPlay]); otherwise the transport stops.
     */
    public fun mediaEnded(): Unit = synchronized(lock) {
        if (nextUri.isNotEmpty()) {
            advance(play = true)
        } else {
            if (state != TransportState.NO_MEDIA) state = TransportState.STOPPED
            positionMs = 0
            positionAtNanos = System.nanoTime()
        }
        changed()
    }

    // HTTP: descriptions, control, eventing.

    private fun handle(r: HttpRequest): HttpResponse {
        val get = r.method == "GET" || r.method == "HEAD"
        if (r.path == Descriptions.DEVICE_PATH) {
            return if (get) HttpResponse.xml(200, Descriptions.device(udn, name, manufacturer, modelName)) else HttpResponse.empty(405)
        }
        val service = Service.entries.firstOrNull { r.path == it.scpdPath || r.path == it.controlPath || r.path == it.eventPath }
            ?: return HttpResponse.empty(404)
        return when (r.path) {
            service.scpdPath -> if (get) HttpResponse.xml(200, Descriptions.scpd(service)) else HttpResponse.empty(405)
            service.controlPath -> if (r.method == "POST") control(service, r) else HttpResponse.empty(405)
            else -> when (r.method) {
                "SUBSCRIBE" -> subscribe(service, r)
                "UNSUBSCRIBE" -> unsubscribe(service, r)
                else -> HttpResponse.empty(405)
            }
        }
    }

    private fun control(service: Service, r: HttpRequest): HttpResponse {
        val action = Soap.parse(String(r.body, Charsets.UTF_8)) ?: return fault(UpnpError.invalidAction())
        val header = r.header("soapaction")?.trim()?.trim('"')?.trim()
        if (!header.isNullOrEmpty()) {
            if (header.substringAfterLast('#') != action.name || !sameType(header.substringBeforeLast('#'), service.type)) {
                return fault(UpnpError.invalidAction())
            }
        }
        if (action.serviceType != null && !sameType(action.serviceType, service.type)) return fault(UpnpError.invalidAction())
        return try {
            val out = synchronized(lock) {
                when (service) {
                    Service.AV_TRANSPORT -> avTransport(action)
                    Service.RENDERING_CONTROL -> renderingControl(action)
                    Service.CONNECTION_MANAGER -> connectionManager(action)
                }
            }
            HttpResponse.xml(200, Soap.response(service.type, action.name, out))
        } catch (e: UpnpError) {
            fault(e)
        }
    }

    private fun fault(e: UpnpError) = HttpResponse.xml(500, Soap.fault(e))

    /** Same service, any version up to ours (1): `urn:schemas-upnp-org:service:AVTransport:1`. */
    private fun sameType(asked: String, ours: String): Boolean =
        asked.substringBeforeLast(':') == ours.substringBeforeLast(':') && asked.substringAfterLast(':').toIntOrNull() == 1

    // AVTransport. Each runs with lock held.

    private fun avTransport(a: SoapAction): List<Pair<String, String>> {
        when (a.name) {
            "SetAVTransportURI", "SetNextAVTransportURI", "GetMediaInfo", "GetTransportInfo", "GetPositionInfo",
            "GetDeviceCapabilities", "GetTransportSettings", "Stop", "Play", "Pause", "Seek", "Next", "Previous",
            "GetCurrentTransportActions" -> instance(a, UpnpError.invalidAvtInstance())
            else -> throw UpnpError.invalidAction()
        }
        return when (a.name) {
            "SetAVTransportURI" -> {
                val newUri = a.arg("CurrentURI").trim()
                val raw = metadataArg(a.args["CurrentURIMetaData"])
                if (newUri.isEmpty()) {
                    val had = state != TransportState.NO_MEDIA
                    loadGeneration++
                    clearMedia()
                    state = TransportState.NO_MEDIA
                    if (had) post { listener.onStop() }
                } else {
                    checkUri(newUri)
                    val md = Didl.parse(raw, newUri)
                    md?.mimeType?.let { if (!acceptsMime(it)) throw UpnpError.illegalMimeType() }
                    val wasPlaying = state == TransportState.PLAYING || state == TransportState.TRANSITIONING
                    uri = newUri; uriMetadata = raw; metadata = md
                    durationMs = md?.durationMs ?: 0
                    positionMs = 0; positionAtNanos = System.nanoTime(); errorOccurred = false
                    state = if (wasPlaying) TransportState.TRANSITIONING else TransportState.STOPPED
                    val gen = ++loadGeneration
                    post { load(gen, newUri, md, play = wasPlaying) }
                }
                changed()
                emptyList()
            }
            "SetNextAVTransportURI" -> {
                val next = a.arg("NextURI").trim()
                val raw = metadataArg(a.args["NextURIMetaData"])
                if (next.isEmpty()) {
                    nextUri = ""; nextUriMetadata = ""; nextMetadata = null
                    post { listener.onSetNextUri(null, null) }
                } else {
                    checkUri(next)
                    val md = Didl.parse(raw, next)
                    md?.mimeType?.let { if (!acceptsMime(it)) throw UpnpError.illegalMimeType() }
                    nextUri = next; nextUriMetadata = raw; nextMetadata = md
                    post { listener.onSetNextUri(next, md) }
                }
                changed()
                emptyList()
            }
            "Play" -> {
                if ((a.args["Speed"]?.trim() ?: "1") != "1") throw UpnpError.playSpeedNotSupported()
                when (state) {
                    TransportState.NO_MEDIA -> throw UpnpError.transitionNotAvailable()
                    TransportState.PLAYING -> {}
                    else -> {
                        positionMs = position(); positionAtNanos = System.nanoTime()
                        state = TransportState.TRANSITIONING
                        errorOccurred = false
                        post { listener.onPlay() }
                        changed()
                    }
                }
                emptyList()
            }
            "Pause" -> {
                when (state) {
                    TransportState.PLAYING, TransportState.TRANSITIONING -> {
                        positionMs = position(); positionAtNanos = System.nanoTime()
                        state = TransportState.PAUSED
                        post { listener.onPause() }
                        changed()
                    }
                    TransportState.PAUSED -> {}
                    else -> throw UpnpError.transitionNotAvailable()
                }
                emptyList()
            }
            "Stop" -> {
                if (state != TransportState.NO_MEDIA && state != TransportState.STOPPED) {
                    state = TransportState.STOPPED
                    positionMs = 0; positionAtNanos = System.nanoTime()
                    post { listener.onStop() }
                    changed()
                }
                emptyList()
            }
            "Seek" -> {
                val unit = a.arg("Unit").trim()
                if (unit != "REL_TIME" && unit != "ABS_TIME") throw UpnpError.seekModeNotSupported()
                val target = Times.parse(a.arg("Target")) ?: throw UpnpError.illegalSeekTarget()
                if (state == TransportState.NO_MEDIA) throw UpnpError.transitionNotAvailable()
                if (durationMs > 0 && target > durationMs) throw UpnpError.illegalSeekTarget()
                positionMs = target; positionAtNanos = System.nanoTime()
                post { listener.onSeek(target) }
                emptyList()
            }
            "Next" -> {
                if (nextUri.isEmpty()) throw UpnpError.transitionNotAvailable()
                advance(play = state == TransportState.PLAYING || state == TransportState.TRANSITIONING || state == TransportState.PAUSED)
                changed()
                emptyList()
            }
            "Previous" -> throw UpnpError.transitionNotAvailable()
            "GetTransportInfo" -> listOf(
                "CurrentTransportState" to state.wire,
                "CurrentTransportStatus" to if (errorOccurred) "ERROR_OCCURRED" else "OK",
                "CurrentSpeed" to "1",
            )
            "GetPositionInfo" -> {
                val track = if (uri.isEmpty()) "0" else "1"
                val pos = Times.format(position())
                listOf(
                    "Track" to track, "TrackDuration" to Times.format(durationMs), "TrackMetaData" to uriMetadata,
                    "TrackURI" to uri, "RelTime" to pos, "AbsTime" to pos,
                    "RelCount" to NOT_IMPLEMENTED_I4, "AbsCount" to NOT_IMPLEMENTED_I4,
                )
            }
            "GetMediaInfo" -> listOf(
                "NrTracks" to if (uri.isEmpty()) "0" else "1",
                "MediaDuration" to Times.format(durationMs),
                "CurrentURI" to uri, "CurrentURIMetaData" to uriMetadata,
                "NextURI" to nextUri, "NextURIMetaData" to nextUriMetadata,
                "PlayMedium" to if (uri.isEmpty()) "NONE" else "NETWORK",
                "RecordMedium" to "NOT_IMPLEMENTED", "WriteStatus" to "NOT_IMPLEMENTED",
            )
            "GetCurrentTransportActions" -> listOf("Actions" to transportActions())
            "GetDeviceCapabilities" -> listOf("PlayMedia" to "NETWORK", "RecMedia" to "NOT_IMPLEMENTED", "RecQualityModes" to "NOT_IMPLEMENTED")
            "GetTransportSettings" -> listOf("PlayMode" to "NORMAL", "RecQualityMode" to "NOT_IMPLEMENTED")
            else -> throw UpnpError.invalidAction()
        }
    }

    // RenderingControl and ConnectionManager. Each runs with lock held.

    private fun renderingControl(a: SoapAction): List<Pair<String, String>> {
        val channelled = a.name in setOf("GetVolume", "SetVolume", "GetMute", "SetMute")
        if (!channelled && a.name != "ListPresets" && a.name != "SelectPreset") throw UpnpError.invalidAction()
        instance(a, UpnpError.invalidRcsInstance())
        if (channelled && a.arg("Channel").trim() != "Master") throw UpnpError.invalidArgs()
        return when (a.name) {
            "GetVolume" -> listOf("CurrentVolume" to currentVolume.toString())
            "SetVolume" -> {
                val v = a.arg("DesiredVolume").trim().toIntOrNull() ?: throw UpnpError.argumentValueInvalid()
                if (v !in 0..100) throw UpnpError.argumentOutOfRange()
                currentVolume = v
                post { listener.onVolume(v) }
                changed()
                emptyList()
            }
            "GetMute" -> listOf("CurrentMute" to if (currentMuted) "1" else "0")
            "SetMute" -> {
                val m = when (a.arg("DesiredMute").trim().lowercase()) {
                    "1", "true", "yes" -> true
                    "0", "false", "no" -> false
                    else -> throw UpnpError.argumentValueInvalid()
                }
                currentMuted = m
                post { listener.onMute(m) }
                changed()
                emptyList()
            }
            "ListPresets" -> listOf("CurrentPresetNameList" to PRESET)
            else -> { // SelectPreset
                if (a.arg("PresetName").trim() != PRESET) throw UpnpError.invalidName()
                emptyList()
            }
        }
    }

    private fun connectionManager(a: SoapAction): List<Pair<String, String>> = when (a.name) {
        "GetProtocolInfo" -> listOf("Source" to "", "Sink" to sinkProtocolInfo.joinToString(","))
        "GetCurrentConnectionIDs" -> listOf("ConnectionIDs" to "0")
        "GetCurrentConnectionInfo" -> {
            if (a.arg("ConnectionID").trim() != "0") throw UpnpError.invalidConnection()
            listOf(
                "RcsID" to "0", "AVTransportID" to "0", "ProtocolInfo" to "", "PeerConnectionManager" to "",
                "PeerConnectionID" to "-1", "Direction" to "Input", "Status" to "OK",
            )
        }
        else -> throw UpnpError.invalidAction()
    }

    private fun instance(a: SoapAction, invalid: UpnpError) {
        val id = a.arg("InstanceID").trim()
        if (id != "0") throw if (id.toLongOrNull() == null) UpnpError.invalidArgs() else invalid
    }

    private fun metadataArg(raw: String?): String = raw?.takeUnless { it.trim() == "NOT_IMPLEMENTED" } ?: ""

    private fun checkUri(u: String) {
        val ok = (u.startsWith("http://", ignoreCase = true) || u.startsWith("https://", ignoreCase = true)) &&
            u.length > 8 && u.none { it.isISOControl() }
        if (!ok) throw UpnpError.resourceNotFound()
    }

    private fun acceptsMime(mime: String): Boolean {
        val base = mime.substringBefore(';').trim().lowercase()
        if (base.isEmpty() || base == "*" || base == "application/octet-stream" || base in sinkMimes) return true
        val major = base.substringBefore('/')
        return major in setOf("audio", "video", "image") && sinkMimes.any { it.startsWith("$major/") }
    }

    /** Lock held. Makes the queued next URI the current one. */
    private fun advance(play: Boolean) {
        val u = nextUri
        val md = nextMetadata
        uri = u; uriMetadata = nextUriMetadata; metadata = md
        nextUri = ""; nextUriMetadata = ""; nextMetadata = null
        durationMs = md?.durationMs ?: 0
        positionMs = 0; positionAtNanos = System.nanoTime(); errorOccurred = false
        state = if (play) TransportState.TRANSITIONING else TransportState.STOPPED
        val gen = ++loadGeneration
        post { load(gen, u, md, play) }
    }

    /**
     * On the listener thread: hands load [gen] to [Listener.onSetUri], then plays it if [play] and it's still the load
     * that counts. An [error] from inside onSetUri belongs to this load.
     */
    private fun load(gen: Long, uri: String, metadata: MediaMetadata?, play: Boolean) {
        loadInCallback.set(gen)
        try { listener.onSetUri(uri, metadata) } finally { loadInCallback.remove() }
        if (play && stillWanted(gen)) listener.onPlay()
    }

    /** Whether the URI load [gen] is still the current one, and the app didn't refuse it with [error]. */
    private fun stillWanted(gen: Long): Boolean = synchronized(lock) { loadGeneration == gen && !errorOccurred }

    /** Lock held. */
    private fun clearMedia() {
        uri = ""; uriMetadata = ""; metadata = null
        durationMs = 0; positionMs = 0; positionAtNanos = System.nanoTime()
    }

    /** Lock held. Where playback is now: while playing, it moves on from the last report. */
    private fun position(): Long {
        if (state != TransportState.PLAYING) return positionMs
        val p = positionMs + (System.nanoTime() - positionAtNanos) / 1_000_000
        return if (durationMs > 0) p.coerceAtMost(durationMs) else p
    }

    /** Lock held. What a control point may ask for now. */
    private fun transportActions(): String {
        val seek = if (durationMs > 0) ",Seek" else ""
        val next = if (nextUri.isNotEmpty()) ",Next" else ""
        return when (state) {
            TransportState.NO_MEDIA -> ""
            TransportState.STOPPED -> "Play$seek$next"
            TransportState.TRANSITIONING -> "Pause,Stop$next"
            TransportState.PLAYING -> "Pause,Stop$seek$next"
            TransportState.PAUSED -> "Play,Stop$seek$next"
        }
    }

    private fun post(block: () -> Unit) {
        try { callbacks?.execute(block) } catch (_: RejectedExecutionException) {}
    }

    // Eventing.

    /** Lock held. The LastChange variables of [service]. */
    private fun vars(service: Service): Map<String, String> = when (service) {
        Service.AV_TRANSPORT -> {
            val loaded = uri.isNotEmpty()
            linkedMapOf(
                "TransportState" to state.wire,
                "TransportStatus" to if (errorOccurred) "ERROR_OCCURRED" else "OK",
                "PlaybackStorageMedium" to if (loaded) "NETWORK" else "NONE",
                "PossiblePlaybackStorageMedia" to "NETWORK",
                "CurrentPlayMode" to "NORMAL",
                "TransportPlaySpeed" to "1",
                "NumberOfTracks" to if (loaded) "1" else "0",
                "CurrentTrack" to if (loaded) "1" else "0",
                "CurrentTrackDuration" to Times.format(durationMs),
                "CurrentMediaDuration" to Times.format(durationMs),
                "CurrentTrackURI" to uri,
                "CurrentTrackMetaData" to uriMetadata,
                "AVTransportURI" to uri,
                "AVTransportURIMetaData" to uriMetadata,
                "NextAVTransportURI" to nextUri,
                "NextAVTransportURIMetaData" to nextUriMetadata,
                "CurrentTransportActions" to transportActions(),
            )
        }
        Service.RENDERING_CONTROL -> linkedMapOf(
            "Volume" to currentVolume.toString(),
            "Mute" to if (currentMuted) "1" else "0",
            "PresetNameList" to PRESET,
        )
        Service.CONNECTION_MANAGER -> emptyMap()
    }

    /** Lock held. A subscriber's first event: every variable. */
    private fun initialEvent(service: Service): String = when (service) {
        Service.CONNECTION_MANAGER -> Gena.propertySet(
            listOf("SourceProtocolInfo" to "", "SinkProtocolInfo" to sinkProtocolInfo.joinToString(","), "CurrentConnectionIDs" to "0"),
        )
        else -> Gena.propertySet(listOf("LastChange" to Gena.lastChange(service, vars(service))))
    }

    /** Lock held. Something control points see changed: send it in a moment, with whatever else changes by then. */
    private fun changed() {
        if (flushPending) return
        val t = timer ?: return
        flushPending = true
        try { t.schedule({ flush() }, eventDelayMs, TimeUnit.MILLISECONDS) } catch (_: RejectedExecutionException) { flushPending = false }
    }

    private fun flush(): Unit = synchronized(lock) {
        flushPending = false
        if (http == null) return
        for (service in listOf(Service.AV_TRANSPORT, Service.RENDERING_CONTROL)) {
            val now = vars(service)
            val last = sent[service].orEmpty()
            val diff = now.filter { (k, v) -> last[k] != v }
            sent[service] = now
            if (diff.isEmpty()) continue
            for (sub in subscriptions.values) {
                if (sub.service != service) continue
                if (!sub.initialPending) sub.pending.putAll(diff) // the first event reads every variable as it goes out
                kick(sub)
            }
        }
    }

    /** Lock held. Starts a delivery task for [sub] unless one is running already: it sends what's pending, in order. */
    private fun kick(sub: Subscription) {
        if (sub.busy) return
        val n = notifier ?: return
        val task = Runnable { drain(sub) }
        sub.busy = true
        sub.task = task
        try {
            n.execute(task)
        } catch (_: RejectedExecutionException) {
            // Every thread is waiting on a subscriber and the queue is full: try again as soon as a delivery ends.
            sub.busy = false
            sub.task = null
            starved += sub
        }
    }

    /** Lock held. Drops [sub], and its delivery task if that is still waiting in the queue. */
    private fun forget(sub: Subscription) {
        if (subscriptions[sub.sid] === sub) subscriptions.remove(sub.sid)
        sub.task?.let { notifier?.remove(it) }
        sub.task = null
        sub.busy = false
        starved -= sub
    }

    /**
     * Sends [sub]'s events one at a time until nothing is pending: first every variable, then what changed. Changes
     * made while one is on its way merge into the next, so a slow subscriber falls behind by one event at most.
     */
    private fun drain(sub: Subscription) {
        try {
            synchronized(lock) { if (sub.task != null) sub.task = null } // out of the queue now
            while (true) {
                val body = synchronized(lock) {
                    val live = subscriptions[sub.sid] === sub && sub.expiresAtNanos - System.nanoTime() > 0
                    val next = when {
                        !live -> null
                        sub.initialPending -> initialEvent(sub.service).also { sub.initialPending = false; sub.pending.clear() }
                        sub.pending.isNotEmpty() ->
                            Gena.propertySet(listOf("LastChange" to Gena.lastChange(sub.service, LinkedHashMap(sub.pending)))).also { sub.pending.clear() }
                        else -> null
                    }
                    if (next == null && subscriptions[sub.sid] === sub) sub.busy = false
                    next
                } ?: return
                val seq = sub.seq
                sub.seq = Gena.nextSeq(seq)
                var result = Gena.Delivery.FAILED
                for (cb in sub.callbacks) {
                    result = Gena.notify(cb, sub.sid, seq, body, server)
                    if (result != Gena.Delivery.FAILED) break
                }
                val drop = when (result) {
                    Gena.Delivery.OK -> { sub.failures = 0; false }
                    Gena.Delivery.GONE -> true
                    Gena.Delivery.FAILED -> ++sub.failures >= MAX_FAILURES
                }
                if (drop) {
                    synchronized(lock) { forget(sub) }
                    return
                }
            }
        } finally {
            // A thread is free: give it to the subscribers the full queue turned away.
            synchronized(lock) {
                val waiting = starved.toList()
                starved.clear()
                for (w in waiting) if (subscriptions[w.sid] === w) kick(w)
            }
        }
    }

    private fun subscribe(service: Service, r: HttpRequest): HttpResponse {
        val sid = r.header("sid")
        val callback = r.header("callback")
        val nt = r.header("nt")
        val timeout = Gena.timeout(r.header("timeout"), MIN_TIMEOUT_S, MAX_TIMEOUT_S)
        if (sid != null) { // a renewal
            if (callback != null || nt != null) return HttpResponse.empty(400)
            synchronized(lock) {
                val sub = subscriptions[sid]?.takeIf { it.service == service && it.expiresAtNanos - System.nanoTime() > 0 }
                    ?: return HttpResponse.empty(412)
                sub.expiresAtNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeout.toLong())
            }
            return HttpResponse(200, subscribeHeaders(sid, timeout))
        }
        if (nt != "upnp:event" || callback == null) return HttpResponse.empty(412)
        // Events go back to the subscriber's own address unless the app allows others (allowCallbacksToOtherHosts).
        val callbacks = Callback.parseHeader(callback).filter { Callback.allowed(it, r.remote, allowCallbacksToOtherHosts) }
        if (callbacks.isEmpty()) return HttpResponse.empty(412)
        val newSid = "uuid:${UUID.randomUUID()}"
        val sub = Subscription(newSid, service, callbacks, System.nanoTime() + TimeUnit.SECONDS.toNanos(timeout.toLong()))
        // The first event goes out once the SID has: a subscriber can't match an event to a SID it hasn't seen.
        return HttpResponse(200, subscribeHeaders(newSid, timeout), after = {
            synchronized(lock) {
                if (http != null) {
                    while (subscriptions.size >= maxSubscriptions.coerceAtLeast(1)) forget(subscriptions.values.first())
                    subscriptions[newSid] = sub
                    kick(sub)
                }
            }
        })
    }

    private fun unsubscribe(service: Service, r: HttpRequest): HttpResponse {
        val sid = r.header("sid") ?: return HttpResponse.empty(412)
        if (r.header("callback") != null || r.header("nt") != null) return HttpResponse.empty(400)
        synchronized(lock) {
            val sub = subscriptions[sid]?.takeIf { it.service == service } ?: return HttpResponse.empty(412)
            forget(sub)
        }
        return HttpResponse.empty(200)
    }

    private fun subscribeHeaders(sid: String, timeout: Int) = listOf("SERVER" to server, "SID" to sid, "TIMEOUT" to "Second-$timeout")

    private fun expire(): Unit = synchronized(lock) {
        val now = System.nanoTime()
        subscriptions.values.filter { it.expiresAtNanos - now <= 0 }.forEach(::forget)
    }

    /** Subscriptions alive now, for tests. */
    internal val subscriptionCount: Int get() = synchronized(lock) { subscriptions.size }

    /** The renderer's constants, and [deviceUuid]. */
    public companion object {
        /** The UPnP device type the renderer is. */
        public const val DEVICE_TYPE: String = "urn:schemas-upnp-org:device:MediaRenderer:1"

        /** The port SSDP listens on. */
        public const val SSDP_PORT: Int = 1900

        /** What the renderer says it plays by default: common audio, video and picture types over HTTP. */
        public val DEFAULT_SINK_PROTOCOL_INFO: List<String> = listOf(
            "audio/mpeg", "audio/mp4", "audio/aac", "audio/x-aac", "audio/flac", "audio/x-flac", "audio/ogg",
            "audio/opus", "audio/wav", "audio/x-wav", "audio/webm", "video/mp4", "video/webm", "video/x-matroska",
            "video/quicktime", "video/mp2t", "video/mpeg", "application/vnd.apple.mpegurl", "application/x-mpegurl",
            "application/dash+xml", "image/jpeg", "image/png", "image/gif", "image/webp",
        ).map { "http-get:*:$it:*" }

        /**
         * A device UUID made from [seed], the same every time for the same seed: an app-generated ID it keeps, for
         * example. Don't use a serial number or a MAC address: the UUID is visible to everyone on the network.
         */
        public fun deviceUuid(seed: String): String = UUID.nameUUIDFromBytes("avtransport:$seed".toByteArray(Charsets.UTF_8)).toString()

        internal const val MIN_TIMEOUT_S = 30
        internal const val MAX_TIMEOUT_S = 1800
        internal const val MAX_FAILURES = 3
        internal const val NOTIFY_THREADS = 8
        internal const val PRESET = "FactoryDefaults"

        /** UPnP's "not implemented" for an i4 counter. */
        internal const val NOT_IMPLEMENTED_I4 = "2147483647"
        private val UUID_TOKEN = Regex("[A-Za-z0-9._-]{1,64}")

        private fun token(value: String?, fallback: String): String =
            value?.replace(Regex("[^A-Za-z0-9._/+-]"), "")?.takeIf { it.isNotEmpty() && !it.startsWith("/") } ?: fallback

        private fun hostLiteral(address: InetAddress): String =
            if (address is Inet6Address) "[${address.hostAddress.substringBefore('%')}]" else address.hostAddress
    }
}

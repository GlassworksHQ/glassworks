/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.testing

import android.content.Context
import android.view.View
import dev.glassworks.shard.Claim
import dev.glassworks.shard.HomeAssistantImage
import dev.glassworks.shard.HomeAssistantMedia
import dev.glassworks.shard.Overlay
import dev.glassworks.shard.OverlayHost
import dev.glassworks.shard.OverlayOptions
import dev.glassworks.shard.PanelVolume
import dev.glassworks.shard.Peer
import dev.glassworks.shard.PeerDirectory
import dev.glassworks.shard.Screensaver
import dev.glassworks.shard.ScreensaverHost
import dev.glassworks.shard.SecretStore
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingsHost
import dev.glassworks.shard.Words
import java.io.IOException
import java.io.OutputStream

/** A [SecretStore] in memory. */
public class FakeSecretStore : SecretStore {
    /** What's stored, by key. A test may put secrets here before the shard starts. */
    public val values: MutableMap<String, String> = LinkedHashMap()

    /** While false, [put] refuses, as a panel whose key store is out does. */
    public var canSeal: Boolean = true

    /** The secret under [key], or null. */
    override fun get(key: String): String? = synchronized(values) { values[key] }

    /** Stores it, unless [canSeal] is false. */
    override fun put(key: String, value: String): Boolean = synchronized(values) {
        if (canSeal) values[key] = value
        canSeal
    }

    /** Removes it. */
    override fun remove(key: String) {
        synchronized(values) { values.remove(key) }
    }
}

/**
 * [Words] for tests: a key in [messages] gives its message with `{name}` arguments filled in; any other key comes back
 * as itself, followed by its arguments, so a test can assert which message the shard asked for.
 */
public class FakeWords : Words {
    /** The language; [FakeShardContext.languageChanged] sets it. */
    override var language: String = "en"

    /** Messages by key. Only `{name}` arguments are filled in: no plurals or selects. */
    public val messages: MutableMap<String, String> = LinkedHashMap()

    /** The message for [key], or the key and its arguments. */
    override fun invoke(key: String, vararg args: Pair<String, Any?>): String {
        val message = messages[key] ?: return if (args.isEmpty()) key else key + args.joinToString(prefix = "(", postfix = ")") {
            "${it.first}=${it.second}"
        }
        return args.fold(message) { text, (name, value) -> text.replace("{$name}", value.toString()) }
    }
}

/** A [Claim] that's free unless a test says it isn't. */
public class FakeClaim : Claim {
    /** While false, [take] refuses, as a busy speaker or microphone does. Safe to set from any thread. */
    @Volatile public var available: Boolean = true

    /** How many times the shard took it. */
    @Volatile public var takes: Int = 0
        private set

    /** Whether the shard holds it. Safe to read from any thread. */
    @Volatile override var isHeld: Boolean = false
        private set

    /** Takes it when [available]. */
    override fun take(): Boolean = synchronized(this) {
        if (isHeld) return true
        if (!available) return false
        takes++
        isHeld = true
        true
    }

    /** Lets it go. */
    override fun release() {
        synchronized(this) { isHeld = false }
    }
}

/** A [PanelVolume] that records each change. */
public class FakePanelVolume : PanelVolume {
    /** The level, 0 to 1. [FakeShardContext.volumeChanged] sets it as the panel would. */
    override var level: Float = 0.5f
        internal set

    /** What the shard did, in order: `set 0.4`, `up`, `down`. */
    public val changes: MutableList<String> = ArrayList()

    /** Sets the level, clamped to 0 to 1. */
    override fun set(level: Float) {
        synchronized(this) {
            this.level = level.coerceIn(0f, 1f)
            changes += "set $level"
        }
    }

    /** A tenth up. */
    override fun stepUp() {
        synchronized(this) {
            level = (level + 0.1f).coerceAtMost(1f)
            changes += "up"
        }
    }

    /** A tenth down. */
    override fun stepDown() {
        synchronized(this) {
            level = (level - 0.1f).coerceAtLeast(0f)
            changes += "down"
        }
    }
}

/**
 * One overlay the shard showed on a [FakeOverlayHost].
 *
 * @property title The title, for [OverlayHost.showText]; null for a view.
 * @property message The message, for [OverlayHost.showText]; null for a view.
 */
public class FakeOverlay internal constructor(
    public val title: String?,
    public val message: String?,
    view: View?,
    options: OverlayOptions,
) : Overlay {
    /** The view it shows now, for [OverlayHost.show]; null for text. */
    public var view: View? = view
        private set

    /** The options it shows with now. */
    public var options: OverlayOptions = options
        private set

    /** Whether it's still up. */
    override var isShowing: Boolean = true
        private set

    /** Replaces the view and options, until dismissed. */
    override fun update(view: View, options: OverlayOptions) {
        if (!isShowing) return
        this.view = view
        this.options = options
    }

    /** Takes it down, and runs its `onDismissed` once. */
    override fun dismiss() {
        if (!isShowing) return
        isShowing = false
        options.onDismissed()
    }
}

/** An [OverlayHost] that keeps every overlay shown, the newest replacing the one before, as the panel does. */
public class FakeOverlayHost : OverlayHost {
    /** Every overlay the shard showed, in order. */
    public val shown: MutableList<FakeOverlay> = ArrayList()

    /** The one up now, or null. */
    public val current: FakeOverlay? get() = shown.lastOrNull()?.takeIf { it.isShowing }

    /** Shows [view], replacing the previous overlay. */
    override fun show(view: View, options: OverlayOptions): Overlay = add(FakeOverlay(null, null, view, options))

    /** Shows a title and message, replacing the previous overlay. */
    override fun showText(title: String, message: String, options: OverlayOptions): Overlay =
        add(FakeOverlay(title, message, null, options))

    private fun add(overlay: FakeOverlay): Overlay {
        current?.dismiss()
        shown += overlay
        return overlay
    }
}

/** A [ScreensaverHost] that keeps the shard's [Screensaver], for a test to show and hide. */
public class FakeScreensaverHost : ScreensaverHost {
    /** The screensaver the shard registered, or null. */
    public var registered: Screensaver? = null
        private set

    /** The view it showed, while it's up. */
    public var showing: View? = null
        private set

    /** Keeps [screensaver]. A second registration fails, as on the panel. */
    override fun register(screensaver: Screensaver) {
        check(registered == null) { "a shard registers one screensaver, once" }
        registered = screensaver
    }

    /** Shows the registered screensaver with [context] and [media], as the panel does when it's idle. */
    public fun show(context: Context, media: HomeAssistantMedia = FakeHomeAssistantMedia()): View {
        val screensaver = checkNotNull(registered) { "the shard registered no screensaver" }
        check(showing == null) { "it's already showing" }
        return screensaver.create(context, media).also { showing = it }
    }

    /** Hides it, as the panel does on a touch or when the shard stops. */
    public fun hide() {
        if (showing == null) return
        showing = null
        registered?.onHidden()
    }
}

/**
 * [HomeAssistantMedia] from images a test adds: [add] puts an image in a folder, and [copy] writes its bytes.
 */
public class FakeHomeAssistantMedia : HomeAssistantMedia {
    private val folders = LinkedHashMap<String, MutableList<Pair<HomeAssistantImage, ByteArray>>>()
    private var listing: Set<String> = emptySet()

    /** Every call, in order: `list <folder>`, `copy <id>`. */
    public val calls: MutableList<String> = ArrayList()

    /** While false, [copy] fails, as an unreachable Home Assistant does. */
    public var reachable: Boolean = true

    /** Adds an image titled [title] to [folder] (empty: My media), with [bytes] as its content. */
    public fun add(folder: String, title: String, bytes: ByteArray) {
        synchronized(folders) {
            val images = folders.getOrPut(folder) { ArrayList() }
            images += HomeAssistantImage("$folder#${images.size}", title) to bytes
        }
    }

    /**
     * The images in [folderId]; empty for an unknown folder or while unreachable. As on the panel, a new listing replaces
     * the last: only its images can be copied.
     */
    override fun list(folderId: String): List<HomeAssistantImage> = synchronized(folders) {
        calls += "list $folderId"
        listing = emptySet()
        if (!reachable) return emptyList()
        val images = folders[folderId].orEmpty().map { it.first }
        listing = images.mapTo(HashSet()) { it.id }
        images
    }

    /** Writes the image's bytes to [destination]; fails for an image not in the latest listing. */
    override fun copy(id: String, destination: OutputStream): Boolean {
        val bytes = synchronized(folders) {
            calls += "copy $id"
            if (!reachable || id !in listing) return false
            folders.values.flatten().firstOrNull { it.first.id == id }?.second
        } ?: return false
        destination.write(bytes)
        return true
    }
}

/** A [SettingsHost] that keeps each section the shard showed. */
public class FakeSettingsHost : SettingsHost {
    /** Every section, in order. Safe to read while the shard shows another from its own thread. */
    public val sections: MutableList<List<Setting>> = java.util.concurrent.CopyOnWriteArrayList()

    /** The section showing now: the last one. */
    public val current: List<Setting> get() = sections.lastOrNull().orEmpty()

    /** Keeps [items]. */
    override fun show(items: List<Setting>) {
        sections += items
    }

    /**
     * A button's progress or result, as its row shows it.
     *
     * @property fraction How far it's got, 0 to 1, or null for "working" with no telling; null once it's finished.
     * @property result The line it finished with, or null while it works.
     * @property ok False when it finished with a problem.
     */
    public class Line(public val fraction: Float?, public val result: String?, public val ok: Boolean)

    /** What each button's row says now, by its key ([progress], [finished]). */
    public val lines: MutableMap<String, Line> = java.util.concurrent.ConcurrentHashMap()

    /** Records the progress in [lines]. */
    override fun progress(key: String, fraction: Float?) {
        lines[key] = Line(fraction, null, true)
    }

    /** Records the result in [lines]. */
    override fun finished(key: String, result: String, ok: Boolean) {
        lines[key] = Line(null, result, ok)
    }
}

/**
 * A [PeerDirectory] for tests: [values] are the peer values other panels running the same shard publish, as Home
 * Assistant would list them.
 *
 * @property prefix What a published value starts with: `<shard id>-peer/`.
 */
public class FakePeerDirectory(override val prefix: String) : PeerDirectory {
    /** The published values, each starting with [prefix], in the order [list] gives them. */
    public val values: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()

    /** While false, [list] throws an [IOException], as when Home Assistant can't be asked just now. */
    @Volatile public var reachable: Boolean = true

    /** How many times the shard asked. */
    public val asks: Int get() = askCount.get()

    private val askCount = java.util.concurrent.atomic.AtomicInteger()

    /** The [values], or an [IOException] while not [reachable]. */
    override fun list(): List<Peer> {
        askCount.incrementAndGet()
        if (!reachable) throw IOException("Home Assistant didn't answer")
        return values.map { Peer(it) }
    }
}

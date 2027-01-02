/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import dev.glassworks.immich.ImmichClient
import dev.glassworks.immich.ImmichException
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.ShardStatus
import dev.glassworks.shard.Words

/** The settings' keys, as the prefs and secrets hold them. */
internal object PhotoKeys {
    const val SOURCE = "source"
    const val FOLDER = "folder"
    const val IMMICH_URL = "immich_url"
    const val IMMICH_KEY = "immich_key"
    const val IMMICH_ALBUM = "immich_album"
    const val INTERVAL = "interval"
    const val CLOCK = "clock"
    const val VIDEOS = "videos"
    const val NIGHT = "night"
    const val NIGHT_AUTO = "night_auto"
    /** The button that connects to Immich again. */
    const val REFRESH = "immich_refresh"

    const val HA = "ha"
    const val IMMICH = "immich"
    const val NONE = "none"

    /** A source the shard knows: Home Assistant unless another is chosen (1.0's "This panel" reads as Home Assistant). */
    fun source(saved: String?): String = if (saved == IMMICH || saved == NONE) saved else HA
}

/**
 * The Photos section: the source, then its own rows, then the interval and the clock. For Immich: the address, the API
 * key (write-only, in the shard's secrets), what the connection says, and the album, a choice of the albums the server
 * listed. Before a connection there's no choice, only a line saying what's missing. Only Immich has videos. No photos has no rows of its own: the
 * clock is all it shows. Night mode is last for every source. It's a switch in Home Assistant too
 * ([PhotosShard.entities]): when it's night is for an automation to say, so the shard has no schedule. On a panel with a
 * [lightSensor], a dark room can turn it on too. Drawn again whenever the source, the connection or the language changes.
 */
internal fun photoSettings(words: Words, source: String, immich: ImmichSource.Status?, lightSensor: Boolean): List<Setting> {
    val rows = ArrayList<Setting>()
    rows += Setting.Choice(PhotoKeys.SOURCE, words("photos.source"), "", listOf(
        Setting.Option(PhotoKeys.HA, words("photos.ha")),
        Setting.Option(PhotoKeys.IMMICH, words("photos.immich")),
        Setting.Option(PhotoKeys.NONE, words("photos.none")),
    ), PhotoKeys.HA, SettingEntity.NONE)
    if (source == PhotoKeys.NONE) {
        rows += Setting.Note(words("photos.noneHint"))
        rows += night(words, lightSensor)
        return rows
    }
    if (source == PhotoKeys.IMMICH) {
        rows += Setting.Text(PhotoKeys.IMMICH_URL, words("photos.immichUrl"), words("photos.immichUrlHint"), "", SettingEntity.NONE)
        rows += Setting.Password(PhotoKeys.IMMICH_KEY, words("photos.immichKey"))
        rows += Setting.Note(words("photos.immichKeyHint", "permissions" to ImmichClient.PERMISSIONS.joinToString(", ")))
        rows += immichStatus(words, immich)
    } else {
        rows += Setting.Text(PhotoKeys.FOLDER, words("photos.folder"), "", "", SettingEntity.NONE)
        rows += Setting.Note(words("photos.hint"))
    }
    rows += Setting.Number(PhotoKeys.INTERVAL, words("photos.interval"), "", 10f, 600f, 10f, "s", 60f, SettingEntity.NONE)
    if (source == PhotoKeys.IMMICH) rows += Setting.Switch(PhotoKeys.VIDEOS, words("photos.videos"), words("photos.videosHint"), false, SettingEntity.NONE)
    rows += Setting.Switch(PhotoKeys.CLOCK, words("photos.clock"), "", true, SettingEntity.NONE)
    rows += night(words, lightSensor)
    return rows
}

private fun night(words: Words, lightSensor: Boolean): List<Setting> = listOfNotNull(
    Setting.Switch(PhotoKeys.NIGHT, words("photos.night"), words("photos.nightHint"), false, SettingEntity.NONE),
    if (lightSensor) Setting.Switch(PhotoKeys.NIGHT_AUTO, words("photos.nightAuto"), words("photos.nightAutoHint"), false, SettingEntity.NONE) else null,
)

/**
 * The shard's status line on the Shards page (#2492): where its photos come from, and for Immich, what the connection
 * says, in the same words as the settings. Without an [album] chosen there's nothing to show yet, connected or not.
 */
internal fun photoStatus(words: Words, source: String, immich: ImmichSource.Status?, album: Boolean = true): Pair<String, ShardStatus.State> =
    if (source == PhotoKeys.NONE) words("photos.statusNone") to ShardStatus.State.OK
    else if (source != PhotoKeys.IMMICH) words("photos.statusHa") to ShardStatus.State.OK
    else when (immich) {
        null -> words("photos.connecting") to ShardStatus.State.WORKING
        is ImmichSource.Status.Connected -> when {
            album -> words("photos.connected", "version" to immich.version.toString()) to ShardStatus.State.OK
            immich.albums.isEmpty() -> words("photos.noAlbums") to ShardStatus.State.PROBLEM
            else -> words("photos.chooseAlbum") to ShardStatus.State.PROBLEM
        }
        ImmichSource.Status.NotSet -> words("photos.connectFirst") to ShardStatus.State.PROBLEM
        else -> immichProblem(words, immich) to ShardStatus.State.PROBLEM
    }

/** Why Immich can't be used, for a status that isn't connected or connecting. */
internal fun immichProblem(words: Words, status: ImmichSource.Status): String = when (status) {
    ImmichSource.Status.NotSet -> words("photos.connectFirst")
    ImmichSource.Status.BadAddress -> words("photos.errAddress")
    is ImmichSource.Status.Failed -> when (status.reason) {
        ImmichException.Reason.UNREACHABLE -> words("photos.errUnreachable")
        ImmichException.Reason.NOT_IMMICH -> words("photos.errNotImmich")
        ImmichException.Reason.TOO_OLD -> words("photos.errTooOld", "version" to (status.version?.toString() ?: "?"),
            "minimum" to ImmichClient.MIN_VERSION.toString())
        ImmichException.Reason.BAD_KEY -> words("photos.errKey")
        ImmichException.Reason.MISSING_PERMISSION ->
            words("photos.errPermission", "permissions" to ImmichClient.PERMISSIONS.joinToString(", "))
        else -> words("photos.errOther")
    }
    else -> words("photos.errOther")
}

/** What the connection says, and the album choice once there's one. */
private fun immichStatus(words: Words, status: ImmichSource.Status?): List<Setting> = when (status) {
    null -> listOf(Setting.Note(words("photos.connecting")))
    ImmichSource.Status.NotSet, ImmichSource.Status.BadAddress -> listOf(Setting.Note(immichProblem(words, status)))
    is ImmichSource.Status.Failed -> listOf(Setting.Note(immichProblem(words, status)),
        Setting.Button(PhotoKeys.REFRESH, words("photos.retry"), words("photos.retryHint"), words("photos.retryNow")))
    is ImmichSource.Status.Connected -> buildList {
        add(Setting.Note(words("photos.connected", "version" to status.version.toString())))
        if (status.plainHttp) add(Setting.Note(words("photos.plainHttp")))
        if (status.albums.isEmpty()) add(Setting.Note(words("photos.noAlbums")))
        else add(Setting.Choice(PhotoKeys.IMMICH_ALBUM, words("photos.album"), "",
            listOf(Setting.Option("", words("photos.chooseAlbum"))) + status.albums.map { Setting.Option(it.id, it.name.ifBlank { it.id }) },
            "", SettingEntity.NONE))
        add(Setting.Button(PhotoKeys.REFRESH, words("photos.refresh"), words("photos.refreshHint"), words("photos.refreshNow")))
    }
}

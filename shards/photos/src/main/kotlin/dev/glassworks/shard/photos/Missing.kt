/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.photos

import dev.glassworks.immich.ImmichException
import dev.glassworks.immich.ImmichVersion
import dev.glassworks.shard.Words

/** Why there's no next photo. Each has its own line on the screen ([text]), which says what to do about it. */
internal sealed interface Missing {
    /** Home Assistant lists nothing in the folder. */
    object NoneInFolder : Missing
    /** Home Assistant can't be asked now: its list is empty then too. */
    object NoHomeAssistant : Missing
    /** The panel has no network at all. */
    object Offline : Missing
    /** Immich has no address or key yet, or no album is chosen, or there's nothing in it. */
    object NotSet : Missing
    object NoAlbum : Missing
    object EmptyAlbum : Missing
    /** Immich's address isn't one Photos uses. */
    object BadAddress : Missing
    /** Immich refused or didn't answer. */
    class Immich(val reason: ImmichException.Reason) : Missing
    /** This one picture didn't come, or can't be shown: the next may. */
    object Broken : Missing

    /** Whether another picture is worth a try right away. */
    val skips: Boolean get() = this === Broken

    fun text(words: Words, fromImmich: Boolean): String = when (this) {
        NoneInFolder -> words("photos.missingFolder")
        NoHomeAssistant -> words("photos.missingHa")
        Offline -> words("photos.missingNetwork")
        NotSet -> words("photos.missingSetup")
        NoAlbum -> words("photos.missingAlbum")
        EmptyAlbum -> words("photos.missingInAlbum")
        BadAddress -> immichProblem(words, ImmichSource.Status.BadAddress)
        is Immich -> if (reason == ImmichException.Reason.NOT_FOUND) words("photos.missingAlbum") else immichProblem(words, ImmichSource.Status.Failed(reason, null as ImmichVersion?))
        Broken -> words(if (fromImmich) "photos.brokenImmich" else "photos.broken")
    }
}

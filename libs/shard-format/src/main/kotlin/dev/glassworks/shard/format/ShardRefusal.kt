/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.format

import java.io.IOException

/**
 * Why a shard package was refused: when it's read ([ShardPackage.open]), written ([ShardPackageWriter]), or checked
 * against a panel ([ShardPackage.installableOn]). The message is a short English reason for authors and logs. The
 * panel words it for its owner from [kind], in their language.
 */
public class ShardRefusal(
    /** Which rule the package broke. */
    public val kind: Kind,
    message: String,
) : IOException(message) {
    /** The kinds of refusal, stable across releases, so a panel can word each one. */
    public enum class Kind {
        /** Not a zip, or a zip a package never is (Zip64, split, links, directories, encryption). */
        ZIP,

        /** A file the layout doesn't allow, a path outside it, or a required file missing. */
        LAYOUT,

        /** A file, or the whole package, over its size cap. */
        TOO_LARGE,

        /** SIGNATURE is missing or malformed, a signature doesn't verify, or a file doesn't match its hash. */
        SIGNATURE,

        /** Signed by a key other than the one the panel expected (an update from another publisher). */
        WRONG_KEY,

        /** manifest.json is malformed or breaks a rule. */
        MANIFEST,

        /** A words file is malformed, or a message isn't in the catalog subset. */
        WORDS,

        /** icon.svg isn't an SVG image. */
        ICON,

        /** The shard ships native libraries but not for this panel's ABI, or `abis` disagrees with `lib/`. */
        ABI,

        /** The shard needs a newer SDK `apiVersion` than this panel has. */
        API_VERSION,

        /** The shard needs a newer Glassworks than this panel runs (`minApp`). */
        APP_VERSION,

        /** The shard needs a newer Android than this panel runs (`minSdk`). */
        ANDROID_VERSION,

        /** An update that isn't a newer version than the one installed. */
        NOT_NEWER,
    }
}

internal fun refuse(kind: ShardRefusal.Kind, message: String): Nothing = throw ShardRefusal(kind, message)

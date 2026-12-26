/* SPDX-License-Identifier: MIT */

package dev.glassworks.archive

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * A zip's central directory, read by hand: [java.util.zip.ZipFile] doesn't say whether an entry is a link, and quietly
 * accepts archives a signed package never is. Shared by shard packages and the panel's frame bundles
 * (`FrameBundleZip` in the core), so both refuse the same zips the same way.
 *
 * [read] refuses Zip64, a split archive, a directory that doesn't add up, and a name that isn't printable ASCII.
 * What an entry may be (a regular file, stored or deflated, not encrypted) is each format's own rule; [Entry] has
 * what they need to decide.
 */
public object ZipListing {
    /** Why [read] refused a zip. Each format words it for its own readers. */
    public enum class Reason {
        /** No end-of-central-directory record: not a zip, or a truncated one. */
        NOT_A_ZIP,

        /** The file is larger than the caller allows. */
        TOO_LARGE,

        /** A multi-disk (split) archive. */
        SPLIT,

        /** A Zip64 archive, which no signed package needs. */
        ZIP64,

        /** More entries than the caller allows. */
        TOO_MANY_ENTRIES,

        /** The central directory's offsets, sizes or records are inconsistent. */
        BAD_DIRECTORY,

        /** An entry's name is empty or has a byte outside printable ASCII (0x21 to 0x7e). */
        NAME_NOT_ASCII,
    }

    /** [read]'s refusal: [reason] says which rule, the message says it in English. */
    public class Refused(
        /** Which rule the zip broke. */
        public val reason: Reason,
        message: String,
    ) : IOException(message)

    /**
     * One entry as the central directory has it.
     *
     * @property name The entry's name, printable ASCII.
     * @property flags The general purpose bit flags.
     * @property method The compression method: 0 stored, 8 deflated.
     * @property size The uncompressed size the directory records.
     * @property unixMode The mode a Unix zip tool records (`st_mode`), or null when the zip wasn't made on Unix.
     * @property dosAttributes The low byte of the external attributes: the MS-DOS attribute bits.
     */
    public class Entry(
        public val name: String,
        public val flags: Int,
        public val method: Int,
        public val size: Long,
        public val unixMode: Int?,
        public val dosAttributes: Int,
    ) {
        /** A directory entry: a name ending in `/`, the MS-DOS directory bit, or a Unix directory mode. */
        public val isDirectory: Boolean
            get() = name.endsWith("/") || dosAttributes and DOS_DIRECTORY != 0 || unixMode?.and(S_IFMT) == S_IFDIR

        /** A symbolic link, as a Unix zip tool records one. */
        public val isLink: Boolean get() = unixMode?.and(S_IFMT) == S_IFLNK

        /** A regular file: no Unix file type, or a regular one, and not a directory. */
        public val isRegularFile: Boolean
            get() = !isDirectory && unixMode?.and(S_IFMT).let { it == null || it == 0 || it == S_IFREG }

        /** Encrypted (general purpose flag bit 0). */
        public val isEncrypted: Boolean get() = flags and FLAG_ENCRYPTED != 0

        /** Stored or deflated, the two methods [java.util.zip.ZipFile] reads. */
        public val isStoredOrDeflated: Boolean get() = method == STORED || method == DEFLATED
    }

    /**
     * Every entry in [zip]'s central directory, in order. Refuses a file over [maxBytes] and more than [maxEntries]
     * entries before reading the directory. Throws [Refused], or another [IOException] for the disk.
     */
    public fun read(zip: File, maxBytes: Long, maxEntries: Int): List<Entry> = RandomAccessFile(zip, "r").use { f ->
        val len = f.length()
        if (len < EOCD_SIZE) throw Refused(Reason.NOT_A_ZIP, "not a zip")
        if (len > maxBytes) throw Refused(Reason.TOO_LARGE, "the zip is too large")
        val tailLen = minOf(len, EOCD_SIZE + 0xFFFFL).toInt()
        val tail = ByteArray(tailLen)
        f.seek(len - tailLen)
        f.readFully(tail)
        val at = (tailLen - EOCD_SIZE downTo 0).firstOrNull { i ->
            le32(tail, i) == EOCD_SIG && i + EOCD_SIZE + le16(tail, i + 20) == tailLen
        } ?: throw Refused(Reason.NOT_A_ZIP, "not a zip")
        val count = le16(tail, at + 10)
        val cdSize = le32(tail, at + 12)
        val cdOffset = le32(tail, at + 16)
        if (le16(tail, at + 4) != 0 || le16(tail, at + 6) != 0 || le16(tail, at + 8) != count) throw Refused(Reason.SPLIT, "a split zip")
        if (count == 0xFFFF || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) throw Refused(Reason.ZIP64, "a Zip64 zip")
        if (count > maxEntries) throw Refused(Reason.TOO_MANY_ENTRIES, "more entries than the zip may have")
        val eocdAt = len - tailLen + at
        if (cdOffset + cdSize != eocdAt || cdSize > Int.MAX_VALUE) throw Refused(Reason.BAD_DIRECTORY, BAD)
        val cd = ByteArray(cdSize.toInt())
        f.seek(cdOffset)
        f.readFully(cd)
        var p = 0
        val entries = List(count) {
            if (cd.size - p < CDH_SIZE || le32(cd, p) != CDH_SIG) throw Refused(Reason.BAD_DIRECTORY, BAD)
            val madeBy = le16(cd, p + 4)
            val flags = le16(cd, p + 8)
            val method = le16(cd, p + 10)
            val size = le32(cd, p + 24)
            val nameLen = le16(cd, p + 28)
            val extraLen = le16(cd, p + 30)
            val commentLen = le16(cd, p + 32)
            val external = le32(cd, p + 38)
            val recordSize = CDH_SIZE + nameLen + extraLen + commentLen
            if (recordSize > cd.size - p) throw Refused(Reason.BAD_DIRECTORY, BAD)
            val raw = cd.copyOfRange(p + CDH_SIZE, p + CDH_SIZE + nameLen)
            if (raw.isEmpty() || raw.any { it < 0x21 || it > 0x7e }) throw Refused(Reason.NAME_NOT_ASCII, "an entry name that isn't plain ASCII")
            p += recordSize
            Entry(
                String(raw, Charsets.US_ASCII), flags, method, size,
                unixMode = if (madeBy ushr 8 == HOST_UNIX) (external ushr 16).toInt() else null,
                dosAttributes = (external and 0xFF).toInt(),
            )
        }
        // Only the optional central directory digital signature may follow the file headers (APPNOTE 4.3.12).
        val left = cd.size - p
        if (left != 0 && (left < 6 || le32(cd, p) != DIGITAL_SIGNATURE || le16(cd, p + 4) != left - 6)) {
            throw Refused(Reason.BAD_DIRECTORY, BAD)
        }
        entries
    }

    private const val BAD = "the zip's directory doesn't add up"

    private fun le16(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
    private fun le32(b: ByteArray, i: Int): Long = (le16(b, i).toLong()) or (le16(b, i + 2).toLong() shl 16)

    private const val EOCD_SIG = 0x06054b50L
    private const val EOCD_SIZE = 22
    private const val CDH_SIG = 0x02014b50L
    private const val CDH_SIZE = 46
    private const val DIGITAL_SIGNATURE = 0x05054b50L
    private const val HOST_UNIX = 3
    private const val S_IFMT = 0xF000
    private const val S_IFREG = 0x8000
    private const val S_IFDIR = 0x4000
    private const val S_IFLNK = 0xA000
    private const val DOS_DIRECTORY = 0x10
    private const val FLAG_ENCRYPTED = 1
    private const val STORED = 0
    private const val DEFLATED = 8
}

package dev.turnzen.app.ui.common

import java.io.File
import java.security.MessageDigest
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds

/**
 * What a server said about a picture that may still be the one kept: the validators it sent
 * with it (`ETag`, `Last-Modified`) let a later request ask "only if it changed".
 */
internal data class IconValidators(
    val etag: String? = null,
    val lastModified: String? = null,
) {
    val isEmpty: Boolean get() = etag == null && lastModified == null
}

/** One request for a picture, conditional when [IconValidators] are given. */
internal sealed interface IconFetch {
    /** 304: the kept picture is still the current one; nothing was downloaded. */
    data object NotModified : IconFetch

    data class Fetched(
        val bytes: ByteArray,
        val validators: IconValidators,
    ) : IconFetch

    data object Failed : IconFetch
}

/**
 * The downloaded pictures in the app's cache directory, one file per URL (named by its hash),
 * with a small `.meta` file beside it: the server's validators and when the picture was last
 * checked.
 *
 * A picture checked within [checkAfter] is used without asking. An older one is not thrown
 * away: the server is asked whether the picture changed (`If-None-Match` /
 * `If-Modified-Since`), and a 304 answer keeps the file for another [checkAfter] at the cost
 * of a request with no body. Only a changed picture, or a server that sends no validators,
 * is downloaded again. If the request fails, the old file still serves.
 *
 * The picture file's own date is when it was last needed, and [forget] deletes those not
 * needed for [forgetAfter]: an opponent from a game long finished does not keep a file.
 *
 * Pure JVM (files only, the request passed in), so it is tested without a device.
 */
internal class IconFiles(
    private val dir: File,
    private val checkAfter: Duration = 7.days,
    private val forgetAfter: Duration = 28.days,
    private val now: () -> Long = System::currentTimeMillis,
    private val fetch: (url: String, validators: IconValidators) -> IconFetch,
) {
    /** The picture's bytes, or null if none can be had; [usable] rejects a file that does not decode. */
    fun bytes(
        url: String,
        usable: (ByteArray) -> Boolean,
    ): ByteArray? {
        val file = File(dir, fileName(url))
        val stored = if (file.isFile) runCatching { file.readBytes() }.getOrNull()?.takeIf(usable) else null
        if (stored == null) return fetched(file, url, usable, null, IconValidators())
        val meta = readMeta(file)
        // The picture's date now becomes when it was needed: a check time read from it is kept first.
        if (meta.fromPictureDate) writeMeta(file, meta.validators, meta.checkedAt)
        file.setLastModified(now())
        if ((now() - meta.checkedAt).milliseconds < checkAfter) return stored
        return fetched(file, url, usable, stored, meta.validators)
    }

    /**
     * Deletes the pictures not needed for [forgetAfter], with what lies beside them, and any
     * `.meta` or `.part` left without its picture. Run before the first [bytes] of a process.
     */
    fun forget() {
        val files = dir.listFiles() ?: return
        val stale = now() - forgetAfter.inWholeMilliseconds
        val pictures = files.filter { "." !in it.name }
        for (picture in pictures) {
            if (picture.lastModified() < stale) {
                picture.delete()
                metaFile(picture).delete()
            }
        }
        for (file in files) {
            val picture = File(dir, file.name.substringBefore('.'))
            if ("." in file.name && !picture.isFile) file.delete()
        }
    }

    private fun fetched(
        file: File,
        url: String,
        usable: (ByteArray) -> Boolean,
        stored: ByteArray?,
        validators: IconValidators,
    ): ByteArray? =
        when (val answer = fetch(url, validators)) {
            IconFetch.NotModified -> {
                if (stored != null) writeMeta(file, validators)
                stored
            }

            is IconFetch.Fetched -> {
                if (usable(answer.bytes)) {
                    store(file, answer.bytes, answer.validators)
                    answer.bytes
                } else {
                    stored
                }
            }

            IconFetch.Failed -> {
                stored
            }
        }

    private fun metaFile(file: File) = File(file.parentFile, "${file.name}.meta")

    private class Meta(
        val validators: IconValidators,
        val checkedAt: Long,
        val fromPictureDate: Boolean,
    )

    /**
     * Three lines: the ETag, Last-Modified (empty for one the server did not send) and when
     * the picture was last checked, in epoch milliseconds. A file from before the third line
     * was kept, or none at all, counts the picture's own date as the check, as it then was.
     */
    private fun readMeta(file: File): Meta {
        val lines = runCatching { metaFile(file).readLines() }.getOrDefault(emptyList())
        val checkedAt = lines.getOrNull(2)?.toLongOrNull()
        return Meta(
            IconValidators(lines.getOrNull(0)?.ifEmpty { null }, lines.getOrNull(1)?.ifEmpty { null }),
            checkedAt ?: file.lastModified(),
            fromPictureDate = checkedAt == null,
        )
    }

    private fun writeMeta(
        file: File,
        validators: IconValidators,
        checkedAt: Long = now(),
    ) {
        runCatching {
            metaFile(file).writeText("${validators.etag.orEmpty()}\n${validators.lastModified.orEmpty()}\n$checkedAt\n")
        }
    }

    /**
     * The picture is written beside the target and renamed into place, so a reader never sees
     * half a file; the validators after it, so a stop between the two leaves old validators
     * with the new picture, which costs a download, never a 304 for the wrong picture.
     */
    private fun store(
        file: File,
        bytes: ByteArray,
        validators: IconValidators,
    ) {
        runCatching {
            dir.mkdirs()
            val partial = File(dir, "${file.name}.part")
            partial.writeBytes(bytes)
            if (!partial.renameTo(file)) {
                partial.delete()
                return
            }
            file.setLastModified(now())
            writeMeta(file, validators)
        }
    }

    /** The URL hashed: it names the file without its characters having to be legal in one. */
    private fun fileName(url: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }
}

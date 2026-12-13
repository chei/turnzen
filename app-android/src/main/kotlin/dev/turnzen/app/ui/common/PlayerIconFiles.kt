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
 * with the server's validators in a small file beside it.
 *
 * A file younger than [checkAfter] is used without asking. An older one is not thrown away:
 * the server is asked whether the picture changed (`If-None-Match` / `If-Modified-Since`),
 * and a 304 answer keeps the file for another [checkAfter] at the cost of a request with no
 * body. Only a changed picture, or a server that sends no validators, is downloaded again.
 * If the request fails, the old file still serves.
 *
 * A file's date is its last download or check, and a picture in use is checked at least
 * every [checkAfter]; so one older than [forgetAfter] has not been needed for weeks, and
 * [forget] deletes it.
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
        if (stored != null && (now() - file.lastModified()).milliseconds < checkAfter) return stored
        val validators = if (stored != null) readValidators(file) else IconValidators()
        return when (val answer = fetch(url, validators)) {
            IconFetch.NotModified -> {
                if (stored != null) {
                    file.setLastModified(now())
                    metaFile(file).setLastModified(now()) // so [forget] keeps it with the picture
                }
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
    }

    /** Deletes the pictures older than [forgetAfter], and whatever lies beside them. */
    fun forget() {
        val stale = now() - forgetAfter.inWholeMilliseconds
        dir.listFiles()?.filter { it.lastModified() < stale }?.forEach { it.delete() }
    }

    private fun metaFile(file: File) = File(file.parentFile, "${file.name}.meta")

    /** Two lines, the ETag then Last-Modified, an empty line for one the server did not send. */
    private fun readValidators(file: File): IconValidators =
        runCatching {
            val lines = metaFile(file).readLines()
            IconValidators(lines.getOrNull(0)?.ifEmpty { null }, lines.getOrNull(1)?.ifEmpty { null })
        }.getOrDefault(IconValidators())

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
            val meta = metaFile(file)
            if (validators.isEmpty) {
                meta.delete()
            } else {
                meta.writeText("${validators.etag.orEmpty()}\n${validators.lastModified.orEmpty()}\n")
            }
        }
    }

    /** The URL hashed: it names the file without its characters having to be legal in one. */
    private fun fileName(url: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(url.toByteArray())
            .joinToString("") { "%02x".format(it) }
}

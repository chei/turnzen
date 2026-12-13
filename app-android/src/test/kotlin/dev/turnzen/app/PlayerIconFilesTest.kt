package dev.turnzen.app

import dev.turnzen.app.ui.common.IconFetch
import dev.turnzen.app.ui.common.IconFiles
import dev.turnzen.app.ui.common.IconValidators
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days

class PlayerIconFilesTest {
    private val dir: File = Files.createTempDirectory("player-icons").toFile()
    private val url = "https://secure.gravatar.com/avatar/0000?s=128&d=retro"
    private val old = byteArrayOf(1, 2, 3)
    private val new = byteArrayOf(4, 5, 6)
    private val tag = IconValidators(etag = "\"abc\"", lastModified = "Sat, 12 Dec 2026 10:00:00 GMT")

    private var clock = 1_800_000_000_000L
    private val asked = mutableListOf<IconValidators>()
    private var answer: IconFetch = IconFetch.Fetched(old, tag)

    private val files =
        IconFiles(dir, checkAfter = 7.days, forgetAfter = 28.days, now = { clock }) { _, validators ->
            asked += validators
            answer
        }

    private fun bytes() = files.bytes(url) { it.isNotEmpty() }

    private fun later(days: Int) {
        clock += days.days.inWholeMilliseconds
    }

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun `the first look downloads, unconditionally`() {
        assertContentEquals(old, bytes())
        assertEquals(listOf(IconValidators()), asked)
    }

    @Test
    fun `a fresh file is used without asking`() {
        bytes()
        later(6)
        assertContentEquals(old, bytes())
        assertEquals(1, asked.size)
    }

    @Test
    fun `an old file is checked, and an unchanged picture is not downloaded again`() {
        bytes()
        later(8)
        answer = IconFetch.NotModified
        assertContentEquals(old, bytes())
        assertEquals(tag, asked.last())
        // The 304 counts as a fresh look: a week passes before the next one.
        later(6)
        assertContentEquals(old, bytes())
        assertEquals(2, asked.size)
    }

    @Test
    fun `a changed picture replaces the kept one`() {
        bytes()
        later(8)
        val newTag = IconValidators(etag = "\"def\"")
        answer = IconFetch.Fetched(new, newTag)
        assertContentEquals(new, bytes())
        later(8)
        answer = IconFetch.NotModified
        assertContentEquals(new, bytes())
        assertEquals(newTag, asked.last())
    }

    @Test
    fun `a failed check keeps the old picture`() {
        bytes()
        later(8)
        answer = IconFetch.Failed
        assertContentEquals(old, bytes())
    }

    @Test
    fun `without validators a stale file is downloaded whole`() {
        answer = IconFetch.Fetched(old, IconValidators())
        bytes()
        later(8)
        answer = IconFetch.Fetched(new, IconValidators())
        assertContentEquals(new, bytes())
        assertEquals(IconValidators(), asked.last())
    }

    @Test
    fun `a file that does not decode is fetched again, unconditionally`() {
        bytes()
        val broken = files.bytes(url) { false }
        assertNull(broken)
        assertEquals(IconValidators(), asked.last())
    }

    @Test
    fun `a picture not needed for four weeks is deleted, with its validators`() {
        bytes()
        later(29)
        files.forget()
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `a picture kept by its checks is not deleted, nor its validators`() {
        bytes()
        repeat(4) {
            later(8)
            answer = IconFetch.NotModified
            bytes()
        }
        files.forget()
        assertEquals(2, dir.listFiles().orEmpty().size)
        later(8)
        bytes()
        assertEquals(tag, asked.last())
    }
}

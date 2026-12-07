package dev.turnzen.app.ui.common

import dev.turnzen.goserver.RemainingTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlin.time.toJavaInstant

/** How close to timing out a game is, in three steps of the single urgency colour. */
enum class Urgency { NONE, URGENT, CRITICAL }

object Formatting {
    // DGS paints the remaining time red on its own status page once under three days; we
    // match that boundary, and add a stronger step below twelve hours for a game about to
    // time out. Both use the same urgent red (DESIGN.md: urgency is the only extra colour);
    // only the emphasis grows.
    private val URGENT_UNDER = 3.days
    private val CRITICAL_UNDER = 12.hours

    /**
     * Remaining time in the app's own words ("3 d 20 h"). The server sends this field
     * already formatted in the account holder's language, so it is parsed back into a
     * duration and re-rendered here; the app is English-only for now and mixing the
     * server's wording into it reads as a bug. Wording the client cannot interpret is
     * shown as the server sent it, which is better than showing nothing.
     */
    fun remaining(time: RemainingTime?): String {
        if (time == null) return "–"
        val main = time.main ?: return spaced(time.text).ifBlank { "–" }
        val days = main.inWholeDays
        val hours = main.inWholeHours % 24
        val minutes = main.inWholeMinutes % 60
        // DGS reports remaining time only down to whole hours (as its own web UI does), so
        // the minute branch fires only if a server ever sends finer data; nothing is invented.
        return when {
            days > 0 && hours > 0 -> "$days d $hours h"
            days > 0 -> "$days d"
            hours > 0 -> "$hours h"
            minutes > 0 -> "$minutes min"
            else -> "0 h"
        }
    }

    /** Separates a number from its unit ("3n 20ó" -> "3 n 20 ó") to match the type scale. */
    private fun spaced(text: String): String = text.trim().replace(Regex("""(\d)(\p{L})"""), "$1 $2")

    /**
     * The urgency step for a game's remaining main time. Wording we could not parse into a
     * duration (a null main) is never urgent — a false alarm is worse than a plain label.
     */
    fun urgency(time: RemainingTime?): Urgency {
        val main = time?.main ?: return Urgency.NONE
        return when {
            main < CRITICAL_UNDER -> Urgency.CRITICAL
            main < URGENT_UNDER -> Urgency.URGENT
            else -> Urgency.NONE
        }
    }

    /** True once the time is worth colouring at all (under three days, matching DGS). */
    fun isUrgent(time: RemainingTime?): Boolean = urgency(time) != Urgency.NONE

    /**
     * "18 min ago", "2 h ago", "36 h ago", "4 d ago", "12 Aug".
     *
     * Hours run all the way to 48 rather than switching to a word like "yesterday": it is
     * exact, carries more information, and avoids implying a calendar day (the elapsed
     * time here is not aligned to the local date, and the source timestamps are UTC).
     */
    fun relative(
        instant: Instant?,
        now: Instant = Clock.System.now(),
    ): String {
        if (instant == null) return "–"
        val elapsed = now - instant
        val minutes = elapsed.inWholeMinutes
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> "$minutes min ago"
            elapsed.inWholeHours < 48 -> "${elapsed.inWholeHours} h ago"
            elapsed.inWholeDays < 14 -> "${elapsed.inWholeDays} d ago"
            else -> localDate("d MMM", instant)
        }
    }

    /**
     * How long ago something began, in full words: "13 days ago", "432 days ago".
     *
     * Days all the way up, never rolling over into months or years: "432 days ago" is an exact
     * count of the days a game has been running, and "1 year ago" throws away most of it to
     * say less. The same reason keeps this separate from [relative], which serves the last move
     * and gives up for a calendar date after a fortnight.
     */
    fun since(
        instant: Instant?,
        now: Instant = Clock.System.now(),
    ): String {
        if (instant == null) return "–"
        val elapsed = now - instant
        val hours = elapsed.inWholeHours
        return when {
            hours < 1 -> "just now"
            hours < 24 -> ago(hours, "hour")
            else -> ago(elapsed.inWholeDays, "day")
        }
    }

    private fun ago(
        count: Long,
        unit: String,
    ): String = if (count == 1L) "1 $unit ago" else "$count ${unit}s ago"

    /**
     * A moment earlier today as a clock time ("16:42"), and an earlier one with its date
     * too ("18 Oct 16:42"): for saying when a list that is still on screen was fetched.
     */
    fun moment(
        instant: Instant,
        now: Instant = Clock.System.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val today = now.toJavaInstant().atZone(zone).toLocalDate()
        val pattern = if (instant.toJavaInstant().atZone(zone).toLocalDate() == today) "HH:mm" else "d MMM HH:mm"
        return DateTimeFormatter.ofPattern(pattern).withZone(zone).format(instant.toJavaInstant())
    }

    /**
     * The day a chat's messages were written, for the divider over them: "Today",
     * "Yesterday", "Thu 3 Dec" this year, "3 Dec 2025" before it.
     */
    fun day(
        instant: Instant,
        now: Instant = Clock.System.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val today = now.toJavaInstant().atZone(zone).toLocalDate()
        val date = instant.toJavaInstant().atZone(zone).toLocalDate()
        return when {
            date == today -> "Today"
            date == today.minusDays(1) -> "Yesterday"
            date.year == today.year -> DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH).format(date)
            else -> DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH).format(date)
        }
    }

    /** The time of day, under a chat bubble ("16:42"). */
    fun clock(
        instant: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String = DateTimeFormatter.ofPattern("HH:mm").withZone(zone).format(instant.toJavaInstant())

    /** An absolute date for something that happened long ago ("24 Jun 2015"). */
    fun date(instant: Instant?): String =
        if (instant == null) {
            "–"
        } else {
            localDate("d MMM yyyy", instant)
        }

    private fun localDate(
        pattern: String,
        instant: Instant,
    ): String = DateTimeFormatter.ofPattern(pattern).withZone(ZoneId.systemDefault()).format(instant.toJavaInstant())

    /** "6.5", and "6" rather than "6.0" — for komi, margins and point totals alike. */
    fun points(value: Double): String =
        if (value ==
            value.toLong().toDouble()
        ) {
            value.toLong().toString()
        } else {
            value.toString()
        }

    /**
     * A rating move, signed and always to two places: "+0.23", "−0.25", "±0.00".
     *
     * The unit is ranks, and two decimals is the resolution the change is interesting at —
     * a game moves a player by hundredths of a stone, and a win worth +0.34 followed by one
     * worth +0.09 is a player closing on the next rank. Rounding those to whole numbers
     * would throw the whole figure away. A true minus sign, not a hyphen.
     */
    fun ratingPoints(points: Double): String {
        val sign =
            when {
                points > 0 -> "+"
                points < 0 -> "−"
                else -> "±"
            }
        return sign + String.format(Locale.US, "%.2f", abs(points))
    }

    fun boardSize(
        size: Int,
        handicap: Int,
        height: Int = size,
    ): String {
        val board = "${size}x$height"
        return if (handicap > 0) "$board, H$handicap" else board
    }

    fun opponent(
        handle: String,
        rank: String?,
    ): String = if (rank.isNullOrBlank()) handle else "$handle ($rank)"

    /**
     * The name a player gave themselves beside their handle (DGS keeps both), or null when it
     * would add nothing: missing, blank, or the handle again in another case.
     */
    fun displayName(
        handle: String,
        name: String?,
    ): String? = name?.trim()?.takeIf { it.isNotEmpty() && !it.equals(handle.trim(), ignoreCase = true) }
}

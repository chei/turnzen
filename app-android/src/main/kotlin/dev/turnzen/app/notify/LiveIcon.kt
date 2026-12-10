package dev.turnzen.app.notify

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import dev.turnzen.goserver.GameSummary
import dev.turnzen.goserver.ServerId

/**
 * What the live app icon shows: one stone for every game waiting for the user's move, up to
 * [MAX_STONES]. Plain Kotlin, so it is tested on the JVM; [LiveIcon] puts it on the launcher.
 */
object LiveIconChoice {
    /** The icon has room for this many stones: the crosscut and the eight points around it. */
    const val MAX_STONES = 12

    /**
     * The number of stones to show, or null for the ordinary icon: with the setting off, or
     * with no server signed in (there is nothing to count then, and an empty board would say
     * "nothing to play" rather than "not signed in"). [waiting]: per signed-in server, the
     * games awaiting the user; a server missing from it is not counted.
     */
    fun stones(
        on: Boolean,
        signedIn: Set<ServerId>,
        waiting: Map<ServerId, List<GameSummary>>,
    ): Int? {
        if (!on || signedIn.isEmpty()) return null
        val count = signedIn.sumOf { server -> waiting[server]?.size ?: 0 }
        return count.coerceAtMost(MAX_STONES)
    }

    /**
     * The games awaiting the user per server, from what a background check fetched
     * ([answered]: the servers that answered) and, for a server that did not answer, what
     * the app last knew ([known], the games list).
     */
    fun merge(
        signedIn: Set<ServerId>,
        answered: Map<ServerId, List<GameSummary>>,
        known: List<GameSummary>?,
    ): Map<ServerId, List<GameSummary>> =
        signedIn.associateWith { server ->
            answered[server] ?: known.orEmpty().filter { it.id.server == server }
        }
}

/**
 * Puts the live app icon on the launcher. Android lets an app change its launcher icon only by
 * switching between entries declared in its manifest: an activity-alias per icon, exactly one
 * enabled. `.LauncherDefault` is the ordinary icon, `.LiveIconN` the one with N stones.
 *
 * A launcher may take a moment to redraw, and some drop the old entry's home-screen shortcut, so
 * the icon is switched only when it has to change, and never while the app is on screen (the
 * caller sees to that): it happens when the user leaves the app, or in a background check.
 */
class LiveIcon(
    context: Context,
) {
    private val context = context.applicationContext
    private val packages = this.context.packageManager

    private fun component(name: String) = ComponentName(context, "dev.turnzen.app.$name")

    private val default = component("LauncherDefault")
    private val live = (0..LiveIconChoice.MAX_STONES).map { component("LiveIcon$it") }

    /** Shows [stones] stones, or the ordinary icon when null. */
    fun show(stones: Int?) {
        val target = stones?.let { live[it.coerceIn(0, LiveIconChoice.MAX_STONES)] } ?: default
        // Turned on before the others go off, so the launcher always has an entry to show.
        if (!isEnabled(target)) set(target, on = true)
        (live + default).filter { it != target && isEnabled(it) }.forEach { set(it, on = false) }
    }

    /** Whether [c] is enabled now: what was set at run time, or else what the manifest says. */
    private fun isEnabled(c: ComponentName): Boolean =
        when (packages.getComponentEnabledSetting(c)) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> c == default
            else -> false
        }

    private fun set(
        c: ComponentName,
        on: Boolean,
    ) {
        // The manifest's own state where it matches: the default entry is enabled there, the
        // live ones disabled, so the ordinary icon leaves nothing behind.
        val state =
            when {
                on == (c == default) -> PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                on -> PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else -> PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
        packages.setComponentEnabledSetting(c, state, PackageManager.DONT_KILL_APP)
    }
}

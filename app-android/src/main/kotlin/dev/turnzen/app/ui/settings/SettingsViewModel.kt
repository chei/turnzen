package dev.turnzen.app.ui.settings

import android.os.Build
import androidx.lifecycle.ViewModel
import dev.turnzen.app.BuildConfig
import dev.turnzen.app.data.AppSettings
import dev.turnzen.app.data.BoardSettings
import dev.turnzen.app.data.CheckInterval
import dev.turnzen.app.data.NotificationSettings
import dev.turnzen.app.data.SettingsStore
import dev.turnzen.app.data.ThemeMode
import kotlinx.coroutines.flow.StateFlow
import java.net.URLEncoder

/**
 * Settings other than the accounts: those are the account panels, shared with the sign-in
 * screen (see `AccountPanels`).
 */
class SettingsViewModel(
    private val settingsStore: SettingsStore,
    /** Whether Android lets the app post notifications right now (permission, app not blocked). */
    private val notificationsAllowed: () -> Boolean = { true },
) : ViewModel() {
    val settings: StateFlow<AppSettings> = settingsStore.settings

    val sourceUrl: String = BuildConfig.SOURCE_URL

    /**
     * A pre-filled "new issue" link. The body carries the app version and device so a
     * report is actionable without a visible Version row on the screen; the user still
     * types the description above the divider.
     */
    val issuesUrl: String
        get() {
            val body =
                buildString {
                    append("\n\n\n---\n")
                    append("Turnzen ").append(BuildConfig.VERSION_NAME).append('\n')
                    append("Android ").append(Build.VERSION.RELEASE)
                    append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
                    append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                }
            return BuildConfig.SOURCE_URL + "/issues/new?body=" + URLEncoder.encode(body, Charsets.UTF_8.name())
        }

    fun updateBoard(transform: (BoardSettings) -> BoardSettings) =
        settingsStore.update {
            it.copy(board = transform(it.board))
        }

    fun setTheme(mode: ThemeMode) = settingsStore.update { it.copy(theme = mode) }

    fun setPlayerIcons(on: Boolean) = settingsStore.update { it.copy(playerIcons = on) }

    fun setRowColours(on: Boolean) = settingsStore.update { it.copy(rowColours = on) }

    fun setConditionalMoves(on: Boolean) = settingsStore.update { it.copy(conditionalMoves = on) }

    fun updateNotifications(transform: (NotificationSettings) -> NotificationSettings) =
        settingsStore.update { it.copy(notifications = transform(it.notifications)) }

    fun setCheckEvery(interval: CheckInterval) = updateNotifications { it.copy(checkEvery = interval) }

    fun notificationsAllowed(): Boolean = notificationsAllowed.invoke()
}

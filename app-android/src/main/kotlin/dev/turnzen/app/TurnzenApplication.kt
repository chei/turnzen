package dev.turnzen.app

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.turnzen.goserver.ConditionalKeeper
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class TurnzenApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        container.notifier.createChannels()
        // The background check follows the notification settings, from the first start on;
        // a change the user makes also runs a check at once.
        MainScope().launch {
            var first = true
            // An answer waiting to be played keeps the check running too, as often as allowed.
            combine(
                container.settings.settings
                    .map { it.notifications }
                    .distinctUntilChanged(),
                combine(
                    container.settings.settings.map { it.conditionalMoves },
                    container.answers.state.map { s -> s.pending.values.any { it.keeper == ConditionalKeeper.CLIENT } },
                ) { on, waiting -> on && waiting }.distinctUntilChanged(),
            ) { notifications, answersWaiting -> notifications to answersWaiting }
                .collect { (settings, answersWaiting) ->
                    container.checkSchedule.apply(settings, checkNow = !first, answersWaiting = answersWaiting)
                    first = false
                }
        }
        // Switching conditional moves off cancels every answer still waiting.
        MainScope().launch {
            container.settings.settings
                .map { it.conditionalMoves }
                .distinctUntilChanged()
                .collect { on -> if (!on) container.answers.cancelAll() }
        }
        // Any screen of the app coming to the foreground counts as seeing the notifications;
        // leaving the app updates the live icon.
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) = container.onForeground()

                override fun onStop(owner: LifecycleOwner) = container.onBackground()
            },
        )
    }
}

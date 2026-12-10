package dev.turnzen.app.notify

import android.content.Context
import android.graphics.Bitmap
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.turnzen.app.TurnzenApplication
import dev.turnzen.app.data.Accounts
import dev.turnzen.app.data.AuthState
import dev.turnzen.app.data.CheckInterval
import dev.turnzen.app.data.ConditionalAnswers
import dev.turnzen.app.data.NotificationSettings
import dev.turnzen.app.data.PlayedAnswer
import dev.turnzen.app.ui.messages.MessageWording
import dev.turnzen.goserver.GameSummary
import dev.turnzen.goserver.GoServerException
import dev.turnzen.goserver.ServerId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant
import kotlin.time.toJavaDuration

/**
 * One background check: asks every signed-in server for the games awaiting the user, lets
 * [TurnWatch] decide, and does what it says. Run by [TurnCheckWorker], periodically and at
 * the moment the next clock will cross the low-time line.
 */
class TurnCheck(
    private val accounts: Accounts,
    private val settings: () -> NotificationSettings,
    private val store: WatchStateStore,
    private val notifier: Notifier,
    private val schedule: CheckSchedule,
    private val inForeground: () -> Boolean,
    /** The opponent's icon for a notification about one game; null when icons are off. */
    private val icon: suspend (GameSummary) -> Bitmap? = { null },
    /** The armed conditional answers; absent where none are played (tests). */
    private val answers: ConditionalAnswers? = null,
    /** Whether conditional moves are switched on. */
    private val conditionalOn: () -> Boolean = { false },
    /** An answer has been played: say so, and take the game out of the user's turn. */
    private val onAnswerPlayed: (PlayedAnswer) -> Unit = {},
    /** What the check found awaiting the user, per server that answered: for the live icon. */
    private val onChecked: (Map<ServerId, List<GameSummary>>) -> Unit = {},
) {
    private val lock = Mutex()

    /** [asLowTimeJob]: this run is the scheduled low-time wake-up itself. */
    suspend fun run(asLowTimeJob: Boolean = false) =
        // The server clients are called from the main thread everywhere else in the app; the
        // check keeps to the same thread so it never races the screens over a session.
        withContext(Dispatchers.Main) {
            lock.withLock { check(asLowTimeJob) }
        }

    private suspend fun check(asLowTimeJob: Boolean) {
        val prefs = settings()
        // Answers waiting to be played keep the check running with every notification off.
        val playAnswers = answers != null && conditionalOn() && answers.anyForClient
        if (!prefs.anyOn && !playAnswers) return
        // Started by WorkManager, the process has not restored its sessions yet.
        accounts.restore()

        val answers =
            coroutineScope {
                accounts.sessions
                    .filter { it.isSignedIn }
                    .map { session ->
                        async {
                            session.serverId to
                                try {
                                    Result.success(session.call { it.gamesAwaitingMe() })
                                } catch (e: GoServerException) {
                                    Result.failure<List<GameSummary>>(e)
                                }
                        }
                    }.awaitAll()
            }
        var answered = answers.mapNotNull { (server, r) -> r.getOrNull()?.let { server to it } }.toMap()
        if (playAnswers) {
            // Before the notifications are decided: a game whose answer goes now is the
            // opponent's move again, and must not be announced as the user's.
            val played = this.answers!!.playDue(answered.values.flatten())
            played.forEach(onAnswerPlayed)
            val done = played.mapTo(HashSet()) { it.gameId }
            answered = answered.mapValues { (_, games) -> games.filterNot { it.id in done } }
        }
        onChecked(answered)
        if (!prefs.anyOn) return
        // Switched off, this asks no server and only takes the notification down.
        checkMessages(prefs.messages, answered)
        // A session that has signed the user out says why; one the user signed out of does not.
        val signedOut =
            accounts.sessions
                .filter { (it.state.value as? AuthState.SignedOut)?.reason != null }
                .map { it.serverId }
                .toSet()
        val failed = answers.filter { it.second.isFailure }.map { it.first }.toSet() - signedOut

        val input =
            CheckInput(
                answered = answered,
                failed = failed,
                signedOut = signedOut,
                yourMoveOn = prefs.yourMove,
                lowTimeOn = prefs.lowTime,
                inForeground = inForeground(),
                summaryShown = notifier.summaryShown,
                now = Clock.System.now(),
            )
        lateinit var outcome: CheckOutcome
        store.update { state -> TurnWatch.check(state, input).also { outcome = it }.state }

        when (val summary = outcome.summary) {
            SummaryAction.Keep -> {
                Unit
            }

            SummaryAction.Cancel -> {
                notifier.cancelSummary()
            }

            is SummaryAction.Post -> {
                notifier.postSummary(summary.games, summary.flagged, summary.alert, summary.lead?.let { icon(it) })
            }
        }
        outcome.lowTimeCancels.forEach(notifier::cancelLowTime)
        outcome.lowTimeAlerts.forEach { notifier.postLowTime(it, icon(it)) }
        outcome.signedOutAlerts.forEach { notifier.postSignedOut(it, accounts.session(it).serverName) }
        schedule.lowTimeAt(outcome.nextLowTimeCheck, input.now, asLowTimeJob)
    }

    /**
     * The new messages: asked of every signed-in server, decided on by [MessageWatch]. A
     * server that does not answer is left out; its messages wait for the next check. [games]
     * is what this check already knows of the games, for the names the messages are worded with.
     */
    private suspend fun checkMessages(
        on: Boolean,
        games: Map<ServerId, List<GameSummary>>,
    ) {
        val answered =
            if (!on) {
                emptyMap()
            } else {
                coroutineScope {
                    accounts.sessions
                        .filter { it.isSignedIn }
                        .map { session ->
                            async {
                                try {
                                    // Only what a player wrote: the server's own messages
                                    // (a challenge, a result) are about games, whose own
                                    // notification already tells of them.
                                    session.serverId to session.call { it.newMessages() }.filter { it.from != null }
                                } catch (e: GoServerException) {
                                    null
                                }
                            }
                        }.awaitAll()
                        .filterNotNull()
                        .toMap()
                }
            }
        lateinit var outcome: MessagesOutcome
        store.updateMessages { state ->
            MessageWatch.check(state, answered, on, inForeground()).also { outcome = it }.state
        }
        when (val action = outcome.action) {
            MessagesAction.Keep -> {
                Unit
            }

            MessagesAction.Cancel -> {
                notifier.cancelMessages()
            }

            is MessagesAction.Post -> {
                val known = games.values.flatten().associateBy { it.id }
                notifier.postMessages(
                    action.messages,
                    action.messages.map { MessageWording.notification(it, known::get) },
                    action.alert,
                )
            }
        }
    }
}

/** WorkManager's handle on [TurnCheck]. */
class TurnCheckWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as TurnzenApplication).container
        container.turnCheck.run(asLowTimeJob = inputData.getBoolean(CheckSchedule.KEY_LOW_TIME, false))
        return Result.success()
    }
}

/**
 * The two kinds of scheduled check: the periodic one, at the interval from Settings, and one
 * at the moment the next clock crosses the low-time line.
 */
class CheckSchedule(
    context: Context,
) {
    private val work = WorkManager.getInstance(context.applicationContext)

    // A check is a few kilobytes: any network will do.
    private val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /**
     * Starts, reschedules or stops the periodic check to match [settings]. [checkNow]: the
     * user has just changed them, so one check runs straight away rather than a period later
     * — which also sets the low-time wake-up without waiting.
     */
    fun apply(
        settings: NotificationSettings,
        checkNow: Boolean = false,
        answersWaiting: Boolean = false,
    ) {
        if (!settings.anyOn && !answersWaiting) {
            work.cancelUniqueWork(PERIODIC)
            work.cancelUniqueWork(LOW_TIME)
            work.cancelUniqueWork(NOW)
            return
        }
        work.enqueueUniquePeriodicWork(
            PERIODIC,
            // Keeps the running schedule unless the interval changed.
            ExistingPeriodicWorkPolicy.UPDATE,
            // An answer waiting to be played is checked for as often as Android allows.
            PeriodicWorkRequestBuilder<TurnCheckWorker>(
                if (answersWaiting) CheckInterval.MIN_15.minutes else settings.checkEvery.minutes,
                TimeUnit.MINUTES,
            ).setConstraints(constraints)
                .build(),
        )
        if (checkNow) {
            work.enqueueUniqueWork(
                NOW,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<TurnCheckWorker>().setConstraints(constraints).build(),
            )
        }
    }

    /**
     * Wakes a check at [at], or cancels the wake-up when null. [fromLowTimeJob]: asked by the
     * low-time job itself, which would cancel itself by replacing its own unique work; the
     * next one is chained after it instead, and its delay starts when this one ends.
     */
    fun lowTimeAt(
        at: Instant?,
        now: Instant,
        fromLowTimeJob: Boolean,
    ) {
        if (at == null) {
            if (!fromLowTimeJob) work.cancelUniqueWork(LOW_TIME)
            return
        }
        val request =
            OneTimeWorkRequestBuilder<TurnCheckWorker>()
                .setInitialDelay((at - now).coerceAtLeast(Duration.ZERO).toJavaDuration())
                .setConstraints(constraints)
                .setInputData(workDataOf(KEY_LOW_TIME to true))
                .build()
        val policy = if (fromLowTimeJob) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE
        work.enqueueUniqueWork(LOW_TIME, policy, request)
    }

    companion object {
        const val KEY_LOW_TIME = "low_time"
        private const val PERIODIC = "turn-check"
        private const val LOW_TIME = "turn-check-low-time"
        private const val NOW = "turn-check-now"
    }
}

package dev.turnzen.app

import android.content.Context
import android.os.Build
import dev.turnzen.app.data.Accounts
import dev.turnzen.app.data.ConditionalAnswers
import dev.turnzen.app.data.EncryptedCredentialStore
import dev.turnzen.app.data.FileRecordCache
import dev.turnzen.app.data.FixedServer
import dev.turnzen.app.data.GameMarks
import dev.turnzen.app.data.GamesStore
import dev.turnzen.app.data.LadderStore
import dev.turnzen.app.data.MessagesStore
import dev.turnzen.app.data.MoveOutbox
import dev.turnzen.app.data.PlayedAnswer
import dev.turnzen.app.data.PrefsConditionalStore
import dev.turnzen.app.data.PrefsGameMarksStore
import dev.turnzen.app.data.PrefsGamesCache
import dev.turnzen.app.data.PrefsTournamentNames
import dev.turnzen.app.data.SessionManager
import dev.turnzen.app.data.SettingsStore
import dev.turnzen.app.fake.FakeTurnBasedGoServerClient
import dev.turnzen.app.notify.CheckSchedule
import dev.turnzen.app.notify.LiveIcon
import dev.turnzen.app.notify.LiveIconChoice
import dev.turnzen.app.notify.MessageWatch
import dev.turnzen.app.notify.NotificationIcons
import dev.turnzen.app.notify.Notifier
import dev.turnzen.app.notify.OpenRequest
import dev.turnzen.app.notify.TurnCheck
import dev.turnzen.app.notify.TurnWatch
import dev.turnzen.app.notify.WatchStateStore
import dev.turnzen.app.signin.ServiceKeepAwake
import dev.turnzen.dgs.DgsClient
import dev.turnzen.dgs.http.OkHttpTransport
import dev.turnzen.dgs.http.TurnzenUserAgent
import dev.turnzen.goserver.GameSummary
import dev.turnzen.goserver.GoServerException
import dev.turnzen.goserver.ServerId
import dev.turnzen.goserver.TurnBasedGoServerClient
import dev.turnzen.ogs.OgsClient
import dev.turnzen.ogs.net.OkHttpOgs
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

/**
 * Composition root. The only place in the UI module that knows the concrete server
 * clients; everything else sees [TurnBasedGoServerClient].
 *
 * (Backend analogy: this is the hand-written equivalent of a Spring context. A DI
 * framework would be overkill for a handful of objects.)
 */
class AppContainer(
    context: Context,
) {
    private val appContext = context.applicationContext

    val settings = SettingsStore(appContext)

    // Named traffic: the version is the one this APK was built with, the API level the one
    // the phone is running. The same agent for every server.
    private val userAgent =
        TurnzenUserAgent.format(
            versionName = BuildConfig.VERSION_NAME,
            androidSdkInt = Build.VERSION.SDK_INT,
            sourceUrl = BuildConfig.SOURCE_URL,
        )
    private val dgsTransport = OkHttpTransport(userAgent)
    private val ogsTransport = OkHttpOgs(userAgent)

    /**
     * Where the browser is sent once an OGS sign-in has come back to the app: the app's own
     * `turnzen://signed-in` (see the manifest), as an Android intent URL naming the package so
     * no other app can answer it. A launcher-style MAIN intent does not work here: browsers
     * only open activities that declare BROWSABLE, and fall back to the Play Store otherwise.
     */
    private val returnLink = "intent://signed-in#Intent;scheme=turnzen;package=${BuildConfig.APPLICATION_ID};end"

    private fun dgsClient(serverUrl: String): TurnBasedGoServerClient =
        if (BuildConfig.USE_FAKE_SERVER) {
            FakeTurnBasedGoServerClient(
                serverId = DgsClient.SERVER_ID,
                serverName = "Dragon Go Server",
                shareGames = true,
            )
        } else {
            DgsClient(dgsTransport, serverUrl)
        }

    private fun ogsClient(): TurnBasedGoServerClient =
        if (BuildConfig.USE_FAKE_SERVER) {
            FakeTurnBasedGoServerClient(
                serverId = OgsClient.SERVER_ID,
                serverName = "Online Go Server",
                browserSignIn = true,
                shareGames = true,
            )
        } else {
            OgsClient(
                http = ogsTransport,
                sockets = ogsTransport,
                clientId = BuildConfig.OGS_CLIENT_ID,
                returnLink = returnLink,
                clientVersion = BuildConfig.VERSION_NAME,
            )
        }

    /** The DGS session keeps the original secrets file, so an existing sign-in survives the update. */
    val dgs = SessionManager(EncryptedCredentialStore(appContext), settings, ::dgsClient)
    val ogs =
        SessionManager(
            EncryptedCredentialStore(appContext, "turnzen_secrets_ogs"),
            FixedServer(OgsClient.DEFAULT_BASE_URL),
        ) { ogsClient() }

    val accounts = Accounts(listOf(ogs, dgs))

    val notifier = Notifier(appContext)
    private val notificationIcons = NotificationIcons(appContext)
    val checkSchedule = CheckSchedule(appContext)
    private val watchState = WatchStateStore(appContext)

    /**
     * The demo starts with a game just begun and one just ended, so both row tints show on
     * the first look; a real start marks nothing (see [GamesStore]). Once only: after that the
     * marks are the user's, opened or not.
     */
    private val gameMarks =
        PrefsGameMarksStore(appContext).also { store ->
            if (BuildConfig.USE_FAKE_SERVER && !store.written) {
                val demo = listOf(dgsClient(""), ogsClient()).map { (it as FakeTurnBasedGoServerClient).demoMarks() }
                store.save(GameMarks(demo.flatMapTo(LinkedHashSet()) { it.unopened }, demo.flatMap { it.ended }))
            }
        }

    val games =
        GamesStore(
            accounts,
            cache = PrefsGamesCache(appContext),
            records = FileRecordCache(appContext),
            finishedRecords = FileRecordCache(File(appContext.filesDir, "finished-records")),
            marksStore = gameMarks,
            tournaments = PrefsTournamentNames(appContext),
        ) { seen -> watchState.update { TurnWatch.seen(it, seen) } }

    /** The new messages on every server, for the block above "Your turn". */
    val messages = MessagesStore(accounts) { seen -> watchState.updateMessages { MessageWatch.seen(it, seen) } }

    /** Conditional answers armed with a move, and the one place that plays them. */
    val answers = ConditionalAnswers(accounts, PrefsConditionalStore(appContext))

    /** Sent moves on their way to the server; app-wide, as the board they left is gone. */
    val outbox = MoveOutbox(accounts, games, MainScope(), answers)

    /**
     * After the games lists were refreshed on screen: plays the answers now due, without
     * waiting for the background check, and drops those of games that are no longer running
     * on a server that answered.
     */
    suspend fun afterGamesRefresh(failures: Map<ServerId, GoServerException>) {
        if (!settings.settings.value.conditionalMoves) return
        val running = games.allRunning.value ?: return
        accounts.signedIn
            .map { it.serverId }
            .filter { it !in failures }
            .forEach { server -> answers.prune(server, running.filter { it.id.server == server }) }
        val turn = games.yourTurn.value ?: return
        answers.playDue(turn).forEach(::onAnswerPlayed)
    }

    /** The app played an answer: say so, and take the game off the user's turn. */
    fun onAnswerPlayed(played: PlayedAnswer) {
        games.onMovePlayed(played.gameId, played.listNumber)
        notifier.postAnswerPlayed(played)
    }

    val turnCheck =
        TurnCheck(
            accounts = accounts,
            settings = { settings.settings.value.notifications },
            store = watchState,
            notifier = notifier,
            schedule = checkSchedule,
            inForeground = { inForeground },
            icon = { game -> if (settings.settings.value.playerIcons) notificationIcons.of(game) else null },
            answers = answers,
            conditionalOn = { settings.settings.value.conditionalMoves },
            onAnswerPlayed = ::onAnswerPlayed,
            onChecked = ::onChecked,
        )

    /** The launcher icon, with a stone per game awaiting the user when "Live app icon" is on. */
    val liveIcon = LiveIcon(appContext)

    /**
     * A background check found [answered], per server that answered: the live icon follows,
     * unless the app is on screen (it follows when the user leaves; see [onBackground]).
     */
    private fun onChecked(answered: Map<ServerId, List<GameSummary>>) {
        if (inForeground) return
        val signedIn = accounts.signedIn.map { it.serverId }.toSet()
        val waiting = LiveIconChoice.merge(signedIn, answered, games.yourTurn.value)
        liveIcon.show(LiveIconChoice.stones(settings.settings.value.notifications.liveIcon, signedIn, waiting))
    }

    /**
     * The user has left the app: the live icon shows what the games list shows now (their own
     * moves included), or goes back to the ordinary icon when switched off. Not while the app
     * is on screen, where a switch can close it on some launchers.
     */
    fun onBackground() {
        inForeground = false
        val on = settings.settings.value.notifications.liveIcon
        val known = games.yourTurn.value
        // Nothing listed yet (a first start that never loaded): leave the icon as it is.
        if (on && known == null) return
        val signedIn = accounts.signedIn.map { it.serverId }.toSet()
        val waiting = LiveIconChoice.merge(signedIn, emptyMap(), known)
        liveIcon.show(LiveIconChoice.stones(on, signedIn, waiting))
    }

    /** Whether the app is on screen; kept by [TurnzenApplication]. */
    @Volatile
    var inForeground = false

    /** The app has come to the foreground: its notifications have been seen. */
    fun onForeground() {
        inForeground = true
        notifier.cancelAll()
        watchState.update { TurnWatch.seen(it) }
        watchState.updateMessages { MessageWatch.seen(it) }
    }

    /** Where a tapped notification asked to go; consumed by the screen that goes there. */
    val openRequests = MutableStateFlow<OpenRequest?>(null)

    // Ladder standings are a DGS feature.
    val ladders = LadderStore(appContext, dgs)

    /** Keeps the app out of Android's freezer while an OGS sign-in waits for the browser. */
    val keepAwake = ServiceKeepAwake(appContext)

    /** True when this build can sign in to OGS at all: it needs the registered client id. */
    val ogsAvailable: Boolean
        get() = BuildConfig.USE_FAKE_SERVER || BuildConfig.OGS_CLIENT_ID.isNotEmpty()
}

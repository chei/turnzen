package dev.turnzen.app

import dev.turnzen.app.data.Accounts
import dev.turnzen.app.data.GamesStore
import dev.turnzen.app.data.PrefsGamesCache
import dev.turnzen.app.fake.FakeTurnBasedGoServerClient
import dev.turnzen.app.ui.common.Formatting
import dev.turnzen.app.ui.games.GamesTab
import dev.turnzen.app.ui.games.GamesViewModel
import dev.turnzen.goserver.Credentials
import dev.turnzen.goserver.GameSummary
import dev.turnzen.goserver.GoServerException
import dev.turnzen.goserver.TurnBasedGoServerClient
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class GamesViewModelTest : MainDispatcherTest() {
    /** Counts the list calls, to show which tab costs which request. */
    private class CountingClient(
        private val fake: FakeTurnBasedGoServerClient = FakeTurnBasedGoServerClient(latencyMillis = 0),
    ) : TurnBasedGoServerClient by fake {
        var runningCalls = 0
        var finishedCalls = 0

        override suspend fun myRunningGames(): List<GameSummary> {
            runningCalls++
            return fake.myRunningGames()
        }

        override suspend fun myFinishedGames(limit: Int): List<GameSummary> {
            finishedCalls++
            return fake.myFinishedGames(limit)
        }
    }

    /** Signs in fine (the session is stored), then fails every list call while [offline]. */
    private class FlakyClient(
        private val fake: FakeTurnBasedGoServerClient = FakeTurnBasedGoServerClient(latencyMillis = 0),
        var offline: Boolean = true,
    ) : TurnBasedGoServerClient by fake {
        override suspend fun gamesAwaitingMe(): List<GameSummary> {
            if (offline) throw GoServerException.Unreachable("no network")
            return fake.gamesAwaitingMe()
        }

        override suspend fun myRunningGames(): List<GameSummary> {
            if (offline) throw GoServerException.Unreachable("no network")
            return fake.myRunningGames()
        }
    }

    @Test
    fun `the archive is fetched when its tab is first shown, and not again`() =
        runTest(dispatcher) {
            val client = CountingClient()
            val session = sessionFor(client)
            session.signIn(Credentials("demo", "pw"))
            val vm =
                GamesViewModel(
                    Accounts(listOf(session)),
                    GamesStore(Accounts(listOf(session)), computeContext = EmptyCoroutineContext),
                )
            backgroundScope.launch { vm.state.collect {} }

            // The running lists are on screen; the archive has not been asked for.
            vm.onTabShown(GamesTab.YOUR_TURN)
            vm.refresh()
            advanceUntilIdle()
            assertEquals(0, client.finishedCalls)
            assertNull(vm.state.value.finished)

            vm.onTabShown(GamesTab.FINISHED)
            advanceUntilIdle()
            assertEquals(1, client.finishedCalls)
            val finished = assertNotNull(vm.state.value.finished)
            assertTrue(finished.isNotEmpty())
            assertEquals(finished, vm.state.value.listFor(GamesTab.FINISHED))

            // Coming back to the tab asks for nothing: a finished game does not change.
            vm.onTabShown(GamesTab.FINISHED)
            advanceUntilIdle()
            assertEquals(1, client.finishedCalls)

            // Pulling to refresh on that tab does ask again — and only for the archive.
            val listCalls = client.runningCalls
            vm.refresh(GamesTab.FINISHED)
            advanceUntilIdle()
            assertEquals(2, client.finishedCalls)
            assertEquals(listCalls, client.runningCalls)
        }

    @Test
    fun `an unreachable server is reported as something to wait out, not as an error`() =
        runTest(dispatcher) {
            val client = FlakyClient()
            val session = sessionFor(client)
            session.signIn(Credentials("demo", "pw"))
            val vm =
                GamesViewModel(
                    Accounts(listOf(session)),
                    GamesStore(Accounts(listOf(session)), computeContext = EmptyCoroutineContext),
                )
            // The state flow only runs while something collects it.
            backgroundScope.launch { vm.state.collect {} }

            vm.refresh()
            advanceUntilIdle()

            val s = vm.state.value
            assertNull(s.yourTurn)
            assertFalse(s.refreshing)
            val problem = assertNotNull(s.problem)
            assertTrue(problem.transient)
            assertEquals("Can't reach ${session.serverName}", problem.title)
        }

    @Test
    fun `games kept from an earlier run stay on screen, with how old they are`() =
        runTest(dispatcher) {
            val prefs = FakeSharedPreferences()
            val client = FlakyClient(offline = false)
            val session = sessionFor(client)
            session.signIn(Credentials("demo", "pw"))
            GamesStore(
                Accounts(listOf(session)),
                cache = PrefsGamesCache(prefs),
                computeContext = EmptyCoroutineContext,
            ).refresh()

            client.offline = true
            val store =
                GamesStore(
                    Accounts(listOf(session)),
                    cache = PrefsGamesCache(prefs),
                    computeContext = EmptyCoroutineContext,
                )
            val vm = GamesViewModel(Accounts(listOf(session)), store)
            backgroundScope.launch { vm.state.collect {} }
            vm.refresh()
            advanceUntilIdle()

            val s = vm.state.value
            assertTrue(s.allRunning.orEmpty().isNotEmpty())
            val problem = assertNotNull(s.problem)
            assertEquals("Can't reach ${session.serverName}", problem.title)
            val at = store.listedAt.value.getValue(session.serverId)
            assertEquals("Showing the list from ${Formatting.moment(at)}.", problem.message)
        }

    @Test
    fun `retrying once the server answers clears the problem and fills the list`() =
        runTest(dispatcher) {
            val client = FlakyClient()
            val session = sessionFor(client)
            session.signIn(Credentials("demo", "pw"))
            val vm =
                GamesViewModel(
                    Accounts(listOf(session)),
                    GamesStore(Accounts(listOf(session)), computeContext = EmptyCoroutineContext),
                )
            backgroundScope.launch { vm.state.collect {} }

            vm.refresh()
            advanceUntilIdle()
            assertNotNull(vm.state.value.problem)

            client.offline = false
            vm.refresh()
            advanceUntilIdle()

            val s = vm.state.value
            assertNull(s.problem)
            assertTrue(!s.yourTurn.isNullOrEmpty())
        }

    @Test
    fun `a refresh that fails after the list is left is not reported on return`() =
        runTest(dispatcher) {
            val client = FlakyClient(offline = false)
            val session = sessionFor(client)
            session.signIn(Credentials("demo", "pw"))
            val vm =
                GamesViewModel(
                    Accounts(listOf(session)),
                    GamesStore(Accounts(listOf(session)), computeContext = EmptyCoroutineContext),
                )
            backgroundScope.launch { vm.state.collect {} }
            vm.refreshOnShow()
            advanceUntilIdle()

            // Pulled just before the app went to the background, which cut it off the network.
            vm.refresh()
            vm.onHidden()
            client.offline = true
            advanceUntilIdle()

            assertNull(vm.state.value.problem)
        }

    @Test
    fun `problems seen before leaving are taken down when the list is shown again`() =
        runTest(dispatcher) {
            // Answers take a second once online, so there is a moment before one lands.
            val client = FlakyClient(FakeTurnBasedGoServerClient(latencyMillis = 1_000))
            val session = sessionFor(client)
            session.signIn(Credentials("demo", "pw"))
            val vm =
                GamesViewModel(
                    Accounts(listOf(session)),
                    GamesStore(Accounts(listOf(session)), computeContext = EmptyCoroutineContext),
                )
            backgroundScope.launch { vm.state.collect {} }
            vm.refreshOnShow()
            advanceUntilIdle()
            assertNotNull(vm.state.value.problem)
            vm.onHidden()

            // Back online when the app is opened again: the old lines go before the answer lands.
            client.offline = false
            vm.refreshOnShow()
            runCurrent()
            assertNull(vm.state.value.problem)
            advanceUntilIdle()
            assertNull(vm.state.value.problem)
        }

    @Test
    fun `problems come back when the server still cannot be reached on return`() =
        runTest(dispatcher) {
            val client = FlakyClient()
            val session = sessionFor(client)
            session.signIn(Credentials("demo", "pw"))
            val vm =
                GamesViewModel(
                    Accounts(listOf(session)),
                    GamesStore(Accounts(listOf(session)), computeContext = EmptyCoroutineContext),
                )
            backgroundScope.launch { vm.state.collect {} }
            vm.refreshOnShow()
            advanceUntilIdle()
            vm.onHidden()

            vm.refreshOnShow()
            advanceUntilIdle()
            assertNotNull(vm.state.value.problem)
        }

    @Test
    fun `a background refresh says the list may still change, a pull does not`() =
        runTest(dispatcher) {
            val session = sessionFor(FakeTurnBasedGoServerClient(latencyMillis = 1_000))
            session.signIn(Credentials("demo", "pw"))
            val store = GamesStore(Accounts(listOf(session)), computeContext = EmptyCoroutineContext)
            // The lists from an earlier look, as on returning to the app.
            store.refresh()
            val vm = GamesViewModel(Accounts(listOf(session)), store)
            backgroundScope.launch { vm.state.collect {} }

            vm.refreshOnShow()
            runCurrent()
            assertTrue(vm.state.value.checkingFor(GamesTab.YOUR_TURN))
            assertTrue(vm.state.value.checkingFor(GamesTab.ALL))
            advanceUntilIdle()
            assertFalse(vm.state.value.checkingFor(GamesTab.YOUR_TURN))

            // A pull shows its own spinner instead.
            vm.refresh()
            runCurrent()
            assertTrue(vm.state.value.refreshing)
            assertFalse(vm.state.value.checkingFor(GamesTab.YOUR_TURN))
            advanceUntilIdle()
        }

    @Test
    fun `the first load shows its loading row, not the refresh line`() =
        runTest(dispatcher) {
            val session = sessionFor(FakeTurnBasedGoServerClient(latencyMillis = 1_000))
            session.signIn(Credentials("demo", "pw"))
            val vm =
                GamesViewModel(
                    Accounts(listOf(session)),
                    GamesStore(Accounts(listOf(session)), computeContext = EmptyCoroutineContext),
                )
            backgroundScope.launch { vm.state.collect {} }
            vm.refreshOnShow()
            runCurrent()
            assertTrue(vm.state.value.checking)
            assertFalse(vm.state.value.checkingFor(GamesTab.YOUR_TURN))
            advanceUntilIdle()
            assertFalse(vm.state.value.checking)
        }
}

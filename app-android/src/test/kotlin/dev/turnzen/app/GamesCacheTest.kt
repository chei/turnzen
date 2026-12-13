package dev.turnzen.app

import dev.turnzen.app.data.Accounts
import dev.turnzen.app.data.CachedLists
import dev.turnzen.app.data.FileRecordCache
import dev.turnzen.app.data.GamesStore
import dev.turnzen.app.data.PrefsGamesCache
import dev.turnzen.app.data.PrefsTournamentNames
import dev.turnzen.app.data.StoredRecord
import dev.turnzen.app.fake.FakeTurnBasedGoServerClient
import dev.turnzen.goserver.Credentials
import dev.turnzen.goserver.GameDetail
import dev.turnzen.goserver.GameId
import dev.turnzen.goserver.GameSummary
import dev.turnzen.goserver.GoServerException
import dev.turnzen.goserver.ServerId
import dev.turnzen.goserver.TournamentRef
import dev.turnzen.goserver.TurnBasedGoServerClient
import kotlinx.coroutines.test.runTest
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

class GamesCacheTest {
    private companion object {
        const val ICON = "https://secure.gravatar.com/avatar/00?s=128&d=retro"
    }

    private val fetchedAt = Instant.fromEpochMilliseconds(1_790_500_000_000)

    @Test
    fun `the running lists survive a restart, each clock run down by the time since`() =
        runTest {
            val prefs = FakeSharedPreferences()
            val session = sessionFor(FakeTurnBasedGoServerClient(latencyMillis = 0))
            session.signIn(Credentials("demo", "pw"))
            val before = GamesStore(Accounts(listOf(session)), cache = PrefsGamesCache(prefs), now = { fetchedAt })
            before.refresh()

            val after =
                GamesStore(Accounts(listOf(session)), cache = PrefsGamesCache(prefs), now = {
                    fetchedAt +
                        2.hours
                })
            val was = assertNotNull(before.allRunning.value)
            val now = assertNotNull(after.allRunning.value)
            assertEquals(was.map { it.id }, now.map { it.id })
            assertEquals(before.yourTurn.value?.map { it.id }, after.yourTurn.value?.map { it.id })
            assertEquals(mapOf(session.serverId to fetchedAt), after.listedAt.value)

            val game = was.first { it.remainingTime?.main != null }
            val aged = now.first { it.id == game.id }
            assertEquals(game.remainingTime!!.main!! - 2.hours, aged.remainingTime!!.main)
            assertEquals(game.copy(remainingTime = aged.remainingTime), aged)
        }

    @Test
    fun `signing out of a server forgets its stored games`() =
        runTest {
            val prefs = FakeSharedPreferences()
            val session = sessionFor(FakeTurnBasedGoServerClient(latencyMillis = 0))
            session.signIn(Credentials("demo", "pw"))
            val store = GamesStore(Accounts(listOf(session)), cache = PrefsGamesCache(prefs))
            store.refresh()
            store.signOut(session)

            assertTrue(PrefsGamesCache(prefs).load().isEmpty())
            assertNull(GamesStore(Accounts(listOf(session)), cache = PrefsGamesCache(prefs)).allRunning.value)
        }

    @Test
    fun `an entry that does not read back is a miss`() {
        val prefs = FakeSharedPreferences()
        prefs.edit().putString("dgs", "{not json").apply()
        prefs.edit().putString("ogs", """{"v":99}""").apply()
        assertTrue(PrefsGamesCache(prefs).load().isEmpty())
    }

    @Test
    fun `a summary reads back as it was written`() =
        runTest {
            val fake = FakeTurnBasedGoServerClient(latencyMillis = 0)
            fake.signIn(Credentials("demo", "pw"))
            val games = fake.myRunningGames()
            val prefs = FakeSharedPreferences()
            val server = ServerId("dgs")
            PrefsGamesCache(prefs).save(server, CachedLists(fetchedAt, games.take(1), games))
            val back = assertNotNull(PrefsGamesCache(prefs).load()[server])
            assertEquals(CachedLists(fetchedAt, games.take(1), games), back)
        }

    @Test
    fun `a downloaded record is kept on disk and read back whole`() =
        runTest {
            val dir = createTempDirectory().toFile()
            val session = sessionFor(FakeTurnBasedGoServerClient(latencyMillis = 0))
            session.signIn(Credentials("demo", "pw"))
            val store = GamesStore(Accounts(listOf(session)), records = FileRecordCache(dir), now = { fetchedAt })
            store.refresh()
            val id =
                store.yourTurn.value!!
                    .first()
                    .id
            val detail = session.call { it.game(id) }
            store.cache(detail)

            val later = GamesStore(Accounts(listOf(session)), records = FileRecordCache(dir))
            assertEquals(detail, later.cachedDetail(id))
            assertEquals(fetchedAt, later.storedRecord(id)?.fetchedAt)
            dir.deleteRecursively()
        }

    @Test
    fun `the opponent's icon is kept with the record`() =
        runTest {
            val dir = createTempDirectory().toFile()
            val session = sessionFor(FakeTurnBasedGoServerClient(latencyMillis = 0))
            session.signIn(Credentials("demo", "pw"))
            val store = GamesStore(Accounts(listOf(session)), records = FileRecordCache(dir), now = { fetchedAt })
            store.refresh()
            val id =
                store.yourTurn.value!!
                    .first()
                    .id
            val plain = session.call { it.game(id) }
            val detail =
                plain.copy(
                    summary = plain.summary.copy(opponent = plain.summary.opponent.copy(iconUrl = ICON)),
                )
            store.cache(detail)

            val later = GamesStore(Accounts(listOf(session)), records = FileRecordCache(dir))
            assertEquals(
                ICON,
                later
                    .cachedDetail(id)
                    ?.summary
                    ?.opponent
                    ?.iconUrl,
            )
            dir.deleteRecursively()
        }

    @Test
    fun `a record kept without the icon takes it from the games list`() =
        runTest {
            val fake = FakeTurnBasedGoServerClient(latencyMillis = 0)
            // The list names the icon; the record, as one stored by an older build, does not.
            val client =
                object : TurnBasedGoServerClient by fake {
                    override suspend fun myRunningGames() = fake.myRunningGames().map(::withIcon)

                    override suspend fun gamesAwaitingMe() = fake.gamesAwaitingMe().map(::withIcon)
                }
            val session = sessionFor(client)
            session.signIn(Credentials("demo", "pw"))
            val store = GamesStore(Accounts(listOf(session)), now = { fetchedAt })
            store.refresh()
            val id =
                store.yourTurn.value!!
                    .first()
                    .id
            val record = session.call { it.game(id) }
            assertNull(record.summary.opponent.iconUrl)
            assertEquals(
                ICON,
                store
                    .withListIcon(record)
                    .summary.opponent.iconUrl,
            )
        }

    private fun withIcon(g: GameSummary) = g.copy(opponent = g.opponent.copy(iconUrl = ICON))

    @Test
    fun `a tournament's name outlives the record that gave it`() =
        runTest {
            val prefs = FakeSharedPreferences()
            val session = sessionFor(FakeTurnBasedGoServerClient(latencyMillis = 0))
            session.signIn(Credentials("demo", "pw"))
            val id = GameId(session.serverId, "demo-13")
            val store = GamesStore(Accounts(listOf(session)), tournaments = PrefsTournamentNames(prefs))
            // The list names the ladder by number only.
            val listed = TournamentRef(id = "1042")
            assertEquals(listed, store.tournament(id, listed))

            store.cache(session.call { it.game(id) })

            val later = GamesStore(Accounts(listOf(session)), tournaments = PrefsTournamentNames(prefs))
            val named = later.tournament(id, listed)
            assertEquals("Turnzen Demo Ladder (13x13)", named.name)
            assertTrue(named.isLadder)
            // The round belongs to one game, not the tournament, and is not carried over.
            assertNull(named.round)
        }

    @Test
    fun `a record is dropped once its game is played in, or no longer running`() =
        runTest {
            val dir = createTempDirectory().toFile()
            val session = sessionFor(FakeTurnBasedGoServerClient(latencyMillis = 0))
            session.signIn(Credentials("demo", "pw"))
            val store = GamesStore(Accounts(listOf(session)), records = FileRecordCache(dir))
            store.refresh()
            val (played, kept) =
                store.yourTurn.value!!
                    .take(2)
                    .map { it.id }
            store.cache(session.call { it.game(played) })
            store.cache(session.call { it.game(kept) })
            val stray = GameId(session.serverId, "1234")
            FileRecordCache(dir).write(
                StoredRecord(
                    session
                        .call {
                            it.game(kept)
                        }.let { it.copy(summary = it.summary.copy(id = stray)) },
                    fetchedAt,
                ),
            )

            store.onMovePlayed(played, store.summary(played)!!.moveNumber + 1)
            assertNull(FileRecordCache(dir).read(played))
            store.refresh()
            assertNull(FileRecordCache(dir).read(stray))
            assertNotNull(FileRecordCache(dir).read(kept))
            dir.deleteRecursively()
        }

    /** The demo server, counting the games it is asked for. */
    private class Counting(
        val fake: FakeTurnBasedGoServerClient = FakeTurnBasedGoServerClient(latencyMillis = 0),
    ) : TurnBasedGoServerClient by fake {
        val asked = ArrayList<GameId>()
        var limited = false

        override suspend fun game(id: GameId): GameDetail {
            asked += id
            if (limited) throw GoServerException.RateLimited("quota_exceeded")
            return fake.game(id)
        }
    }

    @Test
    fun `warming downloads every running game once, and nothing while none moves on`() =
        runTest {
            val client = Counting()
            val session = sessionFor(client)
            session.signIn(Credentials("demo", "pw"))
            val store = GamesStore(Accounts(listOf(session)))
            store.refresh()
            val running = store.allRunning.value!!.map { it.id }

            store.warmRunning()
            assertEquals(running.toSet(), client.asked.toSet())
            assertEquals(running.size, client.asked.size)
            // The list vouches for every one of them now: nothing is asked again.
            store.refresh()
            store.warmRunning()
            assertEquals(running.size, client.asked.size)
            running.forEach { assertNotNull(store.cachedDetail(it)) }
        }

    @Test
    fun `a server that says it is asked too much is left alone for the rest of the warm-up`() =
        runTest {
            val client = Counting().apply { limited = true }
            val session = sessionFor(client)
            session.signIn(Credentials("demo", "pw"))
            val store = GamesStore(Accounts(listOf(session)))
            store.refresh()

            store.warmRunning()
            assertEquals(1, client.asked.size)
        }

    @Test
    fun `finished games are downloaded once and kept, with their count`() =
        runTest {
            val running = createTempDirectory().toFile()
            val finished = createTempDirectory().toFile()
            val client = Counting()
            val session = sessionFor(client)
            session.signIn(Credentials("demo", "pw"))

            fun store() =
                GamesStore(
                    Accounts(listOf(session)),
                    records = FileRecordCache(running),
                    finishedRecords = FileRecordCache(finished),
                )
            val first = store()
            first.refreshFinished()
            val archive = first.finished.value!!.map { it.id }
            assertTrue(archive.isNotEmpty())
            first.warmFinished()
            assertEquals(archive.toSet(), client.asked.toSet())

            // A later run: the running list's refresh leaves them be, and nothing is downloaded again.
            client.asked.clear()
            val later = store()
            later.refresh()
            later.refreshFinished()
            later.warmFinished()
            assertTrue(client.asked.none { it in archive })
            val counted = archive.mapNotNull { later.cachedDetail(it) }.filter { it.finalScore != null }
            assertTrue(counted.isNotEmpty())
            counted.forEach { assertEquals(session.call { s -> s.game(it.summary.id) }.finalScore, it.finalScore) }
            running.deleteRecursively()
            finished.deleteRecursively()
        }
}

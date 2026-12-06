package dev.turnzen.app

import dev.turnzen.app.data.Accounts
import dev.turnzen.app.data.GamesStore
import dev.turnzen.app.data.MessagesStore
import dev.turnzen.app.fake.FakeTurnBasedGoServerClient
import dev.turnzen.app.ui.games.GamesViewModel
import dev.turnzen.app.ui.messages.MessageWording
import dev.turnzen.app.ui.messages.MessagesTab
import dev.turnzen.app.ui.messages.MessagesViewModel
import dev.turnzen.goserver.Credentials
import dev.turnzen.goserver.GameId
import dev.turnzen.goserver.GoServerException
import dev.turnzen.goserver.InboxMessage
import dev.turnzen.goserver.InvitationColor
import dev.turnzen.goserver.InvitationSettings
import dev.turnzen.goserver.MessageAuthor
import dev.turnzen.goserver.MessageId
import dev.turnzen.goserver.MessageTopic
import dev.turnzen.goserver.ServerId
import dev.turnzen.goserver.TurnBasedGoServerClient
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MessagesTest : MainDispatcherTest() {
    private val dgs = ServerId("dgs")

    /** The demo build's DGS: its games, its archive and one message of each kind. */
    private fun demo() = FakeTurnBasedGoServerClient(latencyMillis = 0, serverId = dgs, shareGames = true)

    /** Refuses every act on a message while [refusing]. */
    private class Refusing(
        private val fake: FakeTurnBasedGoServerClient,
        var refusing: Boolean = true,
    ) : TurnBasedGoServerClient by fake {
        override suspend fun dismissMessage(id: MessageId) {
            if (refusing) throw GoServerException.Unreachable("no network")
            fake.dismissMessage(id)
        }
    }

    private fun message(
        topic: MessageTopic,
        from: MessageAuthor? = null,
        subject: String = "Subject",
        text: String = "",
    ) = InboxMessage(MessageId(dgs, "1"), from, null, subject, text, topic, canReply = from != null)

    @Test
    fun `server messages are worded from what they are about, players' as they wrote them`() =
        runTest(dispatcher) {
            val session = sessionFor(demo()).also { it.signIn(Credentials("demo", "pw")) }
            val store = GamesStore(Accounts(listOf(session)))
            store.refresh()
            store.refreshFinished()

            val challenge =
                MessageWording.describe(
                    message(
                        MessageTopic.LadderChallenge("119", GameId(dgs, "demo-13"), challengerRank = 12, yourRank = 7),
                    ),
                    store::summary,
                )
            assertEquals("hana_go challenged you", challenge.title)
            assertEquals("Ladder #119 · you #7, hana_go #12", challenge.detail)

            // A game the lists do not hold is still a challenge, just without the name.
            val unknown =
                MessageWording.describe(
                    message(
                        MessageTopic.LadderChallenge("119", GameId(dgs, "nope"), challengerRank = 12, yourRank = 7),
                    ),
                    store::summary,
                )
            assertEquals("Ladder challenge", unknown.title)

            val ended =
                MessageWording.describe(
                    message(MessageTopic.GameEnded(GameId(dgs, "demo-done-loss"))),
                    store::summary,
                )
            assertEquals("You lost against tsuke_42", ended.title)
            // The list knows the league only by number until a record of it has been seen.
            assertEquals("by resignation · Tournament #1043 · rating −0.25", ended.detail)
            val named =
                MessageWording.describe(
                    message(MessageTopic.GameEnded(GameId(dgs, "demo-done-loss"))),
                    store::summary,
                ) { _, ref -> ref.copy(name = "Turnzen Demo League (19x19)") }
            assertEquals("by resignation · Turnzen Demo League (19x19) · rating −0.25", named.detail)
            // The name is marked as the tournament's, for the link to its page.
            assertEquals("Turnzen Demo League (19x19)", named.event?.label)
            assertEquals("1043", named.event?.ref?.id)

            val conversation =
                MessageWording.describe(
                    message(MessageTopic.Conversation, MessageAuthor("2", "mkvtl"), "Re: hi", "\n  See you\nlater"),
                    store::summary,
                )
            assertEquals("mkvtl", conversation.title)
            // A "Re:" subject says nothing, so the text leads.
            assertEquals("See you", conversation.detail)

            val settings =
                InvitationSettings(
                    13,
                    rated = true,
                    timeLimit = "F: 10d + 1d",
                    handicap = 1,
                    komi = 0.5,
                    myColor = InvitationColor.BLACK,
                )
            assertEquals(
                "13x13, rated, you play black, handicap 1, komi 0.5, F: 10d + 1d",
                MessageWording.settingsLine(settings),
            )
        }

    @Test
    fun `opening a message reads it, and a refusal leaves it unread`() =
        runTest(dispatcher) {
            val client = Refusing(demo())
            val session = sessionFor(client).also { it.signIn(Credentials("demo", "pw")) }
            val inbox = MessagesStore(Accounts(listOf(session)))
            inbox.refresh()
            val conversation = inbox.messages.value.single { it.topic == MessageTopic.Conversation }
            val count = inbox.messages.value.size

            // Nothing the user asked for went wrong: no error, the message simply stays unread.
            inbox.open(conversation)
            assertEquals(count, inbox.messages.value.size)

            client.refusing = false
            inbox.open(conversation)
            assertEquals(count - 1, inbox.messages.value.size)
            // The server agrees: the next refresh does not bring it back.
            inbox.refresh()
            assertTrue(inbox.messages.value.none { it.id == conversation.id })

            inbox.markUnread(conversation)
            assertTrue(inbox.messages.value.any { it.id == conversation.id })
            inbox.refresh()
            assertTrue(inbox.messages.value.any { it.id == conversation.id })
        }

    @Test
    fun `an invitation waiting for its answer stays unread when opened`() =
        runTest(dispatcher) {
            val session = sessionFor(demo()).also { it.signIn(Credentials("demo", "pw")) }
            val inbox = MessagesStore(Accounts(listOf(session)))
            inbox.refresh()
            val invitation = inbox.messages.value.single { it.topic is MessageTopic.GameInvitation }
            inbox.open(invitation)
            assertTrue(inbox.messages.value.any { it.id == invitation.id })
        }

    @Test
    fun `opening a game reads the server's messages about it, and nothing else`() =
        runTest(dispatcher) {
            val session = sessionFor(demo()).also { it.signIn(Credentials("demo", "pw")) }
            val inbox = MessagesStore(Accounts(listOf(session)))
            inbox.refresh()
            val count = inbox.messages.value.size

            inbox.readAbout(GameId(dgs, "demo-13"))
            assertEquals(count - 1, inbox.messages.value.size)
            assertTrue(inbox.messages.value.none { it.topic is MessageTopic.LadderChallenge })
        }

    @Test
    fun `a challenge explains its game's row, and the games list keeps no messages of its own`() =
        runTest(dispatcher) {
            val session = sessionFor(demo()).also { it.signIn(Credentials("demo", "pw")) }
            val accounts = Accounts(listOf(session))
            val vm = GamesViewModel(accounts, GamesStore(accounts), MessagesStore(accounts))
            backgroundScope.launch { vm.state.collect {} }

            vm.refresh()
            advanceUntilIdle()
            assertEquals(
                "Challenge · Ladder #119 · you #7, hana_go #12",
                vm.state.value.beginnings[GameId(dgs, "demo-13")],
            )
            assertEquals(1, vm.state.value.beginnings.size)
        }

    @Test
    fun `the Messages screen splits players from the server, pages, and reads on opening`() =
        runTest(dispatcher) {
            val session = sessionFor(demo()).also { it.signIn(Credentials("demo", "pw")) }
            val accounts = Accounts(listOf(session))
            val inbox = MessagesStore(accounts)
            inbox.refresh()
            val vm = MessagesViewModel(accounts, GamesStore(accounts), inbox)
            backgroundScope.launch { vm.state.collect {} }

            vm.onShown()
            vm.onTabShown(MessagesTab.PLAYERS)
            advanceUntilIdle()
            // The demo holds 22 messages from players among 64: every page was needed to
            // look for thirty, and there are no more.
            val players = vm.state.value.list(MessagesTab.PLAYERS)
            assertEquals(22, players.rows?.size)
            assertTrue(players.rows!!.all { it.message.from != null })
            assertEquals(false, players.hasMore)
            assertEquals(2, vm.state.value.unreadFromPlayers)

            vm.onTabShown(MessagesTab.SERVER)
            advanceUntilIdle()
            assertEquals(
                42,
                vm.state.value
                    .list(MessagesTab.SERVER)
                    .rows
                    ?.size,
            )

            val conversation = players.rows!!.first { it.message.topic == MessageTopic.Conversation }
            assertTrue(conversation.message.unread)
            vm.open(conversation.message.id)
            advanceUntilIdle()
            assertNotNull(vm.state.value.openRow)
            assertEquals(1, vm.state.value.unreadFromPlayers)
            assertEquals(
                false,
                vm.state.value
                    .list(MessagesTab.PLAYERS)
                    .rows!!
                    .first { it.message.id == conversation.message.id }
                    .message.unread,
            )

            vm.markUnread(conversation.message.id)
            advanceUntilIdle()
            assertNull(vm.state.value.openMessage)
            assertEquals(2, vm.state.value.unreadFromPlayers)

            vm.onTabShown(MessagesTab.SENT)
            advanceUntilIdle()
            assertEquals(
                2,
                vm.state.value
                    .list(MessagesTab.SENT)
                    .rows
                    ?.size,
            )
            assertEquals(
                "To mkvtl",
                vm.state.value
                    .list(MessagesTab.SENT)
                    .rows!!
                    .first()
                    .text.title,
            )

            vm.open(conversation.message.id)
            vm.reply(conversation.message.id, "Safe travels!")
            advanceUntilIdle()
            assertNull(vm.state.value.openMessage)
            // The Sent folder starts again, with the reply at its head.
            vm.onTabShown(MessagesTab.SENT)
            advanceUntilIdle()
            val sent =
                vm.state.value
                    .list(MessagesTab.SENT)
                    .rows!!
            assertEquals(3, sent.size)
            assertEquals("Safe travels!", sent.first().message.text)
        }

    @Test
    fun `load older brings thirty more of the tab's kind`() =
        runTest(dispatcher) {
            val session = sessionFor(demo()).also { it.signIn(Credentials("demo", "pw")) }
            val accounts = Accounts(listOf(session))
            val vm = MessagesViewModel(accounts, GamesStore(accounts), MessagesStore(accounts))
            backgroundScope.launch { vm.state.collect {} }

            vm.onShown()
            vm.onTabShown(MessagesTab.SERVER)
            advanceUntilIdle()
            // One page of 50 held 33 of the server's: enough for the first thirty.
            val first = vm.state.value.list(MessagesTab.SERVER)
            assertEquals(33, first.rows?.size)
            assertTrue(first.hasMore)

            vm.loadOlder(MessagesTab.SERVER)
            advanceUntilIdle()
            val more = vm.state.value.list(MessagesTab.SERVER)
            assertEquals(42, more.rows?.size)
            assertEquals(false, more.hasMore)
        }
}

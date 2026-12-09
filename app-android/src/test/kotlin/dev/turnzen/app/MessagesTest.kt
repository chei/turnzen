package dev.turnzen.app

import dev.turnzen.app.data.Accounts
import dev.turnzen.app.data.GamesStore
import dev.turnzen.app.data.MessagesStore
import dev.turnzen.app.fake.FakeTurnBasedGoServerClient
import dev.turnzen.app.ui.games.GamesViewModel
import dev.turnzen.app.ui.messages.Conversations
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
import kotlin.coroutines.EmptyCoroutineContext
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
            val vm =
                GamesViewModel(
                    accounts,
                    GamesStore(accounts, computeContext = EmptyCoroutineContext),
                    MessagesStore(accounts),
                )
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
    fun `the players' messages are conversations, one per player, with what the user sent`() =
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
            // The demo's 22 messages from players, and the user's two, between three players;
            // the newest conversation first: kito's invitation, then mkvtl's message.
            val chats = vm.state.value.chats
            assertEquals(listOf("kito", "mkvtl", "hana_go"), chats.conversations?.map { it.partner.handle })
            assertEquals(24, chats.conversations!!.sumOf { it.entries.size })
            assertEquals(false, chats.hasMore)
            assertEquals(2, vm.state.value.unreadFromPlayers)

            val mkvtl = chats.conversations!!.single { it.partner.handle == "mkvtl" }
            assertEquals(1, mkvtl.unread)
            // Oldest first, as a chat reads; the user's reply among them, on their side.
            val times = mkvtl.entries.map { it.message.sentAt!! }
            assertEquals(times.sorted(), times)
            assertEquals(
                "Thanks, you too!",
                mkvtl.entries
                    .single { it.mine }
                    .message.text,
            )
            // "About our game" again and again, then "Re: About our game": said once. Then
            // "Our game", a new topic.
            assertEquals(listOf("About our game", "Our game"), mkvtl.entries.mapNotNull { it.subject })

            vm.openConversation(mkvtl.key)
            advanceUntilIdle()
            assertEquals(
                mkvtl.key,
                vm.state.value.openChat
                    ?.key,
            )
            assertEquals(1, vm.state.value.unreadFromPlayers)
            assertEquals(
                0,
                vm.state.value.openChat!!
                    .unread,
            )

            vm.markChatUnread()
            advanceUntilIdle()
            assertNull(vm.state.value.openConversation)
            assertEquals(2, vm.state.value.unreadFromPlayers)

            vm.openConversation(mkvtl.key)
            vm.onDraftChange("Safe travels!")
            vm.send()
            advanceUntilIdle()
            // The chat stays open, the field empties, and the reply is its newest line.
            assertNull(vm.state.value.messageError)
            assertEquals("", vm.state.value.draft)
            val chat = assertNotNull(vm.state.value.openChat)
            assertTrue(chat.last.mine)
            assertEquals("Safe travels!", chat.last.message.text)
            assertEquals(
                "mkvtl",
                vm.state.value.chats.conversations!!
                    .first()
                    .partner.handle,
            )
        }

    @Test
    fun `an invitation is a card in its conversation, answered there with the draft`() =
        runTest(dispatcher) {
            val session = sessionFor(demo()).also { it.signIn(Credentials("demo", "pw")) }
            val accounts = Accounts(listOf(session))
            val vm = MessagesViewModel(accounts, GamesStore(accounts), MessagesStore(accounts))
            backgroundScope.launch { vm.state.collect {} }

            vm.onShown()
            vm.onTabShown(MessagesTab.PLAYERS)
            advanceUntilIdle()
            val kito =
                vm.state.value.chats.conversations!!
                    .first()
            val card = assertNotNull(kito.last.card)
            assertEquals("kito invites you to a game", card.title)
            assertNull(kito.last.subject)
            assertNotNull(kito.openInvitation)

            vm.openConversation(kito.key)
            // Opening reads it, but an invitation stays unread until it is answered.
            advanceUntilIdle()
            assertTrue(
                vm.state.value.openChat!!
                    .last.message.unread,
            )

            vm.onDraftChange("Sorry, too busy.")
            vm.answerInvitation(accept = false)
            advanceUntilIdle()
            val chat = assertNotNull(vm.state.value.openChat)
            assertNull(chat.openInvitation)
            assertEquals("Sorry, too busy.", chat.last.message.text)
            assertTrue(chat.last.mine)
        }

    @Test
    fun `a notification's message opens its conversation once it is listed`() =
        runTest(dispatcher) {
            val session = sessionFor(demo()).also { it.signIn(Credentials("demo", "pw")) }
            val accounts = Accounts(listOf(session))
            val vm = MessagesViewModel(accounts, GamesStore(accounts), MessagesStore(accounts))
            backgroundScope.launch { vm.state.collect {} }

            vm.onShown()
            vm.openWhenListed(MessageId(dgs, "demo-msg-2"))
            assertNull(vm.state.value.openConversation)
            vm.onTabShown(MessagesTab.PLAYERS)
            advanceUntilIdle()
            assertEquals(
                "mkvtl",
                vm.state.value.openChat
                    ?.partner
                    ?.handle,
            )
        }

    @Test
    fun `a subject is shown when the topic changes, whatever its Re prefixes`() {
        assertEquals("Komi", Conversations.subjectKey("Re: RE: re[2]:  Komi "))
        assertEquals("", Conversations.subjectKey("Re:"))
        assertEquals("Rematch?", Conversations.subjectKey("Rematch?"))

        val them = MessageAuthor("22", "mkvtl")
        val me = MessageAuthor("1", "demo")
        var n = 0

        fun msg(
            subject: String,
            from: MessageAuthor?,
            to: MessageAuthor? = null,
        ) = InboxMessage(
            MessageId(dgs, "${++n}"),
            from,
            kotlin.time.Instant.fromEpochSeconds(n * 60L),
            subject,
            "text $n",
            MessageTopic.Conversation,
            canReply = from == them,
            to = to,
        )
        val received = listOf(msg("Komi", them), msg("re: komi", them), msg("Rematch?", them), msg("Re:", them))
        val sent =
            listOf(
                msg(
                    "Re: Komi",
                    me,
                    them,
                ).copy(id = MessageId(dgs, "10"), sentAt = kotlin.time.Instant.fromEpochSeconds(90)),
            )
        val chat = Conversations.build(received, sent).single()
        // Komi (shown, the first), Re: Komi from the user (same), re: komi (same),
        // Rematch? (new), Re: (empty, never shown).
        assertEquals(listOf("Komi", null, null, "Rematch?", null), chat.entries.map { it.subject })
        assertEquals(listOf(false, true, false, false, false), chat.entries.map { it.mine })
        assertEquals("4", chat.replyTarget?.id?.value)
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
            val first = vm.state.value.server
            assertEquals(33, first.rows?.size)
            assertTrue(first.hasMore)

            vm.loadOlder(MessagesTab.SERVER)
            advanceUntilIdle()
            val more = vm.state.value.server
            assertEquals(42, more.rows?.size)
            assertEquals(false, more.hasMore)
        }
}

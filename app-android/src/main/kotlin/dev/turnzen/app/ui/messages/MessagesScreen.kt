package dev.turnzen.app.ui.messages

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.turnzen.app.R
import dev.turnzen.app.ui.common.BackButton
import dev.turnzen.app.ui.common.ErrorMessage
import dev.turnzen.app.ui.common.PillButton
import dev.turnzen.app.ui.theme.colors
import dev.turnzen.goserver.GameId
import dev.turnzen.goserver.MessageId
import kotlinx.coroutines.launch

/**
 * The Messages screen, a detail of the games list as Settings is: three lists side by side,
 * the players' messages, the server's, and the sent ones, a swipe apart like the games tabs.
 * Each shows the newest [MessagesViewModel.PAGE] and loads older ones on request.
 */
@Composable
fun MessagesScreen(
    viewModel: MessagesViewModel,
    showPlayerIcons: Boolean,
    onOpenGame: (GameId) -> Unit,
    onBack: () -> Unit,
    /** A message to open, as a tapped notification asked; [onMessageOpened] once handed over. */
    messageToOpen: MessageId? = null,
    onMessageOpened: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.onShown() }
    LaunchedEffect(messageToOpen) {
        messageToOpen?.let(viewModel::openWhenListed)
        if (messageToOpen != null) onMessageOpened()
    }

    val pagerState = remember { PagerState(currentPage = 0) { MessagesTab.entries.size } }
    val scope = rememberCoroutineScope()
    val shownTab = MessagesTab.entries[pagerState.targetPage]
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collect { viewModel.onTabShown(MessagesTab.entries[it]) }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(
            Modifier.padding(start = 4.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BackButton(onBack)
            Text(
                stringResource(R.string.messages_title),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(start = 4.dp),
            )
        }

        val accent = colors.accent
        val line = colors.line
        Row(
            Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .padding(horizontal = 20.dp)
                .drawWithContent {
                    // The hairline under all three, and the selected tab's underline sliding
                    // over it with the finger, as on the games list.
                    val thickness = TAB_UNDERLINE.dp.toPx()
                    val y = size.height - thickness
                    drawRect(line, topLeft = Offset(0f, y), size = Size(size.width, thickness))
                    drawContent()
                    val position =
                        (pagerState.currentPage + pagerState.currentPageOffsetFraction)
                            .coerceIn(0f, (MessagesTab.entries.size - 1).toFloat())
                    val tabWidth = size.width / MessagesTab.entries.size
                    drawRect(accent, topLeft = Offset(position * tabWidth, y), size = Size(tabWidth, thickness))
                },
        ) {
            MessagesTab.entries.forEach { tab ->
                val count =
                    when (tab) {
                        MessagesTab.PLAYERS -> state.unreadFromPlayers
                        MessagesTab.SERVER -> state.unreadFromServer
                        MessagesTab.SENT -> 0
                    }
                TabLabel(
                    label =
                        stringResource(
                            when (tab) {
                                MessagesTab.PLAYERS -> R.string.messages_tab_players
                                MessagesTab.SERVER -> R.string.messages_tab_server
                                MessagesTab.SENT -> R.string.messages_tab_sent
                            },
                        ),
                    count = count.takeIf { it > 0 },
                    // The server's count is a log's, not a call to answer: quieter.
                    quietCount = tab == MessagesTab.SERVER,
                    selected = shownTab == tab,
                    onClick = { scope.launch { pagerState.animateScrollToPage(tab.ordinal) } },
                )
            }
        }

        HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
            val tab = MessagesTab.entries[page]
            MessagesPage(
                list = state.list(tab),
                tab = tab,
                showIcons = showPlayerIcons,
                serverName = viewModel::serverName,
                onOpen = viewModel::open,
                onLoadOlder = { viewModel.loadOlder(tab) },
                onRetry = { viewModel.onTabShown(tab) },
            )
        }
    }

    state.openRow?.let { row ->
        val uriHandler = LocalUriHandler.current
        MessageSheet(
            row = row,
            serverName = viewModel.serverName(row.message.id.server),
            busy = state.messageBusy,
            error = state.messageError,
            onOpenGame = { id ->
                viewModel.close()
                onOpenGame(id)
            },
            onOpenWeb = uriHandler::openUri,
            onMarkUnread = { viewModel.markUnread(row.message.id) },
            onReply = { viewModel.reply(row.message.id, it) },
            onAnswerInvitation = { accept, text -> viewModel.answerInvitation(row.message.id, accept, text) },
            onClose = viewModel::close,
            sent =
                row.message.id in
                    state
                        .list(MessagesTab.SENT)
                        .rows
                        .orEmpty()
                        .map { it.message.id },
        )
    }
}

@Composable
private fun MessagesPage(
    list: MessagesList,
    tab: MessagesTab,
    showIcons: Boolean,
    serverName: (dev.turnzen.goserver.ServerId) -> String,
    onOpen: (MessageId) -> Unit,
    onLoadOlder: () -> Unit,
    onRetry: () -> Unit,
) {
    val rows = list.rows
    LazyColumn(Modifier.fillMaxSize()) {
        list.problem?.let { problem ->
            item(key = "problem") {
                ErrorMessage(problem, Modifier.padding(horizontal = 20.dp, vertical = 12.dp))
                if (rows == null) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                        PillButton(stringResource(R.string.action_retry), onRetry, Modifier.width(180.dp))
                    }
                }
            }
        }
        when {
            rows == null -> {
                if (list.problem == null) item(key = "loading") { Note(stringResource(R.string.messages_loading)) }
            }

            rows.isEmpty() && !list.hasMore -> {
                item(key = "empty") {
                    Note(
                        stringResource(
                            when (tab) {
                                MessagesTab.PLAYERS -> R.string.messages_empty_players
                                MessagesTab.SERVER -> R.string.messages_empty_server
                                MessagesTab.SENT -> R.string.messages_empty_sent
                            },
                        ),
                        centred = true,
                    )
                }
            }

            else -> {
                items(rows, key = { "${it.message.id.server.value}:${it.message.id.value}" }) { row ->
                    MessageListRow(
                        row = row,
                        serverName = serverName(row.message.id.server),
                        showIcon = showIcons,
                        onClick = { onOpen(row.message.id) },
                    )
                }
                if (list.hasMore) {
                    item(key = "older") {
                        Box(Modifier.fillMaxWidth().padding(vertical = 20.dp), contentAlignment = Alignment.Center) {
                            PillButton(
                                stringResource(
                                    if (list.loading) R.string.messages_loading else R.string.messages_load_older,
                                ),
                                onLoadOlder,
                                Modifier.width(200.dp),
                                enabled = !list.loading,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Note(
    text: String,
    centred: Boolean = false,
) {
    Text(
        text,
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = if (centred) 48.dp else 20.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = colors.ink2,
        textAlign = if (centred) TextAlign.Center else TextAlign.Start,
    )
}

@Composable
private fun RowScope.TabLabel(
    label: String,
    count: Int?,
    quietCount: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val color = if (selected) colors.accent else colors.ink2
    Box(Modifier.weight(1f).fillMaxHeight().clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Row(
            Modifier.padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                color = color,
            )
            if (count != null) {
                Spacer(Modifier.width(6.dp))
                Text(
                    count.toString(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (quietCount) colors.ink2 else color,
                )
            }
        }
    }
}

/** As the games list's tabs. */
private const val TAB_UNDERLINE = 2

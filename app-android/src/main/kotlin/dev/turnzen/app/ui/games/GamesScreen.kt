package dev.turnzen.app.ui.games

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.turnzen.app.R
import dev.turnzen.app.data.PendingAnswer
import dev.turnzen.app.ui.common.Enso
import dev.turnzen.app.ui.common.Formatting
import dev.turnzen.app.ui.common.Hairline
import dev.turnzen.app.ui.common.OutcomeLabel
import dev.turnzen.app.ui.common.PillButton
import dev.turnzen.app.ui.common.PlayerIcon
import dev.turnzen.app.ui.common.ProblemMessage
import dev.turnzen.app.ui.common.ProblemState
import dev.turnzen.app.ui.common.RemainingTimeLabel
import dev.turnzen.app.ui.common.ServerBar
import dev.turnzen.app.ui.common.StoneIcon
import dev.turnzen.app.ui.common.scrollIndicator
import dev.turnzen.app.ui.theme.colors
import dev.turnzen.game.StoneColor
import dev.turnzen.goserver.GameId
import dev.turnzen.goserver.GameSummary
import dev.turnzen.goserver.PendingAction
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GamesScreen(
    viewModel: GamesViewModel,
    tab: GamesTab,
    onTabChange: (GamesTab) -> Unit,
    onOpenGame: (GameId) -> Unit,
    /** Where a server's lapsed sign-in is put right: the account panels in Settings. */
    onSignInAgain: () -> Unit = {},
    /** Opponents' icons on the rows (a setting, on by default). */
    showPlayerIcons: Boolean = true,
    /** The rows' background colours for games just begun, just ended, in scoring (a setting, on by default). */
    showRowColours: Boolean = true,
    /** Conditional answers waiting, by game: a row whose answer is ready says so. */
    pendingAnswers: Map<GameId, PendingAnswer> = emptyMap(),
    /** The shell's ways to Messages and Settings: above the tabs, or at their end in a wide window. */
    account: @Composable () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    // Refresh every time the list is shown: on app start, on returning from a game, and on
    // resume after the app was in the background. Tied to the resumed state rather than to
    // composition so that a game finished while the app was away is not still listed.
    LifecycleResumeEffect(Unit) {
        viewModel.refreshOnShow()
        onPauseOrDispose { viewModel.onHidden() }
    }

    // One scroll position per tab: the lists differ in length, and a single shared
    // LazyGridState re-anchors on its keyed items when the tab switches, which could leave
    // the other list scrolled to the bottom. Each tab now keeps and restores its own place.
    val yourTurnListState = rememberLazyGridState()
    val allListState = rememberLazyGridState()
    val finishedListState = rememberLazyGridState()

    fun listStateFor(page: GamesTab) =
        when (page) {
            GamesTab.YOUR_TURN -> yourTurnListState
            GamesTab.ALL -> allListState
            GamesTab.FINISHED -> finishedListState
        }

    // The tabs are pages side by side, so a sideways swipe moves to the next list. The page
    // the pager comes to rest on is reported back as [tab], which the shell holds (Skip and
    // auto-advance step through that list); a tapped tab scrolls the pager there, and so
    // does a [tab] set from outside, such as by a notification that asks for "Your turn".
    // A plain remember rather than rememberPagerState, which is saved: a page restored from
    // before the list was last shown could disagree with [tab] and win.
    val pagerState = remember { PagerState(currentPage = tab.ordinal) { GamesTab.entries.size } }
    val scope = rememberCoroutineScope()

    fun showTab(target: GamesTab) {
        scope.launch { pagerState.animateScrollToPage(target.ordinal) }
    }

    LaunchedEffect(tab) {
        if (pagerState.targetPage != tab.ordinal) pagerState.animateScrollToPage(tab.ordinal)
    }
    val currentOnTabChange by rememberUpdatedState(onTabChange)
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collect { currentOnTabChange(GamesTab.entries[it]) }
    }
    // The label in the accent colour is the page a swipe is heading for, not the settled
    // one, so a tapped tab lights up at once rather than passing over the tabs in between.
    // The underline below it moves with the finger instead, drawn under the row.
    val shownTab = GamesTab.entries[pagerState.targetPage]

    // Upright, the ways to Messages and Settings stand in a row of their own above the tabs,
    // under the app's name: the three tabs need the whole width of a phone, and squeezed in
    // beside two buttons their labels ran short (December 2026). Turned sideways the window
    // is short and wide, so there the buttons go at the end of the tab row instead, and no
    // wordmark: it cost a fifth of a landscape screen to repeat the name the launcher showed.
    val configuration = LocalConfiguration.current
    val wide = configuration.screenWidthDp > configuration.screenHeightDp
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        val accent = colors.accent
        val line = colors.line
        val surface = colors.surface
        val glint = rememberRefreshGlint(state.checkingFor(shownTab))
        if (!wide) {
            Row(
                Modifier.fillMaxWidth().height(56.dp).padding(start = 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.app_name),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                account()
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .padding(start = if (wide) 12.dp else 20.dp, end = if (wide) 4.dp else 20.dp)
                .drawWithContent {
                    // One hairline under the tabs and the button alike, the selected tab's
                    // accent underline drawn over it.
                    val thickness = TAB_UNDERLINE.dp.toPx()
                    drawRect(line, topLeft = Offset(0f, size.height - thickness), size = Size(size.width, thickness))
                    drawContent()
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .drawWithContent {
                        drawContent()
                        // Where the pager is, in pages, mid-swipe included: the underline slides
                        // under the tabs with the finger, the way Material tabs do. Read while
                        // drawing, so a swipe redraws this line rather than recomposing the row.
                        val position =
                            (pagerState.currentPage + pagerState.currentPageOffsetFraction)
                                .coerceIn(0f, (GamesTab.entries.size - 1).toFloat())
                        val tabWidth = size.width / GamesTab.entries.size
                        val thickness = TAB_UNDERLINE.dp.toPx()
                        val left = position * tabWidth
                        val top = size.height - thickness
                        drawRect(accent, topLeft = Offset(left, top), size = Size(tabWidth, thickness))
                        // A background refresh: a soft paler patch runs along this same
                        // underline, inside it and nowhere else, so the selected tab stays
                        // marked and nothing takes any room.
                        val strength = glint.alpha.value
                        if (strength > 0f) {
                            val width = tabWidth * REFRESH_GLINT_WIDTH
                            val x = left - width + glint.phase.value * (tabWidth + width)
                            clipRect(left, top, left + tabWidth, size.height) {
                                drawRect(
                                    Brush.horizontalGradient(
                                        listOf(Color.Transparent, surface, Color.Transparent),
                                        startX = x,
                                        endX = x + width,
                                    ),
                                    topLeft = Offset(x, top),
                                    size = Size(width, thickness),
                                    alpha = strength * REFRESH_GLINT_STRENGTH,
                                )
                            }
                        }
                    },
            ) {
                GamesTab(
                    label = stringResource(R.string.games_tab_your_turn),
                    count = state.yourTurn?.size,
                    selected = shownTab == GamesTab.YOUR_TURN,
                    onClick = { showTab(GamesTab.YOUR_TURN) },
                )
                GamesTab(
                    label = stringResource(R.string.games_tab_all),
                    count = state.allRunning?.size,
                    selected = shownTab == GamesTab.ALL,
                    onClick = { showTab(GamesTab.ALL) },
                )
                // No count: this tab shows the last few finished games rather than all of them,
                // so any number next to it would count what happened to fit on the screen.
                GamesTab(
                    label = stringResource(R.string.games_tab_finished),
                    count = null,
                    selected = shownTab == GamesTab.FINISHED,
                    onClick = { showTab(GamesTab.FINISHED) },
                )
            }
            if (wide) account()
        }

        Box(Modifier.fillMaxSize()) {
            // Compose's own page snapping, deliberately left at its defaults (a page turns once
            // it is half way over, or on a fling): the behaviour Android users expect, rather
            // than a threshold tuned by feel.
            HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { page ->
                // A list per tab, not one list re-filled: a game on both "Your turn" and "All
                // games" keeps its key across a tab switch, and in a shared list the row would
                // animate from its place in one to its place in the other. The scroll position
                // survives a page leaving the screen, since each tab's LazyGridState is held
                // above the pager.
                val pageTab = GamesTab.entries[page]
                GamesPage(
                    viewModel = viewModel,
                    state = state,
                    tab = pageTab,
                    listState = listStateFor(pageTab),
                    onOpenGame = onOpenGame,
                    onSignInAgain = onSignInAgain,
                    showPlayerIcons = showPlayerIcons,
                    showRowColours = showRowColours,
                    pendingAnswers = pendingAnswers,
                )
            }
        }
    }
}

/** Where the refresh glint is: how strongly it shows, and how far along the underline it is. */
private class RefreshGlint(
    val alpha: State<Float>,
    val phase: State<Float>,
)

/**
 * The background refresh, shown on the selected tab's underline, so the list moving a moment
 * after it is shown is expected rather than a surprise. Held back for
 * [REFRESH_GLINT_DELAY_MILLIS], so an answer that comes at once shows nothing; once up, kept
 * for [REFRESH_GLINT_MIN_MILLIS], so it never blinks. It fades in and out rather than pops.
 * The values are read while drawing, so the sweep redraws the underline rather than
 * recomposing the tabs.
 */
@Composable
private fun rememberRefreshGlint(busy: Boolean): RefreshGlint {
    var shownAt by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(busy) {
        val at = shownAt
        if (busy) {
            if (at == null) {
                delay(REFRESH_GLINT_DELAY_MILLIS)
                shownAt = SystemClock.uptimeMillis()
            }
        } else if (at != null) {
            delay((at + REFRESH_GLINT_MIN_MILLIS - SystemClock.uptimeMillis()).coerceAtLeast(0))
            shownAt = null
        }
    }
    val alpha =
        animateFloatAsState(
            targetValue = if (shownAt != null) 1f else 0f,
            animationSpec = tween(REFRESH_GLINT_FADE_MILLIS),
            label = "refresh glint",
        )
    val phase = remember { Animatable(0f) }
    // Sweeps only while shown, so an idle screen draws no frames. It finishes the sweep it is
    // on while fading out, rather than freezing in place.
    val running = shownAt != null
    LaunchedEffect(running) {
        if (running) {
            while (true) {
                phase.snapTo(0f)
                phase.animateTo(1f, tween(REFRESH_GLINT_SWEEP_MILLIS, easing = LinearEasing))
            }
        } else if (phase.value > 0f) {
            phase.animateTo(1f, tween(((1f - phase.value) * REFRESH_GLINT_SWEEP_MILLIS).toInt(), easing = LinearEasing))
        }
    }
    return remember { RefreshGlint(alpha, phase.asState()) }
}

/** One tab's list: a page of the pager on the games screen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GamesPage(
    viewModel: GamesViewModel,
    state: GamesUiState,
    tab: GamesTab,
    listState: LazyGridState,
    onOpenGame: (GameId) -> Unit,
    onSignInAgain: () -> Unit,
    showPlayerIcons: Boolean,
    showRowColours: Boolean,
    pendingAnswers: Map<GameId, PendingAnswer>,
) {
    val uriHandler = LocalUriHandler.current
    val games = state.listFor(tab)
    val arrivals = state.arrivalsFor(tab)

    // The archive is fetched the first time it is looked at, not with every refresh: a
    // finished game does not change, so there is nothing to poll for. A page is composed
    // as soon as a swipe brings it into view, so the fetch starts before the swipe ends.
    LaunchedEffect(tab) { viewModel.onTabShown(tab) }

    // The rows the list draws. It trails [games] so that a new game is never slipped in
    // somewhere out of sight: the list is first taken to its top, and only then does the new
    // row go in, pushing the others down while it lights up. That happens wherever the list
    // was scrolled to, since a new game is what the user should look at next; any other
    // change goes straight in, and a list scrolled down keeps its place. A tab opened with
    // new rows waiting starts without them, so they come in the same way.
    var shown by remember { mutableStateOf(games?.filterNot { it.id in arrivals }) }
    LaunchedEffect(listState, games) {
        val shownIds = shown?.mapTo(HashSet()) { it.id }
        if (shownIds != null && games.orEmpty().any { it.id in arrivals && it.id !in shownIds }) {
            listState.animateScrollToItem(0)
        }
        shown = games
    }

    // A list at its top stays at its top when rows go in above the first one. Left alone,
    // the LazyColumn keeps the row that was first in view where it is, which pushes the new
    // row up out of sight. Run on apply, before the layout that takes in the new rows, so
    // the request replaces that anchoring. It asks for the position the list already has,
    // so the rows below still slide down rather than jump. The problem lines go in above the
    // first row too: a pull-to-refresh takes them down and a failed one puts them back, which
    // would otherwise land them just above the screen on a list long enough to scroll.
    DisposableEffect(listState, shown, state.allProblems) {
        if (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) {
            listState.requestScrollToItem(0)
        }
        onDispose {}
    }

    PullToRefreshBox(
        isRefreshing = state.refreshing && games != null,
        onRefresh = { viewModel.refresh(tab) },
        modifier = Modifier.fillMaxSize(),
    ) {
        // A grid rather than a column so that a wide window — a phone turned sideways —
        // shows games side by side instead of stretching each row across the screen and
        // fitting three. A portrait phone is narrower than two columns, so it keeps one.
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = MIN_COLUMN_WIDTH.dp),
            state = listState,
            modifier = Modifier.fillMaxSize().scrollIndicator(listState),
        ) {
            val problem = state.problem
            val rows = shown
            when {
                // Nothing has ever loaded, so the problem is the whole screen: give
                // it the empty state's shape and an explicit Try again, rather than a
                // line of red text over an otherwise blank list.
                rows == null && problem != null -> {
                    item(span = fullLine) { ProblemState(problem, onRetry = { viewModel.refresh(tab) }) }
                }

                else -> {
                    // A list is on screen, so a problem is only why it — or one
                    // server's part of it — has not changed; one line each above it,
                    // and pull-to-refresh is the retry. A server that signed the user
                    // out says so, with the way back in.
                    state.allProblems.forEach { line ->
                        item(span = fullLine) {
                            val signedOut = line in state.signedOut
                            ProblemMessage(
                                line,
                                Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                                onRetry = if (signedOut) onSignInAgain else null,
                                retryLabel =
                                    if (signedOut) {
                                        stringResource(
                                            R.string.games_sign_in_again,
                                        )
                                    } else {
                                        null
                                    },
                            )
                        }
                    }
                    when {
                        rows == null -> {
                            item(span = fullLine) { LoadingRow() }
                        }

                        rows.isEmpty() -> {
                            item(span = fullLine) { EmptyState(tab) }
                        }

                        else -> {
                            // Keyed by server too: both servers number their games.
                            items(rows, key = { "${it.id.server.value}:${it.id.value}" }) { game ->
                                GameRow(
                                    game = game,
                                    serverName = viewModel.serverName(game.id),
                                    showIcon = showPlayerIcons,
                                    mark = state.markFor(tab, game),
                                    showColour = showRowColours,
                                    arrived = game.id in arrivals,
                                    answerReady =
                                        pendingAnswers[game.id]
                                            ?.takeIf { it.waitingIn(game) }
                                            ?.answerLabel,
                                    // Why a game just begun is here, while it shows as begun.
                                    reason =
                                        state.beginnings[game.id]
                                            ?.takeIf { state.markFor(tab, game) == RowMark.BEGUN },
                                    onArrivalShown = { viewModel.onArrivalShown(game.id) },
                                    onClick = {
                                        // A board Turnzen cannot draw opens where it can be played.
                                        if (game.onlyOnWeb) {
                                            viewModel.gameUrl(game.id)?.let(uriHandler::openUri)
                                        } else {
                                            onOpenGame(game.id)
                                        }
                                    },
                                    // Placement only. A row that appears or leaves
                                    // does so at once: with a fade here, every row
                                    // would also fade in on arriving at the screen
                                    // and on every tab switch, on top of the
                                    // navigation transition already playing.
                                    modifier =
                                        Modifier.animateItem(
                                            fadeInSpec = null,
                                            fadeOutSpec = null,
                                            placementSpec =
                                                tween(
                                                    SLIDE_MILLIS,
                                                    easing = FastOutSlowInEasing,
                                                ),
                                        ),
                                )
                            }
                            // The archive's tail is short on purpose; more on request.
                            if (tab == GamesTab.FINISHED && state.finishedHasMore) {
                                item(span = fullLine, key = "finished-older") {
                                    Box(
                                        Modifier.fillMaxWidth().padding(vertical = 20.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        PillButton(
                                            stringResource(R.string.games_load_older),
                                            viewModel::loadOlderFinished,
                                            Modifier.width(200.dp),
                                            enabled = !state.checkingFinished,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RowScope.GamesTab(
    label: String,
    count: Int?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val color = if (selected) colors.accent else colors.ink2
    // The hairline under the tab is the row's, drawn under the account button too.
    Box(
        Modifier.weight(1f).fillMaxHeight().clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // One line, always: on a narrow phone the label is clipped rather than wrapped.
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                color = color,
                maxLines = 1,
                softWrap = false,
            )
            if (count != null) {
                Spacer(Modifier.width(6.dp))
                Text(
                    count.toString(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = color,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun LoadingRow() {
    Text(
        "Checking your games…",
        Modifier.fillMaxWidth().padding(20.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = colors.ink2,
    )
}

@Composable
private fun EmptyState(
    tab: GamesTab,
    /** Messages stand above it: no need to bring it down to the middle of the screen. */
    compact: Boolean = false,
) {
    val title =
        when (tab) {
            GamesTab.YOUR_TURN -> stringResource(R.string.games_empty_title)
            GamesTab.ALL -> stringResource(R.string.games_empty_all_title)
            GamesTab.FINISHED -> stringResource(R.string.games_empty_finished_title)
        }
    Column(
        Modifier.fillMaxWidth().padding(top = emptyTop(tab, compact), start = 20.dp, end = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Nothing waiting is the calm state, so it gets the ensō; the other tabs keep the stone.
        if (tab == GamesTab.YOUR_TURN) {
            Enso(220.dp)
            // Air between the circle and the line under it, or the two crowd each other.
            Spacer(Modifier.height(44.dp))
        } else {
            StoneIcon(StoneColor.WHITE, 44.dp)
            Spacer(Modifier.height(28.dp))
        }
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
    }
}

/** Room above the empty state; the ensō is tall, so it starts higher to stay mid-screen. */
private fun emptyTop(
    tab: GamesTab,
    compact: Boolean,
) = when {
    tab == GamesTab.YOUR_TURN && compact -> 24.dp
    tab == GamesTab.YOUR_TURN -> 96.dp
    compact -> 48.dp
    else -> 160.dp
}

/**
 * How long the wash over a new row takes to arrive, and how long it takes to leave. It is
 * deliberately lopsided: the colour appears faster than the eye can follow, then drains
 * slowly enough to be watched on the way out, which is what points at the row. A flash of
 * equal halves reads as a rendering glitch instead — and one too short to catch is over
 * before a gaze that started elsewhere can reach it.
 *
 * Both are scaled by the system animation setting, so turning animations off skips this.
 */
private const val FLASH_IN_MILLIS = 120
private const val FLASH_OUT_MILLIS = 700

/**
 * How long the rows under a new one take to move out of its way. Long enough to be read as
 * the list making room — a row arriving with no warning at the top, shoving everything down
 * between two frames, is the thing that makes a refreshed list hard to follow — and short
 * enough to be over while the new row is still lit: the movement hands the eye to the
 * colour rather than competing with it.
 */
private const val SLIDE_MILLIS = 300

/** A row narrower than this squeezes the clock into the opponent's name; two fit side by side in landscape. */
private const val MIN_COLUMN_WIDTH = 340

/** The line under the tabs, in dp: grey across all three, accent under the selected one. */
private const val TAB_UNDERLINE = 2

/**
 * The background refresh's glint on the selected tab's underline: how it comes and goes, how
 * long one pass takes, its width as a share of the tab, and how pale it makes the line (1 would
 * let the surface right through at its middle).
 */
private const val REFRESH_GLINT_DELAY_MILLIS = 300L
private const val REFRESH_GLINT_MIN_MILLIS = 500L
private const val REFRESH_GLINT_FADE_MILLIS = 150
private const val REFRESH_GLINT_SWEEP_MILLIS = 1400
private const val REFRESH_GLINT_WIDTH = 0.4f
private const val REFRESH_GLINT_STRENGTH = 0.6f

/** The opponent's picture: two lines of text tall, so the row keeps its height. */
private const val ICON_SIZE = 36

/** Messages and the empty state run across every column. */
private val fullLine: LazyGridItemSpanScope.() -> GridItemSpan = { GridItemSpan(maxLineSpan) }

@Composable
private fun GameRow(
    game: GameSummary,
    serverName: String,
    showIcon: Boolean,
    mark: RowMark,
    /** Off, the row keeps the page's colour whatever [mark] says; TalkBack still says it. */
    showColour: Boolean,
    arrived: Boolean,
    /** "N16": a conditional answer waits in this game. */
    answerReady: String?,
    /** Why the game is on the list, in place of its second line: "Challenge · Ladder #119 …". */
    reason: String?,
    onArrivalShown: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // A row a background refresh brought in lights up once, then fades back into the page.
    // It plays on arrival and is reported back as played, so it never repeats on the next
    // look at the list.
    val flash = remember { Animatable(0f) }
    LaunchedEffect(arrived) {
        if (!arrived) return@LaunchedEffect
        flash.animateTo(1f, tween(FLASH_IN_MILLIS, easing = LinearEasing))
        flash.animateTo(0f, tween(FLASH_OUT_MILLIS, easing = LinearEasing))
        onArrivalShown()
    }
    // A game just begun flashes in its own green and drains to its tint; a blue flash over
    // a green row read as the wrong colour.
    val flashColor = if (showColour && mark == RowMark.BEGUN) colors.rowBegunFlash else colors.accentSoft
    // A game not opened since it began, or since it ended, keeps a quiet tint until it is:
    // unlike the flash, it says something about the game, not about the last refresh.
    val background =
        when (if (showColour) mark else RowMark.NONE) {
            RowMark.BEGUN -> colors.rowBegun
            RowMark.ENDED -> colors.rowEnded
            RowMark.SCORING -> colors.rowScoring
            RowMark.NONE -> colors.surface
        }
    val markText =
        when (mark) {
            RowMark.BEGUN -> stringResource(R.string.games_mark_begun)

            RowMark.ENDED -> stringResource(R.string.games_mark_ended)

            // The row already says "scoring" in words.
            RowMark.SCORING, RowMark.NONE -> null
        }

    // Opaque, not transparent over the window: rows are drawn in list order, so a row
    // sliding down is drawn over the row arriving above it and uncovers it on the way, and
    // the list reads as making room. Left see-through, the two would ghost through each
    // other for the length of the slide. The tints are opaque colours for the same reason.
    Column(
        modifier
            .fillMaxWidth()
            .background(background)
            .clickable(onClick = onClick)
            // The colour bar says which server this is to the eye, and the tint what is new
            // about the game; this says both to TalkBack.
            .semantics { stateDescription = listOfNotNull(markText, "on $serverName").joinToString(", ") },
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(72.dp)
                // Read in the draw phase rather than as composable state: the fade then
                // repaints the row without recomposing or re-laying-out anything. Placed
                // before the padding, so the wash runs the full width of the screen.
                .drawBehind { if (flash.value > 0f) drawRect(flashColor, alpha = flash.value) },
        ) {
            // The server's mark sits in the margin, so the text keeps its column whether one
            // server is signed in or two.
            ServerBar(game.id.server, Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
            GameRowContent(game, showIcon, answerReady, reason)
        }
        Box(Modifier.padding(horizontal = 20.dp)) { Hairline() }
    }
}

@Composable
private fun GameRowContent(
    game: GameSummary,
    showIcon: Boolean,
    answerReady: String?,
    reason: String?,
) {
    Row(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showIcon) {
            PlayerIcon(
                game.opponent.iconUrl,
                game.opponent.handle,
                game.id.server,
                size = ICON_SIZE.dp,
            )
            Spacer(Modifier.width(12.dp))
        }
        // The text and what stands right of it, centred in the row as one block. An outcome
        // sits on the name's baseline whether or not a rating line follows it, so the
        // column of outcomes stays level down the list; a clock, always one line, is
        // centred against the two lines beside it.
        Row(Modifier.weight(1f)) {
            GameRowText(game, answerReady, reason, Modifier.weight(1f).alignBy(FirstBaseline))
            Spacer(Modifier.width(12.dp))
            // A finished game has no clock to show; what it has instead is how it went.
            if (game.isFinished) {
                OutcomeLabel(game.result, game.myColor, game.ratingChange, Modifier.alignBy(FirstBaseline))
            } else {
                RemainingTimeLabel(
                    game.remainingTime,
                    Modifier.align(Alignment.CenterVertically),
                    muted = !game.isMyTurn,
                )
            }
        }
    }
}

@Composable
private fun GameRowText(
    game: GameSummary,
    answerReady: String?,
    reason: String?,
    modifier: Modifier = Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        // One line, always: a name wrapped under a long outcome ("Won by resignation")
        // pushed the line below out of the row. The handle gives way, the rank does not.
        Row {
            Text(
                game.opponent.handle,
                Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            game.opponent.rank?.takeIf { it.isNotBlank() }?.let { rank ->
                Text(
                    " ($rank)",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        // A game just begun says why it is here, from the server's message about it: the
        // message itself is then only a log entry on the Messages screen.
        if (reason != null) {
            Text(
                reason,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.ink2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            return@Column
        }
        // The date is the part a glance at the list is for, so when a long outcome on the
        // right squeezes this line it is the board and move count that give way, not it.
        Row {
            val progress =
                when {
                    // A board this app cannot draw: say where it can be seen.
                    game.onlyOnWeb -> stringResource(R.string.games_on_the_web)

                    // A finished game gets nothing here. How long it ran is a detail
                    // the board shows, and OGS's game list does not say it at all, so a
                    // count would set the two servers' rows apart; "finished" would say
                    // what the tab and the outcome beside it already say.
                    game.isFinished -> null

                    // A game in scoring is not waiting for a move either, and
                    // saying "move 22" would send the user looking for one.
                    game.pendingAction == PendingAction.SCORE -> stringResource(R.string.games_scoring)

                    // An answer waits to be played: that is the news about this game.
                    answerReady != null -> stringResource(R.string.games_answer_ready, answerReady)

                    else -> stringResource(R.string.games_move, game.moveNumber)
                }
            Text(
                listOfNotNull(Formatting.boardSize(game.boardSize, game.handicap, game.boardHeight), progress)
                    .joinToString(", "),
                Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.ink2,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                ", ${Formatting.relative(game.lastMoveAt)}",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.ink2,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

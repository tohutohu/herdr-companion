package com.tohutohu.herdrcompanion.ui.sessions

import com.tohutohu.herdrcompanion.ui.projects.SessionNotifyMark
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.StickyNote2
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tohutohu.herdrcompanion.ui.changedInPlace
import com.tohutohu.herdrcompanion.ui.itemPlacementSpec
import com.tohutohu.herdrcompanion.ui.pausePlacementOnChange
import com.tohutohu.herdrcompanion.model.SessionUiModel
import com.tohutohu.herdrcompanion.ui.agentSettingsLabel
import com.tohutohu.herdrcompanion.ui.contextLabel
import com.tohutohu.herdrcompanion.ui.exceptBottom
import com.tohutohu.herdrcompanion.ui.BACKGROUND_SYMBOL
import com.tohutohu.herdrcompanion.ui.backgroundLabel
import com.tohutohu.herdrcompanion.ui.statusStyle
import kotlinx.coroutines.flow.filter

private val FAB_CLEARANCE = 88.dp

const val NO_NOTIFYING_SESSIONS = "通知オンのセッションはありません。"

/**
 * Pure session-list rendering. Data access, lifecycle polling and Android
 * actions are supplied by [SessionListRoute] through state and events.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun SessionListScreen(
    state: SessionListUiState,
    onAction: (SessionListAction) -> Unit,
    topContent: @Composable () -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    sessionContextMenu: @Composable (SessionListItemUiState, @Composable () -> Unit) -> Unit = { _, content -> content() },
    selection: SessionSelection = rememberSessionSelection(),
    showTopBar: Boolean = true,
    showNewSessionFab: Boolean = true,
    /** Called as the list nears its end while [SessionListUiState.hasMore] is set. */
    onLoadMore: () -> Unit = {},
    notifyFilter: SessionNotifyFilter = SessionNotifyFilter.ALL,
    /** Shows the filter button in the top bar when set. */
    onNotifyFilterChange: ((SessionNotifyFilter) -> Unit)? = null,
) {
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val searchFocusRequester = remember { FocusRequester() }
    LaunchedEffect(searchOpen) {
        if (searchOpen) searchFocusRequester.requestFocus()
    }

    val sessions = state.sessions.filterNotify(notifyFilter).filterSessionSearch(query)
    // A row grows when its last message wraps onto a second line.
    val rowsResized = pausePlacementOnChange(sessions) { a, b -> changedInPlace(a, b) { it.session.id } }
    val pendingStarts = state.pendingStarts.filter { it.matchesSessionSearch(query) }
    val refs = remember(sessions) { sessions.map { it.session.toSessionRef() } }
    LaunchedEffect(refs) { selection.keepOnly(refs.map { it.id }) }

    // Keyed items keep the scroll anchor, which would hide sessions that
    // appear above the first row; stay at the top while the user is there.
    val listState = rememberLazyListState()
    var pinnedToTop by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }.filter { !it }.collect {
            pinnedToTop = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
        }
    }
    val firstId = sessions.firstOrNull()?.session?.id
    LaunchedEffect(firstId) {
        if (pinnedToTop && !selection.active) listState.scrollToItem(0)
    }
    val nearEnd by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - 6
        }
    }
    LaunchedEffect(nearEnd, state.hasMore, state.sessions.size) {
        if (nearEnd && state.hasMore) onLoadMore()
    }

    Scaffold(
        topBar = {
            if (showTopBar || selection.active) {
                SwitchingTopBar(
                    selecting = selection.active,
                    selectionBar = {
                        SelectionTopBar(
                            selection = selection,
                            all = refs,
                            onArchive = { selected -> onAction(SessionListAction.Archive(selected)) },
                            onUnarchive = { selected -> onAction(SessionListAction.Unarchive(selected)) },
                            onResume = { onAction(SessionListAction.Resume(it)) },
                            onSetColor = { selected, color -> onAction(SessionListAction.SetColor(selected, color)) },
                            colors = sessions.associate { it.session.id to it.color },
                        )
                    },
                ) {
                    if (showTopBar) {
                        if (searchOpen) {
                            SessionSearchTopBar(
                                query = query,
                                focusRequester = searchFocusRequester,
                                onQueryChange = { query = it },
                                onClose = {
                                    query = ""
                                    searchOpen = false
                                },
                            )
                        } else {
                            TopAppBar(
                                title = { Text("Sessions") },
                                actions = {
                                    onNotifyFilterChange?.let {
                                        SessionNotifyFilterButton(
                                            notifyFilter,
                                            it,
                                            needsInputCount = state.sessions.count { row -> row.session.needsInput },
                                        )
                                    }
                                    IconButton(onClick = { searchOpen = true }) {
                                        Icon(Icons.Default.Search, contentDescription = "Search sessions")
                                    }
                                    IconButton(onClick = { onAction(SessionListAction.OpenArchived) }) {
                                        Icon(Icons.Default.Inventory2, contentDescription = "Archived sessions")
                                    }
                                    IconButton(onClick = { onAction(SessionListAction.OpenSettings) }) {
                                        Icon(Icons.Default.Settings, contentDescription = "Settings")
                                    }
                                },
                            )
                        }
                    }
                }
            }
        },
        snackbarHost = snackbarHost,
        floatingActionButton = {
            if (showNewSessionFab) {
                AnimatedVisibility(
                    visible = !selection.active,
                    enter = scaleIn() + fadeIn(),
                    exit = scaleOut() + fadeOut(),
                ) {
                    ExtendedFloatingActionButton(
                        onClick = { onAction(SessionListAction.OpenNewSession) },
                        icon = { Icon(Icons.Default.Add, contentDescription = null) },
                        text = { Text("New session") },
                    )
                }
            }
        },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = state.isRefreshing,
            onRefresh = { onAction(SessionListAction.Refresh) },
            modifier = Modifier.padding(padding.exceptBottom()).consumeWindowInsets(padding).fillMaxSize(),
        ) {
            Column(Modifier.fillMaxSize()) {
                topContent()
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = listState,
                    contentPadding = PaddingValues(bottom = padding.calculateBottomPadding() + FAB_CLEARANCE),
                ) {
                    state.error?.let {
                        item(key = "error") {
                            Text(
                                it,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.animateItem().padding(16.dp),
                            )
                        }
                    }
                    if (!state.isLoaded && state.error == null) {
                        item(key = "loading") {
                            LinearProgressIndicator(Modifier.fillMaxWidth().animateItem())
                        }
                    }
                    if (state.isLoaded && sessions.isEmpty() && pendingStarts.isEmpty() && state.error == null && !state.hasMore) {
                        item(key = "empty") {
                            Text(
                                when {
                                    query.isNotBlank() -> "No matching sessions."
                                    notifyFilter != SessionNotifyFilter.ALL && state.sessions.isNotEmpty() -> emptyFilteredMessage(notifyFilter)
                                    else -> state.emptyMessage
                                },
                                modifier = Modifier.animateItem().padding(16.dp),
                            )
                        }
                    }
                    items(pendingStarts, key = { "starting:${it.id}" }) { entry ->
                        Column(
                            Modifier
                                .animateItem()
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = {
                                        entry.sessionId?.let { onAction(SessionListAction.OpenSession(it)) }
                                            ?: onAction(SessionListAction.OpenStarting(entry.id))
                                    },
                                )
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(entry.cwd.substringAfterLast('/'), style = MaterialTheme.typography.titleMedium)
                            Text(entry.prompt, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(entry.label, style = MaterialTheme.typography.labelMedium)
                            if (entry.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        HorizontalDivider()
                    }
                    items(sessions, key = { it.session.id }) { item ->
                        SessionItem(
                            item = item,
                            selection = selection,
                            busy = item.session.id in state.busySessionIds,
                            engaged = item.session.id in state.engagedSessionIds,
                            pausePlacement = rowsResized,
                            onOpen = { onAction(SessionListAction.OpenSession(it)) },
                            onArchive = { onAction(SessionListAction.Archive(listOf(it))) },
                            onUnarchive = { onAction(SessionListAction.Unarchive(listOf(it))) },
                            sessionContextMenu = sessionContextMenu,
                        )
                    }
                    if (state.hasMore) {
                        item(key = "more") {
                            Box(Modifier.animateItem().fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(Modifier.size(24.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A list entry with its already formatted display time. */
@Composable
fun LazyItemScope.SessionItem(
    item: SessionListItemUiState,
    selection: SessionSelection,
    busy: Boolean,
    engaged: Boolean,
    /** While a row resizes in place; see [pausePlacementOnChange]. */
    pausePlacement: Boolean = false,
    onOpen: (String) -> Unit,
    onArchive: (SessionRef) -> Unit,
    onUnarchive: (SessionRef) -> Unit,
    sessionContextMenu: @Composable (SessionListItemUiState, @Composable () -> Unit) -> Unit = { _, content -> content() },
) {
    val s = item.session
    val ref = s.toSessionRef()
    sessionContextMenu(item) {
        Column(Modifier.animateItem(placementSpec = itemPlacementSpec(pausePlacement))) {
            SwipeableSessionRow(
                action = swipeActionFor(ref),
                engaged = engaged,
                busy = busy,
                enabled = !selection.active,
                onSwipe = { if (ref.archived) onUnarchive(ref) else onArchive(ref) },
            ) {
                SessionRow(
                    s = s,
                    relativeUpdatedAt = item.relativeUpdatedAt,
                    color = item.color,
                    selected = rowShownSelected(item.selected, selection.active, selection.contains(s.id)),
                    selecting = selection.active,
                    onClick = { if (selection.active) selection.toggle(s.id) else onOpen(s.id) },
                    onLongClick = { selection.toggle(s.id) },
                )
            }
            HorizontalDivider()
        }
    }
}

/**
 * While selecting, a row shows only whether it is checked; the list's own
 * highlight (e.g. the sessions open in Mac UI panes) would otherwise look checked.
 */
internal fun rowShownSelected(highlighted: Boolean, selecting: Boolean, checked: Boolean): Boolean =
    if (selecting) checked else highlighted

/** Fades between the screen's own app bar and the selection bar. */
@Composable
fun SwitchingTopBar(selecting: Boolean, selectionBar: @Composable () -> Unit, bar: @Composable () -> Unit) {
    AnimatedContent(
        targetState = selecting,
        transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(120)) },
        label = "topBar",
    ) { active ->
        if (active) selectionBar() else bar()
    }
}

/** A session; long press starts a selection for the batch actions. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SessionRow(
    s: SessionUiModel,
    relativeUpdatedAt: String,
    selected: Boolean,
    selecting: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    color: SessionColor? = null,
) {
    val style = statusStyle(s.status)
    val background by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.secondaryContainer
        else color?.tint?.copy(alpha = 0.12f)?.compositeOver(MaterialTheme.colorScheme.surface)
            ?: MaterialTheme.colorScheme.surface,
        label = "rowBackground",
    )
    Box {
        Column(
            Modifier
                .fillMaxWidth()
                .background(background)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Select session")
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    AnimatedVisibility(
                        visible = selecting,
                        enter = expandHorizontally() + fadeIn(),
                        exit = shrinkHorizontally() + fadeOut(),
                    ) {
                        Icon(
                            if (selected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                            contentDescription = null,
                            tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            modifier = Modifier.padding(end = 6.dp).size(16.dp),
                        )
                    }
                    if (s.unread) {
                        Spacer(
                            Modifier
                                .size(8.dp)
                                .background(MaterialTheme.colorScheme.primary, CircleShape)
                                .semantics { contentDescription = "Unread messages" },
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(s.providerName, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                    listOfNotNull(agentSettingsLabel(s.model, s.effort, s.mode), contextLabel(s.contextUsedPercent))
                        .joinToString(" · ")
                        .takeIf { it.isNotEmpty() }
                        ?.let {
                            Text(
                                " · $it",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    Text(
                        "  $relativeUpdatedAt",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                if (s.background.isNotEmpty()) {
                    Text(
                        "$BACKGROUND_SYMBOL ${s.background.size} bg",
                        color = MaterialTheme.colorScheme.tertiary,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .semantics { contentDescription = backgroundLabel(s.background.size) },
                    )
                }
                Text(
                    "${style.symbol} ${style.label}",
                    color = style.color,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 8.dp),
                )
                SessionNotifyMark(s, Modifier.padding(start = 6.dp))
            }
            Text(
                s.project.ifBlank { s.cwd ?: s.id },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (s.unread) FontWeight.Bold else FontWeight.SemiBold,
            )
            s.title?.takeIf { it.isNotBlank() }?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (s.unread) FontWeight.SemiBold else null,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            s.lastMessage?.takeIf { it.isNotBlank() }?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = if (s.unread) FontWeight.Medium else null,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (s.notes.isNotEmpty()) SessionRowNotes(s.notes)
        }
        if (color != null) {
            Box(Modifier.matchParentSize()) {
                Spacer(
                    Modifier.fillMaxHeight().width(4.dp).background(color.tint)
                        .semantics { contentDescription = "Session color: ${color.label}" },
                )
            }
        }
    }
}

/** How many of a session's latest notes its row shows; older ones are counted. */
internal const val ROW_NOTES_SHOWN = 2

/**
 * The latest notes left on the session (`hc note`), oldest first as on the
 * session screen, so the list shows what each session is waiting for
 * without opening it.
 */
@Composable
private fun SessionRowNotes(notes: List<String>) {
    val shown = notes.takeLast(ROW_NOTES_SHOWN)
    Column(Modifier.padding(top = 2.dp).testTag("sessionRowNotes")) {
        shown.forEach { text ->
            Row(Modifier.padding(vertical = 1.dp), verticalAlignment = Alignment.Top) {
                Icon(
                    Icons.AutoMirrored.Outlined.StickyNote2,
                    contentDescription = "Note",
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.padding(top = 1.dp).size(14.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (notes.size > shown.size) {
            Text(
                moreNotesLabel(notes.size - shown.size),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 20.dp),
            )
        }
    }
}

internal fun moreNotesLabel(count: Int) = if (count == 1) "+1 more note" else "+$count more notes"

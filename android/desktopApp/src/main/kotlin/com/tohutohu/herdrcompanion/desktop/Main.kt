package com.tohutohu.herdrcompanion.desktop

import com.tohutohu.herdrcompanion.ui.sessions.emptyFilteredMessage
import com.tohutohu.herdrcompanion.ui.sessions.SessionNotifyFilter
import com.tohutohu.herdrcompanion.ui.sessions.SessionNotifyFilterButton
import com.tohutohu.herdrcompanion.ui.sessions.filterNotify
import com.tohutohu.herdrcompanion.ui.sessions.NEEDS_INPUT_COLOR
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.NotificationImportant
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import coil3.compose.setSingletonImageLoaderFactory
import com.tohutohu.herdrcompanion.data.api.GatewayApi
import com.tohutohu.herdrcompanion.data.AgentPreset
import com.tohutohu.herdrcompanion.data.removePreset
import com.tohutohu.herdrcompanion.data.upsertPreset
import com.tohutohu.herdrcompanion.model.SessionUiModel
import com.tohutohu.herdrcompanion.ui.detail.SessionDetailAction
import com.tohutohu.herdrcompanion.ui.detail.SessionDetailScreen
import com.tohutohu.herdrcompanion.ui.newsession.AgentPresetEditorDialog
import com.tohutohu.herdrcompanion.ui.newsession.presetDetails
import com.tohutohu.herdrcompanion.ui.newsession.presetTitle
import com.tohutohu.herdrcompanion.ui.sessions.SessionListAction
import com.tohutohu.herdrcompanion.ui.sessions.SessionListScreen
import com.tohutohu.herdrcompanion.ui.sessions.SessionListUiState
import com.tohutohu.herdrcompanion.ui.sessions.SessionRef
import com.tohutohu.herdrcompanion.ui.theme.SharedTheme
import java.awt.Cursor
import java.awt.Frame
import java.awt.Rectangle
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowEvent
import java.awt.event.WindowStateListener
import javax.imageio.ImageIO
import kotlin.math.abs

private val MIN_SIDEBAR_WIDTH = 240.dp
private val MIN_DETAIL_WIDTH = 420.dp
private val MIN_SPLIT_DETAIL_WIDTH = 300.dp

/** How far a pane header is dragged up or down before the pane leaves for its own window. */
private val PANE_TEAR_OFF_DISTANCE = 48.dp

/** Height in points of the strip at the top of the split area, the panes' top bars, that takes a dragged-out pane back. */
private const val PANE_DROP_STRIP_HEIGHT = 60

/** Where the pointer holds a torn-off window below its top edge, in points: on the macOS title bar. */
private const val TORN_OFF_GRAB_Y = 14

fun main() {
    val instanceLock = DesktopInstanceLock.tryAcquire()
    if (instanceLock == null) {
        DesktopInstanceLock.activateExisting()
        return
    }
    try {
        application {
            val restored = remember { DesktopPreferences.loadWindow() }
            val windowState = rememberWindowState(
                placement = restored.placement(),
                position = restored.position(),
                width = restored.width.dp,
                height = restored.height.dp,
            )
            // Shared by the main window and the detached session windows.
            val connectionSource = remember { DesktopConnectionSource() }
            val http = remember { DesktopHttp.client() }
            val api = remember { GatewayApi(http) { connectionSource.current.settings } }
            val appState = remember {
                DesktopAppState(
                    connectionSource = connectionSource,
                    api = api,
                    http = http,
                    onLayoutChanged = DesktopPreferences::saveLayout,
                )
            }
            setSingletonImageLoaderFactory { context ->
                desktopImageLoader(context, http) { connectionSource.current.settings }
            }
            LaunchedEffect(appState) {
                appState.restoreLayout(DesktopPreferences.loadLayout(), currentScreenBounds())
                // After the restore, so a link that launched the app is not replaced by the saved layout.
                installSessionLinkHandler { id ->
                    windowState.isMinimized = false
                    appState.openSession(id)
                }
            }
            val residentState = remember { DesktopResidentState({ connectionSource.current.settings }, http).also { it.start() } }
            val tearOff = remember { DesktopTearOff(appState) }
            DisposableEffect(appState) {
                onDispose {
                    tearOff.close()
                    appState.close()
                    residentState.close()
                }
            }
            val windowIcon = remember { desktopWindowIcon() }
            Window(
                onCloseRequest = ::exitApplication,
                title = "Herdr Companion",
                state = windowState,
                icon = windowIcon,
            ) {
                window.minimumSize = java.awt.Dimension(880, 560)
                val updateScope = rememberCoroutineScope()
                val updater = remember { DesktopUpdater(updateScope, onQuit = ::exitApplication) }
                DesktopWindowPersistence(window)
                LaunchedEffect(updater) { updater.startAutomaticChecks() }
                LaunchedEffect(appState.mainWindowRaiseRequest) {
                    if (appState.mainWindowRaiseRequest == 0) return@LaunchedEffect
                    windowState.isMinimized = false
                    residentState.topTab = DesktopTopTab.SESSIONS
                    window.toFront()
                    window.requestFocus()
                }
                SharedTheme {
                    SessionLinkUris(onOpen = appState::openSession) {
                        DesktopShell(appState, residentState, tearOff, api, updater, onCloseWindow = ::exitApplication)
                    }
                }
            }
            if (appState.needsInputWindowOpen) {
                DesktopNeedsInputWindow(appState, windowIcon)
            }
            for (detached in appState.detachedWindows) {
                key(detached.sessionId) {
                    DesktopDetachedSessionWindow(appState, tearOff, api, detached, windowIcon)
                }
            }
        }
    } finally {
        instanceLock.close()
    }
}

/** macOS takes the Dock icon from the bundle; Linux and Windows window managers need it from the window. */
private fun desktopWindowIcon(): Painter? {
    if (DesktopOs.current == DesktopOs.MAC) return null
    return runCatching {
        DesktopOs::class.java.getResourceAsStream("/herdr-companion.png")
            ?.use(ImageIO::read)
            ?.let { BitmapPainter(it.toComposeImageBitmap()) }
    }.getOrNull()
}

@Composable
private fun DesktopWindowPersistence(window: java.awt.Window) {
    DisposableEffect(window) {
        val componentListener = object : ComponentAdapter() {
            override fun componentMoved(event: ComponentEvent) = DesktopPreferences.saveWindow(window)
            override fun componentResized(event: ComponentEvent) = DesktopPreferences.saveWindow(window)
        }
        val stateListener = WindowStateListener { _: WindowEvent -> DesktopPreferences.saveWindow(window) }
        window.addComponentListener(componentListener)
        (window as? Frame)?.addWindowStateListener(stateListener)
        onDispose {
            DesktopPreferences.saveWindow(window)
            window.removeComponentListener(componentListener)
            (window as? Frame)?.removeWindowStateListener(stateListener)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
private fun FrameWindowScope.DesktopShell(
    state: DesktopAppState,
    resident: DesktopResidentState,
    tearOff: DesktopTearOff,
    api: GatewayApi,
    updater: DesktopUpdater,
    onCloseWindow: () -> Unit,
) {
    val stateHolder = rememberSaveableStateHolder()
    LaunchedEffect(resident.notification?.id) {
        val event = resident.notification ?: return@LaunchedEffect
        if (java.awt.Window.getWindows().none { it.isActive } && DesktopPreferences.notificationsEnabled) {
            DesktopNotificationService.show(event)
        }
        resident.dismissNotification(event.id)
    }
    var query by rememberSaveable { mutableStateOf("") }
    var highlightedIndex by rememberSaveable { mutableStateOf(0) }
    var searchFocused by remember { mutableStateOf(false) }
    var settingsOpen by remember { mutableStateOf(false) }
    var aboutOpen by remember { mutableStateOf(false) }
    var updateDialogOpen by remember { mutableStateOf(false) }
    var splitAreaInWindow by remember { mutableStateOf<Rect?>(null) }
    val searchFocusRequester = remember { FocusRequester() }
    // The gateway searches the archive; until it answers, and when it cannot,
    // the pages loaded so far are filtered here.
    // Only the current sessions are filtered; the archive pages on the gateway.
    var notifyFilter by remember { mutableStateOf(DesktopPreferences.sessionNotifyFilter) }
    val foundArchived = if (state.showingArchived) state.archivedSearch.resultsFor(query) else null
    val listed = when {
        foundArchived != null -> remember(foundArchived, state.openSessionIds) { state.archivedRows(foundArchived) }
        state.showingArchived -> state.archivedSessions.filterDesktopSessions(query)
        else -> state.sessions.filterNotify(notifyFilter).filterDesktopSessions(query)
    }
    val sessions = listed.map { it.copy(color = state.sessionColors[it.session.id]) }
    val highlightedId = if (searchFocused) sessions.getOrNull(highlightedIndex)?.session?.id else null

    LaunchedEffect(sessions.size, query) {
        highlightedIndex = highlightedIndex.coerceIn(0, (sessions.size - 1).coerceAtLeast(0))
    }
    LaunchedEffect(state.showingArchived, query, state.archivedRevision) {
        if (state.showingArchived) state.archivedSearch.search(query)
    }
    // A search covers every archived session: the gateway's does, and without
    // it the remaining pages are loaded.
    val archivedNeedsAllPages = state.archivedSearch.needsAllPages(query)
    LaunchedEffect(state.showingArchived, query, archivedNeedsAllPages, state.archivedSessions.size, state.archivedHasMore) {
        if (state.showingArchived && query.isNotBlank() && archivedNeedsAllPages) state.loadMoreArchived()
    }

    fun focusSearch() {
        searchFocused = true
        searchFocusRequester.requestFocus()
    }

    val actions = DesktopActions(
        state = state,
        focusSearch = ::focusSearch,
        openSettings = { settingsOpen = true },
        openAbout = { aboutOpen = true },
        checkForUpdates = {
            updateDialogOpen = true
            updater.check()
        },
        updatesSupported = updater.supported,
        closeWindow = onCloseWindow,
    )

    DesktopMenuBar(actions)

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Herdr Companion", style = MaterialTheme.typography.headlineSmall)
            ConnectionIndicator(state.connectionState, state.connectionLabel)
            TopTabSwitch(resident)
            NeedsInputButton(state.needsInputCount, onClick = actions::openNeedsInput)
            Spacer(Modifier.weight(1f))
            if (resident.topTab == DesktopTopTab.SESSIONS) {
            OutlinedTextField(
                value = query,
                onValueChange = {
                    query = it
                    highlightedIndex = 0
                },
                modifier = Modifier
                    .widthIn(min = 240.dp, max = 420.dp)
                    .focusRequester(searchFocusRequester)
                    .onFocusChanged { searchFocused = it.isFocused }
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (event.key) {
                            Key.DirectionDown -> {
                                highlightedIndex = nextDesktopSearchIndex(highlightedIndex, sessions.size, 1)
                                true
                            }
                            Key.DirectionUp -> {
                                highlightedIndex = nextDesktopSearchIndex(highlightedIndex, sessions.size, -1)
                                true
                            }
                            Key.Enter -> {
                                sessions.getOrNull(highlightedIndex)?.session?.id?.let {
                                    actions.openSession(it)
                                    searchFocused = false
                                }
                                true
                            }
                            Key.Escape -> {
                                query = ""
                                highlightedIndex = 0
                                searchFocused = false
                                true
                            }
                            else -> false
                        }
                    },
                placeholder = { Text(if (state.showingArchived) "Search archived sessions…" else "Search sessions…") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = ""; highlightedIndex = 0 }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
            )
            TextButton(onClick = actions::refresh) {
                Icon(Icons.Default.Refresh, contentDescription = null)
                Text("Refresh", modifier = Modifier.padding(start = 4.dp))
            }
            Button(onClick = actions::newSession) { Text("+ New Session") }
            }
        }
            resident.banner?.let { b ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("常駐: ${b.title} — ${b.body}", maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                TextButton(onClick = { resident.openTask(b.taskId) }) { Text("開く") }
                TextButton(onClick = resident::dismissBanner) { Text("Dismiss") }
            }
        }
            state.transientError?.let { message ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(message, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                TextButton(onClick = { state.dismissError(); actions.refresh() }) { Text("Retry") }
            }
        }
            DesktopUpdateBanner(updater, onShowDetails = { updateDialogOpen = true })
            state.notice?.let { message ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                TextButton(onClick = state::dismissNotice) { Text("Dismiss") }
            }
        }
            HorizontalDivider()
            // Both views keep their saveable state while the other is shown;
            // the session panes themselves live in DesktopAppState.
            if (resident.topTab == DesktopTopTab.RESIDENT) {
                stateHolder.SaveableStateProvider("resident") {
                    DesktopResidentView(resident, onOpenSession = { id ->
                        resident.topTab = DesktopTopTab.SESSIONS
                        state.refreshSessions()
                        state.openSession(id)
                    })
                }
            } else stateHolder.SaveableStateProvider("sessions") {
            BoxWithConstraints(Modifier.fillMaxSize()) {
            var sidebarWidth by remember { mutableStateOf(DesktopPreferences.loadSidebarWidth().dp) }
            val minDetailWidth = if (state.openSessionIds.size > 1) {
                MIN_SPLIT_DETAIL_WIDTH
            } else {
                MIN_DETAIL_WIDTH
            }
            val maxSidebarWidth = (maxWidth * 0.4f)
                .coerceAtMost((maxWidth - minDetailWidth - 8.dp).coerceAtLeast(MIN_SIDEBAR_WIDTH))
                .coerceAtLeast(MIN_SIDEBAR_WIDTH)
            val safeSidebarWidth = sidebarWidth.coerceIn(MIN_SIDEBAR_WIDTH, maxSidebarWidth)
            LaunchedEffect(maxSidebarWidth) {
                if (sidebarWidth != safeSidebarWidth) sidebarWidth = safeSidebarWidth
                DesktopPreferences.saveSidebarWidth(safeSidebarWidth.value)
            }
            val density = androidx.compose.ui.platform.LocalDensity.current
            val dragState = rememberDraggableState { deltaPx ->
                sidebarWidth = (sidebarWidth.value + deltaPx / density.density)
                    .dp.coerceIn(MIN_SIDEBAR_WIDTH, maxSidebarWidth)
            }

                Row(Modifier.fillMaxSize()) {
                Column(Modifier.width(safeSidebarWidth).fillMaxHeight()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SessionListModeSwitch(
                            showingArchived = state.showingArchived,
                            onChange = state::showArchived,
                            modifier = Modifier.weight(1f),
                        )
                        if (!state.showingArchived) {
                            SessionNotifyFilterButton(
                                notifyFilter,
                                {
                                    notifyFilter = it
                                    DesktopPreferences.sessionNotifyFilter = it
                                },
                                needsInputCount = state.needsInputCount,
                            )
                        }
                        if (query.isNotBlank()) {
                            Text(
                                "${sessions.size}/${listed.size}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (query.isNotBlank() && state.openSessionIds.any { it !in sessions.map { item -> item.session.id } }) {
                        Text(
                            "Open panes stay visible while filtered out",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                        )
                    }
                    key(state.showingArchived) {
                        SessionListScreen(
                            state = if (state.showingArchived) {
                                SessionListUiState(
                                    sessions = sessions.map { item ->
                                        item.copy(selected = item.selected || item.session.id == highlightedId)
                                    },
                                    isLoaded = state.archivedLoaded,
                                    isRefreshing = state.archivedRefreshing,
                                    error = state.archivedError,
                                    emptyMessage = "No archived sessions. Right-click a session to archive it.",
                                    busySessionIds = state.busySessionIds,
                                    engagedSessionIds = state.busySessionIds,
                                    hasMore = foundArchived == null && state.archivedHasMore,
                                )
                            } else SessionListUiState(
                                sessions = sessions.map { item ->
                                    item.copy(
                                        selected = item.selected ||
                                            item.session.id in state.openSessionIds ||
                                            item.session.id == highlightedId,
                                    )
                                },
                                isLoaded = state.listLoaded,
                                isRefreshing = state.listRefreshing,
                                error = state.listError,
                                emptyMessage = when {
                                    query.isNotBlank() -> "No sessions match \"$query\"."
                                    notifyFilter != SessionNotifyFilter.ALL && state.sessions.isNotEmpty() -> emptyFilteredMessage(notifyFilter)
                                    else -> "No sessions. Start Claude Code or Codex with New Session."
                                },
                                busySessionIds = state.busySessionIds,
                                engagedSessionIds = state.busySessionIds + state.archiveConfirmation.map { it.id },
                            ),
                            showTopBar = false,
                            showNewSessionFab = false,
                            sessionContextMenu = { item, content ->
                                DesktopSessionContextMenu(
                                    item = item,
                                    onOpen = { state.openSession(item.session.id) },
                                    onSplit = { state.openSessionInSplit(item.session.id) },
                                    onOpenInWindow = { state.openSessionInWindow(item.session.id) },
                                    onArchive = {
                                        if (item.session.archived) {
                                            handleListAction(state, SessionListAction.Unarchive(listOf(item.session.toRef())))
                                        } else {
                                            handleListAction(state, SessionListAction.Archive(listOf(item.session.toRef())))
                                        }
                                    },
                                    onSetColor = { color -> state.setSessionColor(listOf(item.session.toRef()), color) },
                                    onRefresh = actions::refresh,
                                    onCopyId = { actions.copySessionId(item.session.id) },
                                    onOpenDirectory = {
                                        val path = item.session.cwd ?: item.session.project
                                        if (path.isBlank() || !DesktopPlatformActions.openPath(path)) {
                                            state.reportError("Project directory is not available on this computer.")
                                        }
                                    },
                                    content = content,
                                )
                            },
                            onAction = { action -> handleListAction(state, action, openSettings = { settingsOpen = true }) },
                            topContent = { if (!state.showingArchived) DesktopUsageCard(api) },
                            onLoadMore = state::loadMoreArchived,
                        )
                    }
                }
                VerticalDivider(
                    modifier = Modifier
                        .width(8.dp)
                        .fillMaxHeight()
                        .draggable(
                            orientation = Orientation.Horizontal,
                            state = dragState,
                            onDragStopped = { DesktopPreferences.saveSidebarWidth(safeSidebarWidth.value) },
                        )
                        .combinedClickable(
                            onClick = {},
                            onDoubleClick = {
                                sidebarWidth = 320.dp
                                DesktopPreferences.saveSidebarWidth(320f)
                            },
                        )
                        .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR))),
                )
                BoxWithConstraints(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .widthIn(min = minDetailWidth)
                        .onGloballyPositioned { splitAreaInWindow = it.boundsInWindow() },
                ) {
                    // A dragged-out session held over the pane headers shows among the panes
                    // where it would dock, laid out the way docking leaves them.
                    val docking = tearOff.draggingSessionId?.let { id -> tearOff.dockPreview?.let { id to it } }
                    val detailIds = docking?.let { (id, preview) ->
                        state.openSessionIds.toMutableList().apply { add(preview.index.coerceIn(0, size), id) }
                    } ?: state.openSessionIds
                    val paneCount = detailIds.size
                    val weights = state.paneWeights.takeIf { docking == null && it.size == paneCount }
                        ?: equalPaneWeights(paneCount)
                    val dividerWidth = 8.dp
                    val paneWidth = (maxWidth - dividerWidth * (paneCount - 1).coerceAtLeast(0)).coerceAtLeast(0.dp)
                    val density = LocalDensity.current
                    // Dp are AWT screen points, which the tear-off works in.
                    val paneWidthsPt = weights.map { paneWidth.value * it / weights.sum() }
                    val currentPaneWidths by rememberUpdatedState(paneWidthsPt)
                    val currentDensity by rememberUpdatedState(density.density)
                    val splitHeight = maxHeight
                    DisposableEffect(tearOff, window) {
                        tearOff.dropZone = DesktopPaneDropZone { point, grabFraction ->
                            val bounds = splitAreaInWindow ?: return@DesktopPaneDropZone null
                            val origin = runCatching { window.contentPane.locationOnScreen }.getOrNull()
                                ?: return@DesktopPaneDropZone null
                            val scale = currentDensity
                            dockPreview(
                                point = point,
                                area = Rectangle(
                                    origin.x + (bounds.left / scale).toInt(),
                                    origin.y + (bounds.top / scale).toInt(),
                                    (bounds.width / scale).toInt(),
                                    (bounds.height / scale).toInt(),
                                ),
                                stripHeight = PANE_DROP_STRIP_HEIGHT,
                                paneCount = state.openSessionIds.size,
                                dividerWidth = dividerWidth.value,
                                grabFraction = grabFraction,
                            )
                        }
                        onDispose { tearOff.dropZone = null }
                    }
                    if (detailIds.isEmpty()) {
                        EmptyDetail(state, openSettings = { settingsOpen = true })
                    } else {
                        var draggedPaneId by remember { mutableStateOf<String?>(null) }
                        var paneDragOffset by remember { mutableStateOf(0f) }
                        var paneDragOffsetY by remember { mutableStateOf(0f) }
                        var grabX by remember { mutableStateOf(0f) }
                        val tearOffDistancePx = with(density) { PANE_TEAR_OFF_DISTANCE.toPx() }
                        Row(Modifier.fillMaxSize()) {
                            detailIds.forEachIndexed { index, id ->
                                if (index > 0) {
                                    DesktopPaneDivider(
                                        onDrag = { deltaPx ->
                                            val current = state.paneWeights.takeIf { it.size == paneCount }
                                                ?: equalPaneWeights(paneCount)
                                            state.updatePaneWeights(adjustPaneDividerWeights(
                                                current = current,
                                                dividerIndex = index - 1,
                                                deltaPx = deltaPx,
                                                paneWidthPx = with(density) { paneWidth.toPx() },
                                                minimumPaneWidthPx = with(density) { MIN_SPLIT_DETAIL_WIDTH.toPx() },
                                            ))
                                        },
                                        onDragStopped = state::saveLayout,
                                    )
                                }
                                key(id) {
                                    val dragged = draggedPaneId == id
                                    val dockOffset = docking?.takeIf { it.first == id }?.second?.offset
                                    val lifted = dragged || dockOffset != null
                                    Box(
                                        Modifier
                                            .weight(weights[index])
                                            .fillMaxHeight()
                                            .zIndex(if (lifted) 1f else 0f)
                                            .graphicsLayer {
                                                translationX = when {
                                                    dragged -> paneDragOffset
                                                    dockOffset != null -> dockOffset.dp.toPx()
                                                    else -> 0f
                                                }
                                                translationY = if (dragged) paneDragOffsetY else 0f
                                                shadowElevation = if (lifted) 8.dp.toPx() else 0f
                                            }
                                    ) {
                                        DesktopSessionPane(
                                            state = state,
                                            api = api,
                                            window = window,
                                            sessionId = id,
                                            paneCount = detailIds.size,
                                            onHeaderDragStart = { start ->
                                                draggedPaneId = id
                                                paneDragOffset = 0f
                                                paneDragOffsetY = 0f
                                                grabX = start.x / density.density
                                                state.focusSession(id)
                                            },
                                            onHeaderDrag = drag@{ delta ->
                                                paneDragOffsetY += delta.y
                                                val ids = state.openSessionIds
                                                val from = ids.indexOf(id)
                                                if (from < 0) return@drag
                                                // Out of the header strip or the window: the pane becomes a window
                                                // that follows the pointer, like a browser tab.
                                                val pointer = tearOff.pointerOnScreen
                                                val outside = pointer != null && !window.bounds.contains(pointer)
                                                if (outside || abs(paneDragOffsetY) > tearOffDistancePx) {
                                                    val width = currentPaneWidths.getOrElse(from) { DEFAULT_DETACHED_WIDTH.toFloat() }
                                                    draggedPaneId = null
                                                    paneDragOffset = 0f
                                                    paneDragOffsetY = 0f
                                                    tearOff.tearOff(
                                                        sessionId = id,
                                                        grabX = grabX.coerceIn(40f, (width - 40f).coerceAtLeast(40f)).toInt(),
                                                        grabY = TORN_OFF_GRAB_Y,
                                                        width = width.toInt(),
                                                        height = splitHeight.value.toInt() + TORN_OFF_GRAB_Y * 2,
                                                    )
                                                    return@drag
                                                }
                                                val current = state.paneWeights.takeIf { it.size == ids.size }
                                                    ?: equalPaneWeights(ids.size)
                                                val total = current.sum()
                                                val paneWidthPx = with(density) { paneWidth.toPx() }
                                                val target = paneDragTarget(
                                                    widthsPx = current.map { paneWidthPx * it / total },
                                                    dividerWidthPx = with(density) { dividerWidth.toPx() },
                                                    fromIndex = from,
                                                    offsetPx = paneDragOffset + delta.x,
                                                )
                                                state.movePane(from, target.index)
                                                paneDragOffset = target.offsetPx
                                            },
                                            onHeaderDragEnd = {
                                                // A torn-off pane already left; its cancelled gesture changes nothing.
                                                if (draggedPaneId == id) {
                                                    draggedPaneId = null
                                                    paneDragOffset = 0f
                                                    paneDragOffsetY = 0f
                                                    state.saveLayout()
                                                }
                                            },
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
    }

    LaunchedEffect(state.notificationEvent?.id) {
        val event = state.notificationEvent ?: return@LaunchedEffect
        // A detached session window counts too: the user is looking at the app.
        if (java.awt.Window.getWindows().none { it.isActive } && DesktopPreferences.notificationsEnabled) {
            DesktopNotificationService.show(event)
        }
        state.dismissNotification(event.id)
    }

    if (state.newSessionOpen) {
        DesktopNewSessionWindow(
            api = api,
            focusRequest = state.newSessionFocusRequest,
            onCreated = { id, inSplit ->
                state.closeNewSession()
                actions.refresh()
                if (id != null) {
                    if (inSplit) state.openSessionInSplit(id) else state.openSession(id)
                }
            },
            onDismiss = state::closeNewSession,
            onError = state::reportError,
        )
    }

    // A single detached session asks in its own window.
    val confirming = state.archiveConfirmation
    if (confirming.isNotEmpty() && (confirming.size > 1 || state.detachedWindows.none { it.sessionId == confirming.single().id })) {
        ArchiveConfirmationDialog(state)
    }

    if (settingsOpen) DesktopSettingsDialog(state, api, updatesSupported = updater.supported, onDismiss = { settingsOpen = false })
    if (updateDialogOpen) DesktopUpdateDialog(updater, onDismiss = { updateDialogOpen = false })
    if (aboutOpen) {
        AlertDialog(
            onDismissRequest = { aboutOpen = false },
            title = { Text("About Herdr Companion") },
            text = {
                val version = updater.currentVersion?.let { " $it" }.orEmpty()
                Text("Herdr Companion$version\nCompose Multiplatform client for the Herdr Companion Gateway.")
            },
            confirmButton = { TextButton(onClick = { aboutOpen = false }) { Text("OK") } },
        )
    }
}

@Composable
private fun DesktopPaneDivider(onDrag: (Float) -> Unit, onDragStopped: () -> Unit) {
    val dragState = rememberDraggableState { deltaPx -> onDrag(deltaPx) }
    Box(
        modifier = Modifier
            .width(8.dp)
            .fillMaxHeight()
            .draggable(
                orientation = Orientation.Horizontal,
                state = dragState,
                onDragStopped = { onDragStopped() },
            )
            .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR))),
        contentAlignment = Alignment.Center,
    ) {
        VerticalDivider(Modifier.fillMaxHeight().width(1.dp))
    }
}

internal fun equalPaneWeights(paneCount: Int): List<Float> =
    List(paneCount.coerceAtLeast(0)) { 1f }

internal fun adjustPaneDividerWeights(
    current: List<Float>,
    dividerIndex: Int,
    deltaPx: Float,
    paneWidthPx: Float,
    minimumPaneWidthPx: Float,
): List<Float> {
    if (dividerIndex !in 0 until current.lastIndex || paneWidthPx <= 0f) return current
    val totalWeight = current.sum()
    val pairWeight = current[dividerIndex] + current[dividerIndex + 1]
    if (totalWeight <= 0f || pairWeight <= 0f) return current

    val pairWidthPx = paneWidthPx * pairWeight / totalWeight
    if (pairWidthPx <= 0f) return current
    val leftWidthPx = paneWidthPx * current[dividerIndex] / totalWeight
    val minimumWidthPx = minimumPaneWidthPx.coerceAtMost(pairWidthPx / 2f)
    val newLeftWidthPx = (leftWidthPx + deltaPx).coerceIn(
        minimumWidthPx,
        pairWidthPx - minimumWidthPx,
    )
    val updated = current.toMutableList()
    updated[dividerIndex] = pairWeight * newLeftWidthPx / pairWidthPx
    updated[dividerIndex + 1] = pairWeight - updated[dividerIndex]
    return updated
}

/** The slot a dragged pane belongs in, and its drag offset measured from that slot. */
internal data class PaneDragTarget(val index: Int, val offsetPx: Float)

/**
 * Follows a pane header drag. The pane stays within the split area and takes
 * a neighbour's slot once its leading edge passes the neighbour's centre, so
 * a wide pane can still pass a narrow one at the end of the area.
 */
internal fun paneDragTarget(
    widthsPx: List<Float>,
    dividerWidthPx: Float,
    fromIndex: Int,
    offsetPx: Float,
): PaneDragTarget {
    if (fromIndex !in widthsPx.indices) return PaneDragTarget(fromIndex, offsetPx)
    fun lefts(widths: List<Float>) = widths.runningFold(0f) { left, width -> left + width + dividerWidthPx }
    val left = lefts(widthsPx)
    val totalWidth = left.last() - dividerWidthPx
    val width = widthsPx[fromIndex]
    val offset = offsetPx.coerceIn(-left[fromIndex], (totalWidth - left[fromIndex] - width).coerceAtLeast(-left[fromIndex]))
    fun center(i: Int) = left[i] + widthsPx[i] / 2f
    var target = fromIndex
    if (offset > 0f) {
        val rightEdge = left[fromIndex] + width + offset
        for (i in fromIndex + 1..widthsPx.lastIndex) if (rightEdge > center(i)) target = i
    } else if (offset < 0f) {
        val leftEdge = left[fromIndex] + offset
        for (i in fromIndex - 1 downTo 0) if (leftEdge < center(i)) target = i
    }
    if (target == fromIndex) return PaneDragTarget(fromIndex, offset)
    val newLeft = lefts(widthsPx.moved(fromIndex, target))[target]
    return PaneDragTarget(target, offset - (newLeft - left[fromIndex]))
}

@Composable
private fun DesktopSessionPane(
    state: DesktopAppState,
    api: GatewayApi,
    window: java.awt.Window,
    sessionId: String,
    paneCount: Int,
    onHeaderDragStart: (Offset) -> Unit,
    onHeaderDrag: (Offset) -> Unit,
    onHeaderDragEnd: (cancelled: Boolean) -> Unit,
) {
    val currentDragStart by rememberUpdatedState(onHeaderDragStart)
    val currentDrag by rememberUpdatedState(onHeaderDrag)
    val currentDragEnd by rememberUpdatedState(onHeaderDragEnd)
    Box(
        Modifier
            .fillMaxSize()
            // Any press in a pane makes it the one the sidebar opens sessions into.
            .pointerInput(sessionId) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.type == PointerEventType.Press) state.focusSession(sessionId)
                    }
                }
            },
    ) {
        DesktopSessionContent(
            state = state,
            api = api,
            window = window,
            sessionId = sessionId,
            modifier = Modifier.fillMaxSize(),
            // The session's top bar is the pane's drag handle: sideways to reorder, out to tear off.
            headerModifier = Modifier.pointerInput(sessionId) {
                detectDragGestures(
                    onDragStart = { start -> currentDragStart(start) },
                    onDragEnd = { currentDragEnd(false) },
                    onDragCancel = { currentDragEnd(true) },
                ) { change, delta ->
                    change.consume()
                    currentDrag(delta)
                }
            },
            extraMenuItems = { dismiss ->
                DropdownMenuItem(
                    text = { Text("Open in New Window") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null) },
                    onClick = {
                        dismiss()
                        state.openSessionInWindow(sessionId)
                    },
                )
                DropdownMenuItem(
                    text = { Text("Close Pane") },
                    leadingIcon = { Icon(Icons.Default.Close, contentDescription = null) },
                    onClick = {
                        dismiss()
                        state.closeSession(sessionId)
                    },
                )
            },
        )
        if (paneCount > 1 && state.selectedSessionId == sessionId) {
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

@Composable
internal fun ArchiveConfirmationDialog(state: DesktopAppState) {
    val targets = state.archiveConfirmation
    val live = targets.count { it.live }
    AlertDialog(
        onDismissRequest = state::cancelArchive,
        title = { Text(if (targets.size == 1) "Stop and archive this session?" else "Stop and archive ${targets.size} sessions?") },
        text = {
            Text(
                if (targets.size == 1) {
                    "The running agent will be stopped. You can resume the session later."
                } else {
                    "$live of them are running and will be stopped. You can resume the sessions later."
                },
            )
        },
        confirmButton = { TextButton(onClick = state::confirmArchive) { Text("Stop and archive") } },
        dismissButton = { TextButton(onClick = state::cancelArchive) { Text("Cancel") } },
    )
}

/** A session's conversation and composer, in a main window pane or a detached window. */
@Composable
internal fun DesktopSessionContent(
    state: DesktopAppState,
    api: GatewayApi,
    window: java.awt.Window,
    sessionId: String,
    modifier: Modifier = Modifier,
    headerModifier: Modifier = Modifier,
    extraMenuItems: @Composable ColumnScope.(dismiss: () -> Unit) -> Unit,
) {
    val detail = state.detailFor(sessionId)
    val sideConversations by state.sideQuestions.conversations.collectAsState()
    // The same conditions that show the composer's attach button.
    val dropTarget = rememberDesktopAttachmentDropTarget(
        enabled = detail != null && detail.session?.canSend == true && detail.attachmentsEnabled &&
            !detail.answering && sideConversations[sessionId]?.open != true,
        onFilesDropped = { paths -> state.addAttachments(sessionId, paths) },
    )
    Box(modifier.then(dropTarget.modifier)) {
        if (detail == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else {
            SessionDetailScreen(
                state = detail,
                resolveUrl = api::absolute,
                translateText = api::translateText,
                formatFileSize = ::formatFileSize,
                formatTime = ::formatTime,
                resolveAttachmentPreview = { id -> state.resolveAttachmentPreview(id) },
                onPasteImage = { state.addClipboardImage(sessionId) },
                headerModifier = headerModifier,
                extraMenuItems = extraMenuItems,
                drafts = desktopComposerDrafts,
                sideQuestions = state.sideQuestions,
                sideQuestionsInPane = true,
                notes = state.sessionNotes,
                onAction = { action -> handleDetailAction(state, api, window, sessionId, action) },
            )
        }
        DesktopAttachmentDropOverlay(dropTarget.active)
    }
}

private class DesktopActions(
    private val state: DesktopAppState,
    private val focusSearch: () -> Unit,
    private val openSettings: () -> Unit,
    private val openAbout: () -> Unit,
    private val checkForUpdates: () -> Unit,
    val updatesSupported: Boolean,
    private val closeWindow: () -> Unit,
) {
    fun newSession() = state.openNewSession()
    fun refresh() = state.refreshSessions(userInitiated = true)
    fun openSearch() = focusSearch()
    fun settings() = openSettings()
    fun about() = openAbout()
    fun updates() = checkForUpdates()
    fun close() = closeWindow()
    fun openSession(id: String) = state.openSession(id)
    fun openNeedsInput() = state.openNeedsInputWindow()
    val showingArchived: Boolean get() = state.showingArchived
    fun toggleArchived() = state.showArchived(!state.showingArchived)
    fun archive() = state.detail?.session?.let { state.requestArchive(it.toRef()) }
    fun copySelectedSessionId() = copySessionId(state.selectedSessionId)
    fun copySessionId(id: String?) {
        if (id == null || !DesktopPlatformActions.copyText(id)) state.reportError("Nothing is selected to copy.")
    }
    fun hasSelectedSession() = state.selectedSessionId != null
    fun canAskOnTheSide() = state.detail?.session?.let { it.provider == "claude" && it.canSend } == true
    fun toggleSideQuestions() = state.selectedSessionId?.let { if (canAskOnTheSide()) state.sideQuestions.toggle(it) }
    fun openSelectedInWindow() = state.selectedSessionId?.let(state::openSessionInWindow)
    fun hasProjectDirectory() = state.detail?.session?.let { !it.cwd.isNullOrBlank() || it.project.isNotBlank() } == true
    fun openProjectDirectory() {
        val session = state.detail?.session ?: return
        val directory = session.cwd ?: session.project
        if (directory.isBlank() || !DesktopPlatformActions.openPath(directory)) {
            state.reportError("Project directory is not available on this computer.")
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun FrameWindowScope.DesktopMenuBar(actions: DesktopActions) {
    MenuBar {
        Menu("Herdr Companion", mnemonic = 'H') {
            Item("About Herdr Companion", onClick = actions::about)
            Item("Check for Updates…", enabled = actions.updatesSupported, onClick = actions::updates)
            Item("Settings…", shortcut = KeyShortcut(Key.Comma, ctrl = true), onClick = actions::settings)
            Separator()
            Item("Close Window", shortcut = KeyShortcut(Key.W, ctrl = true), onClick = actions::close)
        }
        Menu("File", mnemonic = 'F') {
            Item("New Session", shortcut = KeyShortcut(Key.N, ctrl = true), onClick = actions::newSession)
        }
        Menu("View", mnemonic = 'V') {
            Item("Search Sessions", shortcut = KeyShortcut(Key.K, ctrl = true), onClick = actions::openSearch)
            Item("Refresh", shortcut = KeyShortcut(Key.R, ctrl = true), onClick = actions::refresh)
            Item("Need Inputs", shortcut = KeyShortcut(Key.I, ctrl = true, shift = true), onClick = actions::openNeedsInput)
            Separator()
            CheckboxItem(
                "Archived Sessions",
                checked = actions.showingArchived,
                onCheckedChange = { actions.toggleArchived() },
            )
        }
        Menu("Session", mnemonic = 'S') {
            Item("Open in New Window", enabled = actions.hasSelectedSession(), onClick = actions::openSelectedInWindow)
            Item("Ask on the Side (btw)", shortcut = KeyShortcut(Key.B, ctrl = true), enabled = actions.canAskOnTheSide(), onClick = actions::toggleSideQuestions)
            Separator()
            Item("Archive", enabled = actions.hasSelectedSession(), onClick = actions::archive)
            Item("Copy Session ID", enabled = actions.hasSelectedSession(), onClick = actions::copySelectedSessionId)
            Item("Open Project Directory", enabled = actions.hasProjectDirectory(), onClick = actions::openProjectDirectory)
        }
    }
}

/** Opens the Need Inputs window; shows how many sessions wait for an answer, in their status color. */
@Composable
private fun NeedsInputButton(count: Int, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        colors = if (count > 0) ButtonDefaults.textButtonColors(contentColor = NEEDS_INPUT_COLOR) else ButtonDefaults.textButtonColors(),
    ) {
        Icon(Icons.Default.NotificationImportant, contentDescription = null)
        Text(
            if (count > 0) "Need Inputs ($count)" else "Need Inputs",
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

/** Sessions | 常駐: the main window's two views. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TopTabSwitch(resident: DesktopResidentState) {
    SingleChoiceSegmentedButtonRow {
        SegmentedButton(
            selected = resident.topTab == DesktopTopTab.SESSIONS,
            onClick = { resident.topTab = DesktopTopTab.SESSIONS },
            shape = SegmentedButtonDefaults.itemShape(0, 2),
        ) { Text("Sessions") }
        SegmentedButton(
            selected = resident.topTab == DesktopTopTab.RESIDENT,
            onClick = { resident.topTab = DesktopTopTab.RESIDENT },
            shape = SegmentedButtonDefaults.itemShape(1, 2),
        ) {
            val extra = listOfNotNull(resident.unread.takeIf { it > 0 }?.let { "$it" }, resident.waiting.takeIf { it > 0 }?.let { "!$it" })
            Text("常駐" + if (extra.isEmpty()) "" else " (${extra.joinToString(" ")})")
        }
    }
}

/** Switches the sidebar between the current sessions and the archived ones. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SessionListModeSwitch(showingArchived: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    SingleChoiceSegmentedButtonRow(modifier) {
        listOf(false to "Sessions", true to "Archived").forEachIndexed { index, (archived, label) ->
            SegmentedButton(
                selected = showingArchived == archived,
                onClick = { onChange(archived) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = 2),
                icon = {},
            ) { Text(label, maxLines = 1) }
        }
    }
}

@Composable
private fun ConnectionIndicator(status: DesktopConnectionState, label: String) {
    val color = when (status) {
        DesktopConnectionState.CONNECTED -> Color(0xFF34C759)
        DesktopConnectionState.CONNECTING,
        DesktopConnectionState.RECONNECTING -> MaterialTheme.colorScheme.tertiary
        DesktopConnectionState.OFFLINE,
        DesktopConnectionState.AUTHENTICATION_FAILED -> MaterialTheme.colorScheme.error
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Shows where the connection comes from and lets the user enter an address and token by hand. */
@Composable
private fun DesktopConnectionSettings(state: DesktopAppState) {
    val connection = state.connection
    var gatewayUrl by remember { mutableStateOf(connection.baseUrl) }
    var token by remember { mutableStateOf(if (connection.manual) connection.token else "") }
    var error by remember { mutableStateOf<String?>(null) }
    var saved by remember { mutableStateOf(false) }
    Text("Gateway", style = MaterialTheme.typography.titleSmall)
    Text(
        when {
            connection.manual -> "Using the address and token entered below."
            connection.configPath != null -> "Using the Gateway manager's config: ${connection.configPath}"
            else -> "No Gateway manager config was found. Enter the Gateway address and token below."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedTextField(
        value = gatewayUrl,
        onValueChange = { gatewayUrl = it; error = null; saved = false },
        label = { Text("Gateway address") },
        placeholder = { Text("http://100.x.y.z:8766") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = token,
        onValueChange = { token = it; error = null; saved = false },
        label = { Text("Auth token") },
        placeholder = { Text(if (connection.manual) "" else "Leave the manager's config in use") },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth(),
    )
    Text(
        "Print the token on the Mac with `herdr-mobile-gateway token`.",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    if (saved) Text("Saved. Reconnecting…", style = MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            error = state.saveManualConnection(gatewayUrl, token)
            saved = error == null
        }) { Text("Save connection") }
        if (connection.manual) {
            TextButton(onClick = {
                state.clearManualConnection()
                gatewayUrl = state.connection.baseUrl
                token = ""
                error = null
                saved = false
            }) { Text("Use the Gateway manager's config") }
        }
    }
}

@Composable
private fun DesktopSettingsDialog(
    state: DesktopAppState,
    api: GatewayApi,
    updatesSupported: Boolean,
    onDismiss: () -> Unit,
) {
    var notifications by remember { mutableStateOf(DesktopPreferences.notificationsEnabled) }
    var updateChecks by remember { mutableStateOf(DesktopPreferences.automaticUpdateChecks) }
    var presets by remember { mutableStateOf(DesktopPreferences.loadAgentPresets()) }
    var editorVisible by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<AgentPreset?>(null) }
    var deleteTarget by remember { mutableStateOf<AgentPreset?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DesktopConnectionSettings(state)
                HorizontalDivider()
                Text("Session presets", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Save an agent, model, effort and mode once for quick selection in New Session.",
                    style = MaterialTheme.typography.bodySmall,
                )
                presets.presets.forEach { preset ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(presetTitle(preset), maxLines = 1)
                            if (preset.name.isNotBlank()) {
                                Text(
                                    presetDetails(preset),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                )
                            }
                        }
                        IconButton(onClick = {
                            editing = preset
                            editorVisible = true
                        }) { Icon(Icons.Default.Edit, contentDescription = "Edit ${presetTitle(preset)}") }
                        IconButton(onClick = { deleteTarget = preset }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete ${presetTitle(preset)}")
                        }
                    }
                }
                OutlinedButton(
                    enabled = state.connection.settings.isConfigured,
                    onClick = {
                        editing = null
                        editorVisible = true
                    },
                ) { Text("Add preset") }
                if (!state.connection.settings.isConfigured) {
                    Text(
                        "Connect to a Gateway first to load the available agent and model options.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Desktop notifications", modifier = Modifier.weight(1f))
                    Switch(checked = notifications, onCheckedChange = { notifications = it })
                }
                // Only a packaged macOS app can update itself.
                if (updatesSupported) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Check for updates automatically", modifier = Modifier.weight(1f))
                        Switch(checked = updateChecks, onCheckedChange = { updateChecks = it })
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                DesktopPreferences.notificationsEnabled = notifications
                DesktopPreferences.automaticUpdateChecks = updateChecks
                onDismiss()
            }) { Text("Done") }
        },
    )
    if (editorVisible) {
        AgentPresetEditorDialog(
            initial = editing,
            loadModels = api::models,
            onSave = { next ->
                val previousKey = editing?.key
                val lastUsed = presets.lastUsed
                presets = presets.copy(
                    presets = upsertPreset(presets.presets, previousKey, next),
                    lastUsed = if (lastUsed?.key == previousKey || lastUsed?.key == next.key) next else lastUsed,
                )
                DesktopPreferences.saveAgentPresets(presets)
                editorVisible = false
            },
            onDismiss = { editorVisible = false },
        )
    }
    deleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete preset?") },
            text = { Text("Remove ${presetTitle(target)} from your saved session presets?") },
            confirmButton = {
                TextButton(onClick = {
                    presets = presets.copy(
                        presets = removePreset(presets.presets, target),
                        lastUsed = presets.lastUsed?.takeUnless { it.key == target.key },
                    )
                    DesktopPreferences.saveAgentPresets(presets)
                    deleteTarget = null
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun EmptyDetail(state: DesktopAppState, openSettings: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (!state.listLoaded && state.listError == null) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator()
                Text("Loading sessions…", style = MaterialTheme.typography.bodyMedium)
            }
        } else if (state.listError != null && state.sessions.isEmpty()) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Gateway connection needs attention", style = MaterialTheme.typography.titleMedium)
                Text(state.listError!!, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { state.refreshSessions(userInitiated = true) }) { Text("Retry") }
                TextButton(onClick = openSettings) { Text("Connection Settings…") }
                if (DesktopPlatformActions.isMacOs && !state.connection.manual &&
                    (state.connectionState == DesktopConnectionState.OFFLINE ||
                        state.connectionState == DesktopConnectionState.RECONNECTING)
                ) {
                    Button(onClick = state::startGateway) { Text("Start Herdr Companion Gateway") }
                }
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Select a session", style = MaterialTheme.typography.titleLarge)
                Text("Choose a session from the sidebar to view its conversation.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private fun handleListAction(state: DesktopAppState, action: SessionListAction, openSettings: () -> Unit = {}) {
    when (action) {
        is SessionListAction.OpenSession -> state.openSession(action.sessionId)
        is SessionListAction.Archive -> state.requestArchive(action.sessions)
        is SessionListAction.Unarchive -> state.unarchive(action.sessions)
        is SessionListAction.Resume -> state.resume(action.session)
        is SessionListAction.SetColor -> state.setSessionColor(action.sessions, action.color)
        SessionListAction.OpenNewSession -> state.openNewSession()
        SessionListAction.Refresh -> state.refreshSessions(userInitiated = true)
        SessionListAction.OpenArchived -> state.showArchived(true)
        SessionListAction.OpenSettings -> openSettings()
        is SessionListAction.OpenStarting -> state.reportError("Session startup is handled in the New Session window.")
    }
}

private fun handleDetailAction(
    state: DesktopAppState,
    api: GatewayApi,
    window: java.awt.Window,
    sessionId: String,
    action: SessionDetailAction,
) {
    when (action) {
        SessionDetailAction.Back -> state.closeSession(sessionId)
        is SessionDetailAction.OpenSession -> state.openSession(action.sessionId)
        is SessionDetailAction.Send -> state.send(sessionId, action.text)
        is SessionDetailAction.Retry -> state.retry(sessionId, action.localId)
        is SessionDetailAction.Discard -> state.discard(sessionId, action.localId)
        is SessionDetailAction.Respond -> state.respond(sessionId, action.response)
        SessionDetailAction.LoadSettings -> state.loadSettings(sessionId)
        is SessionDetailAction.SetModel -> state.setModel(sessionId, action.model)
        is SessionDetailAction.SetEffort -> state.setEffort(sessionId, action.effort)
        is SessionDetailAction.SetMode -> state.setMode(sessionId, action.mode)
        is SessionDetailAction.SetNotify -> state.setNotify(sessionId, action.level)
        SessionDetailAction.Interrupt -> state.interrupt(sessionId)
        SessionDetailAction.Reload -> state.reload(sessionId)
        // The desktop list does not offer the pull.
        SessionDetailAction.PullRefresh -> Unit
        SessionDetailAction.DismissReloadNotice -> state.dismissReloadNotice(sessionId)
        SessionDetailAction.Archive -> state.detailFor(sessionId)?.session?.let { state.requestArchive(it.toRef()) }
        SessionDetailAction.Unarchive -> state.detailFor(sessionId)?.session?.let { state.unarchive(it.toRef()) }
        SessionDetailAction.Resume -> state.detailFor(sessionId)?.session?.let { state.resume(it.toRef()) }
        SessionDetailAction.PickImage -> state.addAttachments(sessionId, DesktopFilePicker.pickFiles(window, imagesOnly = true))
        SessionDetailAction.PickFile -> state.addAttachments(sessionId, DesktopFilePicker.pickFiles(window))
        is SessionDetailAction.RemoveAttachment -> state.removeAttachment(sessionId, action.id)
        is SessionDetailAction.OpenFile -> {
            val cwd = state.detailFor(sessionId)?.session?.cwd
            if (!DesktopPlatformActions.openPath(action.path, cwd)) state.reportError("Could not open ${action.path} on this computer.")
        }
        is SessionDetailAction.OpenImage -> {
            if (!DesktopPlatformActions.openUrl(api.absolute(action.url))) state.reportError("Could not open the image in the browser.")
        }
    }
}

private fun SessionUiModel.toRef() = SessionRef(id, live, archived)

private fun formatFileSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024 * 1024 * 1024 -> "${bytes / (1024 * 1024)} MB"
    else -> "${bytes / (1024 * 1024 * 1024)} GB"
}

/** "19:37" today, "10/18 19:37" before. */
private fun formatTime(epochMillis: Long): String {
    val at = java.time.Instant.ofEpochMilli(epochMillis).atZone(java.time.ZoneId.systemDefault())
    val today = at.toLocalDate() == java.time.LocalDate.now(at.zone)
    return at.format(java.time.format.DateTimeFormatter.ofPattern(if (today) "H:mm" else "M/d H:mm"))
}

private object DesktopHttp {
    fun client(): okhttp3.OkHttpClient = okhttp3.OkHttpClient.Builder()
        .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .build()
}

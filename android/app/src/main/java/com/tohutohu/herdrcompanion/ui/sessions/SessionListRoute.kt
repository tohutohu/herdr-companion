package com.tohutohu.herdrcompanion.ui.sessions

import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.tohutohu.herdrcompanion.container
import com.tohutohu.herdrcompanion.ui.toUiModel
import com.tohutohu.herdrcompanion.ui.toUiState
import com.tohutohu.herdrcompanion.ui.usage.UsageCardRoute
import kotlinx.coroutines.CancellationException
import com.tohutohu.herdrcompanion.data.api.affectsSessionList
import com.tohutohu.herdrcompanion.data.api.pollWithEvents
import kotlinx.coroutines.launch

private const val LIST_POLL_MS = 5_000L

/** The list poll while the gateway's event stream reports changes. */
private const val CONNECTED_LIST_POLL_MS = 60_000L

/** Android route: owns the repository, lifecycle polling and session actions. */
@Composable
fun SessionListRoute(
    onOpen: (String) -> Unit,
    onSettings: () -> Unit,
    onNew: () -> Unit,
    onArchived: () -> Unit,
    onOpenStart: (String) -> Unit,
) {
    val context = LocalContext.current
    val container = context.container
    val repo = container.repository
    val colors by container.sessionColors.colors.collectAsState(emptyMap())
    val loaded by container.sessions.collectAsState()
    val sessions = loaded.orEmpty()
    val notifyFilter by container.settings.sessionNotifyFilter.collectAsState()
    val starts by container.sessionStarts.entries.collectAsState()
    val pendingStarts = starts.filter { entry -> !entry.listed && sessions.none { it.id == entry.sessionId } }
    LaunchedEffect(sessions, starts) {
        container.sessionStarts.reconcile(sessions.map { it.id }.toSet())
    }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val snackbar = remember { SnackbarHostState() }

    suspend fun refresh() {
        error = try {
            repo.refreshSessions()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.message ?: e.toString()
        }
    }

    val actions = rememberSessionActions(snackbar = snackbar, onChanged = { refresh() })
    actions.Dialogs()

    // Refresh only while visible: at once when the gateway reports a change,
    // and on a poll that slows down while its event stream is connected.
    // Always refresh when returning to foreground.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            container.events.pollWithEvents(LIST_POLL_MS, CONNECTED_LIST_POLL_MS, { it.affectsSessionList() }) { refresh() }
        }
    }

    val uiState = SessionListUiState(
        sessions = sessions.map { session ->
            SessionListItemUiState(
                session = session.toUiModel(),
                color = colors[session.id],
                relativeUpdatedAt = DateUtils.getRelativeTimeSpanString(session.updatedAt).toString(),
            )
        },
        pendingStarts = pendingStarts.map { it.toUiState() },
        isLoaded = loaded != null,
        isRefreshing = refreshing,
        error = error,
        busySessionIds = actions.busyIds,
        engagedSessionIds = actions.engagedIds,
    )

    AndroidSessionListScreen(
        state = uiState,
        onAction = { action ->
            when (action) {
                is SessionListAction.OpenSession -> onOpen(action.sessionId)
                is SessionListAction.OpenStarting -> onOpenStart(action.startId)
                SessionListAction.OpenSettings -> onSettings()
                SessionListAction.OpenNewSession -> onNew()
                SessionListAction.OpenArchived -> onArchived()
                SessionListAction.Refresh -> scope.launch {
                    refreshing = true
                    try {
                        refresh()
                    } finally {
                        refreshing = false
                    }
                }
                is SessionListAction.Archive -> actions.archive(action.sessions)
                is SessionListAction.Unarchive -> actions.unarchive(action.sessions)
                is SessionListAction.Resume -> actions.resume(action.session)
                is SessionListAction.SetColor -> actions.setColor(action.sessions, action.color)
            }
        },
        topContent = { UsageCardRoute() },
        snackbarHost = { SnackbarHost(snackbar) },
        notifyFilter = notifyFilter,
        onNotifyFilterChange = { scope.launch { container.settings.saveSessionNotifyFilter(it) } },
    )
}

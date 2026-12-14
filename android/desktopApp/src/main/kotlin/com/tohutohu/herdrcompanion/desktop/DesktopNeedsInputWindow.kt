package com.tohutohu.herdrcompanion.desktop

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.rememberWindowState
import com.tohutohu.herdrcompanion.data.api.InteractionDto
import com.tohutohu.herdrcompanion.data.api.InteractionResponseDto
import com.tohutohu.herdrcompanion.model.SessionUiModel
import com.tohutohu.herdrcompanion.model.headline
import com.tohutohu.herdrcompanion.ui.detail.StandaloneInteractionCard
import com.tohutohu.herdrcompanion.ui.sessions.NEEDS_INPUT_COLOR
import com.tohutohu.herdrcompanion.ui.sessions.NeedsInputKind
import com.tohutohu.herdrcompanion.ui.sessions.needsInput
import com.tohutohu.herdrcompanion.ui.sessions.sortedLongestWaitingFirst
import com.tohutohu.herdrcompanion.ui.theme.SharedTheme
import java.awt.Dimension
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

/** One row of the Need Inputs window. */
internal data class NeedsInputRow(
    val session: SessionUiModel,
    val kind: NeedsInputKind,
    /** The pending question or approval; null until read, or when it could not be. */
    val summary: String?,
    val summaryFailed: Boolean,
    /** When the session started waiting, in epoch milliseconds; null when unknown. */
    val sinceMillis: Long?,
    /** The pending question or approval to answer in place; null until read, or when there is none to show. */
    val interaction: InteractionDto? = null,
)

/** The waiting sessions with what each asks, longest-waiting first. */
internal fun needsInputRows(
    sessions: List<SessionUiModel>,
    summaries: Map<String, NeedsInputSummaryEntry>,
): List<NeedsInputRow> = sessions.filter { it.needsInput }
    .map { session ->
        val entry = summaries[session.id]
        val summary = entry?.summary
        NeedsInputRow(
            session = session,
            kind = summary?.kind ?: NeedsInputKind.of(session.status) ?: NeedsInputKind.QUESTION,
            summary = summary?.text?.takeIf { it.isNotBlank() },
            summaryFailed = entry?.failed == true,
            // The question's own time is when the wait began; the session's update time stands in.
            sinceMillis = summary?.sinceMillis ?: session.updatedAtMillis,
            interaction = summary?.interaction,
        )
    }
    .sortedLongestWaitingFirst({ it.session.id }, { it.sinceMillis })

/** How long a session has waited, for a row: "12分", "3時間". */
internal fun waitedLabel(sinceMillis: Long, nowMillis: Long): String {
    val minutes = ((nowMillis - sinceMillis) / 60_000).coerceAtLeast(0)
    return when {
        minutes < 1 -> "たった今"
        minutes < 60 -> "${minutes}分"
        minutes < 24 * 60 -> "${minutes / 60}時間"
        else -> "${minutes / (24 * 60)}日"
    }
}

private val SINCE_TODAY = DateTimeFormatter.ofPattern("HH:mm")
private val SINCE_OTHER_DAY = DateTimeFormatter.ofPattern("M/d HH:mm")

private fun sinceLabel(sinceMillis: Long, nowMillis: Long): String {
    val zone = ZoneId.systemDefault()
    val since = Instant.ofEpochMilli(sinceMillis).atZone(zone)
    val sameDay = since.toLocalDate() == Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    return (if (sameDay) SINCE_TODAY else SINCE_OTHER_DAY).format(since)
}

/**
 * The sessions stopped on a question or an approval, in a window of their own,
 * so the user sees at a glance what waits for them and answers each one in place,
 * without moving between sessions; the session opens on request. It reads the main window's session list, so it updates on
 * the same poll and gateway events.
 */
@Composable
fun DesktopNeedsInputWindow(state: DesktopAppState, icon: Painter?) {
    val windowState = rememberWindowState(width = 560.dp, height = 640.dp)
    val waiting = state.sessions.map { it.session }.filter { it.needsInput }
    Window(
        onCloseRequest = state::closeNeedsInputWindow,
        title = if (waiting.isEmpty()) "Need Inputs" else "Need Inputs (${waiting.size})",
        state = windowState,
        icon = icon,
    ) {
        window.minimumSize = Dimension(380, 300)
        LaunchedEffect(state.needsInputRaiseRequest) {
            window.toFront()
            window.requestFocus()
        }
        MenuBar {
            Menu("Window", mnemonic = 'W') {
                Item(
                    "Close Window",
                    shortcut = KeyShortcut(Key.W, ctrl = true),
                    onClick = state::closeNeedsInputWindow,
                )
            }
            Menu("View", mnemonic = 'V') {
                Item(
                    "Refresh",
                    shortcut = KeyShortcut(Key.R, ctrl = true),
                    onClick = { state.refreshSessions(userInitiated = true) },
                )
            }
        }
        val waitingKeys = waiting.map { Triple(it.id, it.status, it.updatedAtMillis) }
        LaunchedEffect(waitingKeys) { state.loadNeedsInputSummaries(waiting) }
        var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(Unit) {
            while (true) {
                delay(30_000)
                now = System.currentTimeMillis()
            }
        }
        SharedTheme {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background,
                contentColor = MaterialTheme.colorScheme.onBackground,
            ) {
                NeedsInputContent(
                    rows = needsInputRows(waiting, state.needsInputSummaries),
                    loaded = state.listLoaded,
                    error = state.needsInputError ?: state.listError,
                    nowMillis = now,
                    onOpen = state::openSessionFromNeedsInput,
                    answering = state.needsInputAnswering,
                    accepted = state.needsInputAccepted,
                    onRespond = state::respondFromNeedsInput,
                )
            }
        }
    }
}

@Composable
internal fun NeedsInputContent(
    rows: List<NeedsInputRow>,
    loaded: Boolean,
    error: String?,
    nowMillis: Long,
    onOpen: (String) -> Unit,
    answering: Set<String> = emptySet(),
    accepted: Set<String> = emptySet(),
    onRespond: (sessionId: String, InteractionResponseDto) -> Unit = { _, _ -> },
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Need Inputs", style = MaterialTheme.typography.titleLarge)
                Text(
                    "質問・承認で止まっているセッション（待ちが長い順）。ここで回答できます",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        error?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
            )
        }
        if (!loaded && error == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        HorizontalDivider()
        if (loaded && rows.isEmpty()) {
            NeedsInputEmpty(Modifier.fillMaxSize())
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(rows, key = { it.session.id }) { row ->
                    NeedsInputRowView(
                        row = row,
                        nowMillis = nowMillis,
                        answering = row.session.id in answering,
                        accepted = accepted,
                        onOpen = { onOpen(row.session.id) },
                        onRespond = { onRespond(row.session.id, it) },
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun NeedsInputEmpty(modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(
                Icons.Default.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text("入力待ちのセッションはありません", style = MaterialTheme.typography.titleMedium)
            Text(
                "質問や承認で止まったセッションがここに並びます。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun NeedsInputRowView(
    row: NeedsInputRow,
    nowMillis: Long,
    answering: Boolean,
    accepted: Set<String>,
    onOpen: () -> Unit,
    onRespond: (InteractionResponseDto) -> Unit,
) {
    val session = row.session
    val project = session.project.ifBlank { session.cwd.orEmpty() }.substringAfterLast('/')
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KindChip(row.kind)
            Text(
                listOf(project, session.providerName).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            row.sinceMillis?.let { since ->
                Text(
                    "${waitedLabel(since, nowMillis)}待ち · ${sinceLabel(since, nowMillis)}から",
                    style = MaterialTheme.typography.labelMedium,
                    color = NEEDS_INPUT_COLOR,
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                session.headline(),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            // Answering happens here; the session itself is one click away for context.
            TextButton(onClick = onOpen) { Text("セッションを開く") }
        }
        val interaction = row.interaction
        if (interaction != null) {
            StandaloneInteractionCard(
                interaction = interaction,
                enabled = !answering,
                accepted = accepted,
                onRespond = onRespond,
            )
        } else {
            Text(
                row.summary ?: if (row.summaryFailed) "内容を読み込めませんでした。セッションを開いて確認してください。" else "内容を読み込み中…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun KindChip(kind: NeedsInputKind) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = NEEDS_INPUT_COLOR.copy(alpha = 0.15f),
        contentColor = NEEDS_INPUT_COLOR,
    ) {
        Text(
            kind.label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

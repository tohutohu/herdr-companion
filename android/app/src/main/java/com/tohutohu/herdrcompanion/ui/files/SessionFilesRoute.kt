package com.tohutohu.herdrcompanion.ui.files

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.tohutohu.herdrcompanion.container
import com.tohutohu.herdrcompanion.data.api.MentionedFileDto
import java.time.OffsetDateTime
import kotlin.coroutines.cancellation.CancellationException

/** Android route: loads the list each time the screen comes up, as the session may have mentioned more. */
@Composable
fun SessionFilesScreenRoute(sessionId: String, onBack: () -> Unit, onOpenFile: (path: String) -> Unit) {
    val context = LocalContext.current
    val api = context.container.api
    val downloads = context.container.downloads
    var tools by rememberSaveable(sessionId) { mutableStateOf(false) }
    var files by remember(sessionId, tools) { mutableStateOf<List<MentionedFileDto>?>(null) }
    var error by remember(sessionId, tools) { mutableStateOf<String?>(null) }
    var loading by remember(sessionId, tools) { mutableStateOf(true) }
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(sessionId, tools, revision) {
        loading = true
        try {
            val loaded = api.mentionedFiles(sessionId, tools)
            files = loaded
            error = if (loaded == null) "This Gateway cannot list a session's files yet. Update the Gateway on the Mac." else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e.toString()
        }
        loading = false
    }
    SessionFilesScreen(
        state = SessionFilesUiState(files, tools, loading, error),
        resolveUrl = api::absolute,
        formatFileSize = { Formatter.formatShortFileSize(context, it) },
        formatTime = { at ->
            runCatching { OffsetDateTime.parse(at).toInstant().toEpochMilli() }
                .map { DateUtils.getRelativeTimeSpanString(it).toString() }.getOrDefault("")
        },
        onBack = onBack,
        onShowTools = { tools = it },
        onRefresh = { revision++ },
        onOpen = { onOpenFile(it.path) },
        downloadAction = { file ->
            val state by remember(sessionId, file.path) { downloads.state(sessionId, file.path) }.collectAsState()
            FileDownloadAction(
                available = true,
                state = state,
                onDownload = { downloads.start(sessionId, file.path, file.name, file.size) },
            )
        },
    )
}

package com.tohutohu.herdrcompanion.ui.files

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.tohutohu.herdrcompanion.data.api.MentionedFileDto
import com.tohutohu.herdrcompanion.ui.exceptBottom

/** [files] is null until the first answer. */
data class SessionFilesUiState(
    val files: List<MentionedFileDto>? = null,
    /** Files that only tool calls touched are listed too. */
    val tools: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
)

/**
 * The files a session's conversation mentioned (those its messages show chips
 * for), each once and the latest mention first.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionFilesScreen(
    state: SessionFilesUiState,
    resolveUrl: (String) -> String,
    formatFileSize: (Long) -> String,
    /** When a file was mentioned, from its RFC 3339 time. */
    formatTime: (String) -> String,
    onBack: () -> Unit,
    onShowTools: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onOpen: (MentionedFileDto) -> Unit,
    /** The download button of a file that can still be read. */
    downloadAction: @Composable (MentionedFileDto) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                title = { Text("Files") },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding.exceptBottom()).consumeWindowInsets(padding).fillMaxSize()) {
            FilterChip(
                selected = state.tools,
                onClick = { onShowTools(!state.tools) },
                label = { Text("Include tool calls") },
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            PullToRefreshBox(
                isRefreshing = state.loading && state.files != null,
                onRefresh = onRefresh,
                modifier = Modifier.fillMaxSize(),
            ) {
                val files = state.files
                LazyColumn(
                    contentPadding = PaddingValues(bottom = 16.dp + padding.calculateBottomPadding()),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    state.error?.let { error ->
                        item(key = "error") {
                            Column(Modifier.padding(16.dp)) {
                                Text(error, color = MaterialTheme.colorScheme.error)
                                TextButton(onClick = onRefresh) { Text("Retry") }
                            }
                        }
                    }
                    if (files != null && files.isEmpty() && state.error == null) {
                        item(key = "empty") {
                            Text(
                                if (state.tools) "No files in this conversation." else "No files mentioned in the replies.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
                            )
                        }
                    }
                    items(files.orEmpty(), key = { "file:${it.path}" }) { file ->
                        FileRow(file, resolveUrl, formatFileSize, formatTime, Modifier.animateItem(), { onOpen(file) }, downloadAction)
                    }
                }
                if (files == null && state.error == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        }
    }
}

@Composable
private fun FileRow(
    file: MentionedFileDto,
    resolveUrl: (String) -> String,
    formatFileSize: (Long) -> String,
    formatTime: (String) -> String,
    modifier: Modifier,
    onOpen: () -> Unit,
    downloadAction: @Composable (MentionedFileDto) -> Unit,
) {
    ListItem(
        modifier = if (file.missing) modifier.alpha(0.6f) else modifier.clickable(onClickLabel = "Open file", onClick = onOpen),
        leadingContent = {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                val thumbnail = file.thumbnailUrl
                if (thumbnail == null) {
                    Icon(Icons.AutoMirrored.Filled.InsertDriveFile, contentDescription = null)
                } else {
                    AsyncImage(
                        model = resolveUrl(thumbnail),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(6.dp)),
                    )
                }
            }
        },
        headlineContent = { Text(file.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) },
        supportingContent = {
            Column {
                file.path.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }?.let {
                    Text(it, maxLines = 1, overflow = TextOverflow.StartEllipsis)
                }
                Text(
                    listOf(if (file.missing) "No longer there" else formatFileSize(file.size), formatTime(file.mentionedAt))
                        .filter { it.isNotEmpty() }.joinToString(" · "),
                    maxLines = 1,
                )
            }
        },
        trailingContent = if (file.missing) null else ({ downloadAction(file) }),
    )
}

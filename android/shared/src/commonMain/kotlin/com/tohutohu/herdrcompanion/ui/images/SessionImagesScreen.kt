package com.tohutohu.herdrcompanion.ui.images

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.tohutohu.herdrcompanion.data.api.SessionImageDto
import com.tohutohu.herdrcompanion.ui.exceptBottom

/** [images] is null until the first answer. */
data class SessionImagesUiState(
    val images: List<SessionImageDto>? = null,
    /** Every image in the folder rather than those of this session. */
    val all: Boolean = false,
    val more: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
)

/** The images in a session's folder, newest first. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionImagesScreen(
    state: SessionImagesUiState,
    resolveUrl: (String) -> String,
    /** When an image was changed, from its RFC 3339 time. */
    formatTime: (String) -> String,
    onBack: () -> Unit,
    onShowAll: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onOpen: (SessionImageDto) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                title = { Text("Images") },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding.exceptBottom()).consumeWindowInsets(padding).fillMaxSize()) {
            Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !state.all, onClick = { onShowAll(false) }, label = { Text("This session") })
                FilterChip(selected = state.all, onClick = { onShowAll(true) }, label = { Text("All in folder") })
            }
            PullToRefreshBox(
                isRefreshing = state.loading && state.images != null,
                onRefresh = onRefresh,
                modifier = Modifier.fillMaxSize(),
            ) {
                val images = state.images
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 150.dp),
                    contentPadding = PaddingValues(
                        start = 12.dp, end = 12.dp, top = 8.dp, bottom = 16.dp + padding.calculateBottomPadding(),
                    ),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    state.error?.let { error ->
                        item(key = "error", span = { GridItemSpan(maxLineSpan) }) {
                            Column {
                                Text(error, color = MaterialTheme.colorScheme.error)
                                TextButton(onClick = onRefresh) { Text("Retry") }
                            }
                        }
                    }
                    if (images != null && images.isEmpty() && state.error == null) {
                        item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                if (state.all) "No PNG or JPEG images in this folder." else "No images since this session began.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 24.dp),
                            )
                        }
                    }
                    items(images.orEmpty(), key = { it.path }) { image ->
                        ImageTile(image, resolveUrl, formatTime, Modifier.animateItem(), onClick = { onOpen(image) })
                    }
                    if (state.more) {
                        item(key = "more", span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                "Older images are not shown.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (images == null && state.error == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        }
    }
}

@Composable
private fun ImageTile(
    image: SessionImageDto,
    resolveUrl: (String) -> String,
    formatTime: (String) -> String,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Column(modifier.clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Open image", onClick = onClick)) {
        // One shape for every tile and the whole picture in it: screenshots come upright and lying.
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            AsyncImage(
                model = resolveUrl(image.thumbnailUrl),
                contentDescription = image.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Text(
            image.name,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
            modifier = Modifier.padding(start = 2.dp, top = 4.dp),
        )
        Text(
            listOf(formatTime(image.modifiedAt), image.path.substringBeforeLast('/', "")).filter { it.isNotEmpty() }.joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 2.dp, bottom = 2.dp),
        )
    }
}

package com.tohutohu.herdrcompanion.ui.images

import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.tohutohu.herdrcompanion.container
import com.tohutohu.herdrcompanion.data.api.SessionImagesResponse
import java.time.OffsetDateTime
import kotlin.coroutines.cancellation.CancellationException

/** Android route: loads the list each time the screen comes up, as a session may be adding to it. */
@Composable
fun SessionImagesScreenRoute(
    sessionId: String,
    onBack: () -> Unit,
    /** The image tapped and all of those listed, as absolute URLs. */
    onOpen: (url: String, all: List<String>) -> Unit,
) {
    val context = LocalContext.current
    val api = context.container.api
    var all by rememberSaveable(sessionId) { mutableStateOf(false) }
    var response by remember(sessionId, all) { mutableStateOf<SessionImagesResponse?>(null) }
    var error by remember(sessionId, all) { mutableStateOf<String?>(null) }
    var loading by remember(sessionId, all) { mutableStateOf(true) }
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(sessionId, all, revision) {
        loading = true
        try {
            val loaded = api.sessionImages(sessionId, all)
            response = loaded
            error = if (loaded == null) "This Gateway cannot list images yet. Update the Gateway on the Mac." else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: e.toString()
        }
        loading = false
    }
    SessionImagesScreen(
        state = SessionImagesUiState(response?.images, all, response?.more == true, loading, error),
        resolveUrl = api::absolute,
        formatTime = { at ->
            runCatching { OffsetDateTime.parse(at).toInstant().toEpochMilli() }
                .map { DateUtils.getRelativeTimeSpanString(it).toString() }.getOrDefault("")
        },
        onBack = onBack,
        onShowAll = { all = it },
        onRefresh = { revision++ },
        onOpen = { image -> onOpen(api.absolute(image.url), response?.images.orEmpty().map { api.absolute(it.url) }) },
    )
}

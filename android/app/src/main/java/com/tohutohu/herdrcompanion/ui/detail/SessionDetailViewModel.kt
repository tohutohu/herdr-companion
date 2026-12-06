package com.tohutohu.herdrcompanion.ui.detail

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tohutohu.herdrcompanion.container
import com.tohutohu.herdrcompanion.data.Attachment
import com.tohutohu.herdrcompanion.data.Message
import com.tohutohu.herdrcompanion.data.PendingMessage
import com.tohutohu.herdrcompanion.data.StreamingReply
import com.tohutohu.herdrcompanion.data.StreamingReplyState
import com.tohutohu.herdrcompanion.data.api.onEvent
import com.tohutohu.herdrcompanion.data.api.affectsSession
import com.tohutohu.herdrcompanion.data.api.pollWithEvents
import com.tohutohu.herdrcompanion.data.api.streaming
import com.tohutohu.herdrcompanion.data.withStreaming
import com.tohutohu.herdrcompanion.data.matchPending
import com.tohutohu.herdrcompanion.data.api.GatewayException
import com.tohutohu.herdrcompanion.data.api.InteractionResponseDto
import com.tohutohu.herdrcompanion.data.db.SessionEntity
import com.tohutohu.herdrcompanion.push.Notifications
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val POLL_MS = 3_000L

/** The poll while the gateway's event stream reports this session's changes. */
private const val CONNECTED_POLL_MS = 30_000L
private const val NOTICE_MS = 4_000L

/**
 * How long an accepted answer keeps its card disabled while the transcript
 * catches up. If the card is still pending after that, it can be answered again.
 */
private const val ANSWER_SETTLE_MS = 30_000L
private const val PULL_MIN_MS = 500L

/**
 * Runs a message refresh and returns the error to show, or null on success.
 * Cancellation is not a failure: leaving the screen (a picker, another app,
 * the lock screen) cancels the in-flight poll, and reporting that as offline
 * left a false banner until the next poll succeeded.
 */
internal suspend fun refreshError(fetch: suspend () -> Unit): String? =
    try {
        fetch()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: GatewayException) {
        "${e.message}"
    } catch (e: Exception) {
        "Offline: showing cached messages (${e.message})"
    }

data class SessionMessagePresentation(
    val messages: List<Message>,
    val pending: List<PendingMessage>,
    val messageKeys: Map<String, String>,
)

private data class RawMessagePresentation(
    val pending: List<PendingMessage>,
    val messageKeys: Map<String, String>,
    val messageIds: Set<String>,
    val messages: List<Message>,
)

class SessionDetailViewModel(app: Application, val sessionId: String) : AndroidViewModel(app) {
    private val repo = app.container.repository
    private val outbox = app.container.outbox
    private val events = app.container.events

    /** The reply being written, as the event stream reports it. */
    private val streamingState = StreamingReplyState()
    private val streaming = MutableStateFlow<StreamingReply?>(null)

    val session: StateFlow<SessionEntity?> =
        repo.observeSession(sessionId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val messages: StateFlow<List<Message>> =
        combine(repo.observeMessages(sessionId), streaming) { m, reply -> m.withStreaming(reply) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * Keeps the local list-item key after a pending message arrives from the
     * gateway. The outbox can forget the pending row immediately, but the
     * visible row must keep its identity or animateItem treats it as a new
     * message and briefly fades it out and back in. The pending portion is
     * oldest first; once the agent queues it, the conversation's queued row
     * replaces it.
     */
    val messagePresentation: StateFlow<SessionMessagePresentation> =
        combine(messages, outbox.observe(sessionId)) { m, p ->
            val found = matchPending(p, m)
            RawMessagePresentation(
                pending = p.filter { it.localId !in found },
                messageKeys = found.entries.associate { (localId, message) ->
                    message.id to "pending:$localId"
                },
                messageIds = m.mapTo(HashSet()) { it.id },
                messages = m,
            )
        }.scan(SessionMessagePresentation(emptyList(), emptyList(), emptyMap())) { previous, current ->
            SessionMessagePresentation(
                messages = current.messages,
                pending = current.pending,
                // Keep aliases for messages still in the conversation. This
                // survives the outbox removing the matched pending row.
                messageKeys = previous.messageKeys.filterKeys { it in current.messageIds } + current.messageKeys,
            )
        // Settle after the match has been folded so its item-key alias is
        // recorded before the outbox removes the pending row.
        }.onEach { outbox.settle(sessionId, it.messages) }
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5_000),
                SessionMessagePresentation(emptyList(), emptyList(), emptyMap()),
            )

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    private val refreshMutex = Mutex()
    private val _loading = MutableStateFlow(true)
    val loading = _loading.asStateFlow()

    /** An answer to a question or approval is on its way. */
    private val _answering = MutableStateFlow(false)
    val answering = _answering.asStateFlow()

    private val _answeredInteractions = MutableStateFlow<Set<String>>(emptySet())
    val answeredInteractions = _answeredInteractions.asStateFlow()

    /** A live agent TUI is moving to its next available session mode. */

    private val _reloading = MutableStateFlow(false)
    val reloading = _reloading.asStateFlow()

    private val _reloadNotice = MutableStateFlow<ReloadNotice?>(null)
    val reloadNotice = _reloadNotice.asStateFlow()
    private var noticeTimeout: Job? = null

    private var fullSyncDone = false

    /**
     * Called in a loop while the screen is started (foreground only). The
     * session's notification is cleared on entering and on leaving, but not
     * the moment one arrives while the user is reading, so it can still be
     * noticed. Sending or answering from here clears it too: the turn it
     * announced is over.
     */
    suspend fun pollWhileVisible() {
        Notifications.cancel(getApplication(), sessionId)
        try {
            coroutineScope {
                launch {
                    events.streaming(sessionId).collect { e ->
                        streaming.value = streamingState.onEvent(e, System.currentTimeMillis())
                    }
                }
                // Fetched at once when the gateway reports a change of this
                // session, and on a poll that slows down while it can.
                events.pollWithEvents(POLL_MS, CONNECTED_POLL_MS, { it.affectsSession(sessionId) }) {
                    refresh()
                    // Checked after every refresh: a turn can finish while this
                    // screen is open, and the conversation on screen is the one
                    // the user is reading, so it must not come back unread.
                    markSeen()
                }
            }
        } finally {
            // Streamed text is not replayed: what was missed meanwhile comes
            // from the next fetch.
            streaming.value = streamingState.clear()
            Notifications.cancel(getApplication(), sessionId)
        }
    }

    suspend fun refresh() {
        refreshMutex.withLock {
            _loading.value = true
            try {
                _error.value = refreshError {
                    // The first fetch after opening replaces the cache entirely.
                    repo.refreshMessages(sessionId, full = !fullSyncDone)
                    fullSyncDone = true
                    // A closed streamed reply is in the conversation now.
                    streaming.value = streamingState.onFetched()
                }
            } finally {
                _loading.value = false
            }
        }
    }

    private val _pullRefreshing = MutableStateFlow(false)
    val pullRefreshing = _pullRefreshing.asStateFlow()

    /**
     * Fetches now, for a pull past the newest message, without waiting for
     * the next poll. A fetch already running is waited for and followed by a
     * fresh one. The spinner stays up briefly even for an unchanged
     * conversation, so the pull visibly did something.
     */
    fun pullRefresh() {
        if (_pullRefreshing.value) return
        _pullRefreshing.value = true
        viewModelScope.launch {
            try {
                val started = System.currentTimeMillis()
                refresh()
                delay(PULL_MIN_MS - (System.currentTimeMillis() - started))
            } finally {
                _pullRefreshing.value = false
            }
        }
    }

    /**
     * Reads the conversation again past every cache and asks the gateway
     * whether a question was missed on the way, which it records. A clean
     * result is shown briefly; a missed question stays until dismissed.
     */
    fun reload() {
        if (_reloading.value) return
        viewModelScope.launch {
            _reloading.value = true
            try {
                refreshMutex.withLock {
                    val findings = repo.reloadMessages(sessionId, pendingInteractionIds(messages.value))
                    fullSyncDone = true
                    _error.value = null
                    showNotice(reloadNotice(findings))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = "Reload failed: ${e.message}"
            } finally {
                _reloading.value = false
            }
        }
    }

    fun dismissReloadNotice() {
        noticeTimeout?.cancel()
        _reloadNotice.value = null
    }

    private fun showNotice(notice: ReloadNotice) {
        noticeTimeout?.cancel()
        _reloadNotice.value = notice
        if (!notice.missed) {
            noticeTimeout = viewModelScope.launch {
                delay(NOTICE_MS)
                _reloadNotice.value = null
            }
        }
    }

    private suspend fun markSeen() {
        try {
            repo.markSeenIfUnread(sessionId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The next poll tries again; the refresh already reports an
            // unreachable gateway.
        }
    }

    /** Shown at once and sent in the background; the screen may be left right away. */
    fun send(text: String, attachments: List<Attachment>) {
        Notifications.cancel(getApplication(), sessionId)
        outbox.send(sessionId, text, attachments, messages.value.mapTo(HashSet()) { it.id })
    }

    fun retry(localId: String) = outbox.retry(localId)

    fun discard(localId: String) = outbox.discard(localId)

    fun respond(response: InteractionResponseDto) {
        // A second tap can land before the card recomposes disabled.
        if (_answering.value) return
        _answering.value = true
        Notifications.cancel(getApplication(), sessionId)
        viewModelScope.launch {
            try {
                repo.respond(sessionId, response)
                markAnswered(response.interactionId)
                delay(800)
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = "Answer failed: ${e.message}"
            } finally {
                _answering.value = false
            }
        }
    }

    private fun markAnswered(interactionId: String) {
        _answeredInteractions.update { it + interactionId }
        viewModelScope.launch {
            delay(ANSWER_SETTLE_MS)
            _answeredInteractions.update { it - interactionId }
        }
    }

    private val _settings = MutableStateFlow(SessionSettingsUiState())
    val settings = _settings.asStateFlow()

    /**
     * Reads what the agent offers for the details panel's pickers. Loaded
     * once; after a failure the panel's Retry calls it again.
     */
    fun loadSettings() {
        val provider = session.value?.provider ?: return
        val current = _settings.value
        if (current.loading || current.catalog != null) return
        _settings.value = current.copy(loading = true, loadError = null)
        viewModelScope.launch {
            try {
                val catalog = repo.models(provider)
                _settings.value = _settings.value.copy(catalog = catalog, loading = false)
            } catch (e: CancellationException) {
                _settings.value = _settings.value.copy(loading = false)
                throw e
            } catch (e: Exception) {
                _settings.value = _settings.value.copy(loading = false, loadError = e.message ?: "unknown error")
            }
        }
    }

    fun setModel(model: String) = changeSetting { repo.setModel(sessionId, model) }

    fun setEffort(effort: String) = changeSetting { repo.setEffort(sessionId, effort) }

    fun setMode(mode: String) = changeSetting {
        repo.setMode(sessionId, mode)
        // The mode is reported with the next transcript snapshot.
        delay(300)
        refresh()
    }

    /** Sets the session's own notification level; null follows its project again. */
    fun setNotify(level: String?) {
        viewModelScope.launch {
            try {
                repo.setNotify(sessionId, level)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = "通知の設定を変更できませんでした: ${e.message}"
            }
        }
    }

    /**
     * Sends one model / effort / mode change at a time. The gateway's reason
     * for refusing one (such as an unknown model) is shown as it is.
     */
    private fun changeSetting(change: suspend () -> Unit) {
        if (_settings.value.changing) return
        _settings.value = _settings.value.copy(changing = true, changeError = null)
        viewModelScope.launch {
            try {
                change()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _settings.value = _settings.value.copy(changeError = e.message ?: "The change failed.")
            } finally {
                _settings.value = _settings.value.copy(changing = false)
            }
        }
    }

    private val _interrupting = MutableStateFlow(false)
    val interrupting = _interrupting.asStateFlow()

    /** Stops the session's running turn. */
    fun interrupt() {
        if (_interrupting.value) return
        viewModelScope.launch {
            _interrupting.value = true
            try {
                repo.interrupt(sessionId)
                delay(300)
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = "Interrupt failed: ${e.message}"
            } finally {
                _interrupting.value = false
            }
        }
    }
}

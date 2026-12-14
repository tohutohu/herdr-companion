package com.tohutohu.herdrcompanion.model

/** Presentation model shared by the Android route and the Desktop shell. */
data class SessionUiModel(
    val id: String,
    val provider: String,
    val providerName: String,
    val project: String,
    val title: String?,
    val cwd: String?,
    val status: String,
    val lastMessage: String?,
    val canSend: Boolean,
    val model: String?,
    val effort: String?,
    val mode: String?,
    val contextUsedTokens: Long?,
    val contextWindowTokens: Long?,
    val contextUsedPercent: Int?,
    val costUsd: Double?,
    val costEstimated: Boolean?,
    val archived: Boolean,
    val live: Boolean,
    /** Whether a notification arrived since the session was last opened. */
    val unread: Boolean = false,
    /** A requested model / effort the agent has not used yet. */
    val pendingModel: String? = null,
    val pendingEffort: String? = null,
    /** When the pending change takes effect: "next_request" or "next_turn". */
    val settingsApply: String? = null,
    /** Why the session failed. */
    val error: String? = null,
    /** Work the session left running; a finished turn does not end it. */
    val background: List<BackgroundTaskUiModel> = emptyList(),
    val originalTitle: String? = null,
    /** Effective translation mode; null when an older gateway has not reported it. */
    val translation: Boolean? = null,
    /** The text of the notes left on the session, oldest first. */
    val notes: List<String> = emptyList(),
    /** The project the session belongs to; null for none. */
    val projectPath: String? = null,
    /** The project's notification level when turned down: "attention" or "off". */
    val projectNotify: String? = null,
    /** The level set on this session itself, which replaces the project's; null when it follows its project. */
    val notify: String? = null,
    /** When the session last changed, in epoch milliseconds; null when unknown. */
    val updatedAtMillis: Long? = null,
) {
    /** The notification level in effect: the session's own, else its project's; null is "all". */
    val notifyLevel: String? get() = notify ?: projectNotify
}

data class BackgroundTaskUiModel(
    val id: String,
    val kind: String,
    val description: String?,
    val startedAt: String,
)

fun SessionUiModel.headline(): String =
    title?.takeIf { it.isNotBlank() } ?: (project.ifBlank { cwd ?: id }).substringAfterLast('/')

/** What the common list needs from an in-flight Android session start. */
data class PendingStartUiState(
    val id: String,
    val cwd: String,
    val prompt: String,
    val label: String,
    val busy: Boolean,
    val sessionId: String?,
)

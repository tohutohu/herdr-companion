package com.tohutohu.herdrcompanion.model

import com.tohutohu.herdrcompanion.data.api.BackgroundTaskDto
import com.tohutohu.herdrcompanion.data.api.SessionDto
import com.tohutohu.herdrcompanion.ui.sessions.parseEpochMillis

/** Maps the gateway's transport model to the presentation model used by both JVM clients. */
fun SessionDto.toUiModel(): SessionUiModel = SessionUiModel(
    id = id,
    provider = provider,
    providerName = providerName,
    project = project,
    title = title,
    originalTitle = originalTitle,
    cwd = cwd,
    status = status,
    lastMessage = lastMessage,
    canSend = canSend,
    model = model,
    effort = effort,
    mode = mode,
    contextUsedTokens = context?.usedTokens,
    contextWindowTokens = context?.windowTokens,
    contextUsedPercent = context?.usedPercent,
    costUsd = cost?.usd,
    costEstimated = cost?.estimated,
    archived = archived,
    live = isLive,
    unread = unread,
    translation = translation,
    pendingModel = pendingModel,
    pendingEffort = pendingEffort,
    settingsApply = settingsApply,
    error = error,
    background = background.map { it.toUiModel() },
    notes = notes.map { it.text },
    projectPath = projectPath,
    projectNotify = projectNotify,
    notify = notify,
    updatedAtMillis = parseEpochMillis(updatedAt),
)

fun BackgroundTaskDto.toUiModel() = BackgroundTaskUiModel(
    id = id,
    kind = kind,
    description = description?.takeIf { it.isNotBlank() },
    startedAt = startedAt,
)

package com.tohutohu.herdrcompanion.ui.sessions

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.tohutohu.herdrcompanion.data.api.NotifyLevel
import com.tohutohu.herdrcompanion.data.api.Status
import com.tohutohu.herdrcompanion.model.SessionUiModel
import com.tohutohu.herdrcompanion.ui.statusStyle

/** Which sessions the list shows, by whether they notify. */
enum class SessionNotifyFilter(val label: String) {
    ALL("すべてのセッション"),
    NOTIFYING("通知オンのみ"),
    /** Only the sessions waiting for an answer ([needsInput]), longest-waiting first. */
    NEEDS_INPUT("入力待ちのみ"),
    ;

    companion object {
        /** An unknown or missing stored name shows everything. */
        fun fromStorage(name: String?): SessionNotifyFilter = entries.firstOrNull { it.name == name } ?: ALL
    }
}

/** The states an "attention" level still notifies about: questions, approvals and failures. */
private val ATTENTION_STATUSES = setOf(Status.WAITING_INPUT, Status.WAITING_APPROVAL, Status.FAILED)

/**
 * Whether the "notifying" filter shows the session, by the level in effect
 * (its own, else its project's): always for "all", never for "off", and for
 * "attention" only while the session needs the user.
 */
val SessionUiModel.shownAsNotifying: Boolean
    get() = when (notifyLevel) {
        NotifyLevel.OFF -> false
        NotifyLevel.ATTENTION -> status in ATTENTION_STATUSES
        else -> true
    }

fun List<SessionListItemUiState>.filterNotify(filter: SessionNotifyFilter): List<SessionListItemUiState> = when (filter) {
    SessionNotifyFilter.ALL -> this
    SessionNotifyFilter.NOTIFYING -> filter { it.session.shownAsNotifying }
    SessionNotifyFilter.NEEDS_INPUT -> needsInputLongestWaitingFirst()
}

/** What the list says when [filter] leaves nothing of a non-empty list. */
fun emptyFilteredMessage(filter: SessionNotifyFilter): String = when (filter) {
    SessionNotifyFilter.NEEDS_INPUT -> NO_NEEDS_INPUT_SESSIONS
    else -> NO_NOTIFYING_SESSIONS
}

const val NO_NEEDS_INPUT_SESSIONS = "入力待ちのセッションはありません。"

/**
 * The filter button of the session list; tinted while a filter narrows the list.
 * A small badge counts the sessions waiting for an answer ([needsInputCount]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionNotifyFilterButton(
    filter: SessionNotifyFilter,
    onChange: (SessionNotifyFilter) -> Unit,
    modifier: Modifier = Modifier,
    needsInputCount: Int = 0,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton(onClick = { open = true }) {
            BadgedBox(
                badge = {
                    if (needsInputCount > 0) {
                        Badge(containerColor = NEEDS_INPUT_COLOR) { Text("$needsInputCount") }
                    }
                },
            ) {
                Icon(
                    Icons.Default.FilterList,
                    contentDescription = "フィルター: ${filter.label}" +
                        if (needsInputCount > 0) "、入力待ち${needsInputCount}件" else "",
                    tint = if (filter == SessionNotifyFilter.ALL) LocalContentColor.current else MaterialTheme.colorScheme.primary,
                )
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            SessionNotifyFilter.entries.forEach { option ->
                DropdownMenuItem(
                    text = {
                        Text(
                            if (option == SessionNotifyFilter.NEEDS_INPUT && needsInputCount > 0) {
                                "${option.label}（$needsInputCount）"
                            } else {
                                option.label
                            },
                        )
                    },
                    trailingIcon = { if (option == filter) Icon(Icons.Default.Check, contentDescription = "選択中") },
                    onClick = {
                        open = false
                        onChange(option)
                    },
                )
            }
        }
    }
}

/** The orange the list already uses for "Needs input" / "Needs approval". */
val NEEDS_INPUT_COLOR: Color = statusStyle(Status.WAITING_INPUT).color

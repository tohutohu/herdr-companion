package com.tohutohu.herdrcompanion.ui.sessions

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import com.tohutohu.herdrcompanion.data.api.NotifyLevel
import com.tohutohu.herdrcompanion.model.SessionUiModel

/** Which sessions the list shows, by whether they notify. */
enum class SessionNotifyFilter(val label: String) {
    ALL("すべてのセッション"),
    NOTIFYING("通知オンのみ"),
    ;

    companion object {
        /** An unknown or missing stored name shows everything. */
        fun fromStorage(name: String?): SessionNotifyFilter = entries.firstOrNull { it.name == name } ?: ALL
    }
}

/**
 * Whether the session can notify at all: its project's level is not "off".
 * A session outside any project, and one limited to "attention", still does.
 */
val SessionUiModel.notificationsOn: Boolean get() = projectNotify != NotifyLevel.OFF

fun List<SessionListItemUiState>.filterNotify(filter: SessionNotifyFilter): List<SessionListItemUiState> = when (filter) {
    SessionNotifyFilter.ALL -> this
    SessionNotifyFilter.NOTIFYING -> filter { it.session.notificationsOn }
}

/** The filter button of the session list; tinted while a filter narrows the list. */
@Composable
fun SessionNotifyFilterButton(
    filter: SessionNotifyFilter,
    onChange: (SessionNotifyFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton(onClick = { open = true }) {
            Icon(
                Icons.Default.FilterList,
                contentDescription = "フィルター: ${filter.label}",
                tint = if (filter == SessionNotifyFilter.ALL) LocalContentColor.current else MaterialTheme.colorScheme.primary,
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            SessionNotifyFilter.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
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

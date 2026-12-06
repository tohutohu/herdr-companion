package com.tohutohu.herdrcompanion.ui.projects

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.tohutohu.herdrcompanion.data.api.NotifyLevel
import com.tohutohu.herdrcompanion.model.SessionUiModel

/**
 * A small mark for a session whose notifications differ from "all", or that
 * has a level of its own: tinted when the session set it itself, so a session
 * that still notifies stands out in a project that is turned off.
 */
@Composable
fun SessionNotifyMark(session: SessionUiModel, modifier: Modifier = Modifier) {
    val own = session.notify
    if (own == null) {
        ProjectNotifyMark(session.projectNotify, modifier)
        return
    }
    // Its own "all" in a project that is "all" anyway changes nothing.
    if (own == NotifyLevel.ALL && session.projectNotify == null) return
    Icon(
        notifyLevelIcon(own),
        contentDescription = "通知: ${notifyLevelLabel(own)}（このセッションの設定）",
        tint = MaterialTheme.colorScheme.primary,
        modifier = modifier.size(14.dp),
    )
}

/** The session menu's entry, with the level in effect. */
fun sessionNotifyMenuLabel(session: SessionUiModel): String {
    val level = notifyLevelLabel(session.notifyLevel ?: NotifyLevel.ALL)
    return if (session.notify == null && session.projectPath != null) "通知: $level（プロジェクト）" else "通知: $level"
}

private fun levelDescription(level: String): String = when (level) {
    NotifyLevel.ATTENTION -> "質問・承認・失敗だけ通知します。"
    NotifyLevel.OFF -> "通知しません。"
    else -> "完了・質問・承認・失敗をすべて通知します。"
}

/**
 * Chooses a session's own notification level; [onSelect] gets null for
 * following its project (or, outside any project, the default "all").
 */
@Composable
fun SessionNotifyDialog(session: SessionUiModel, onSelect: (String?) -> Unit, onDismiss: () -> Unit) {
    val projectLevel = session.projectNotify ?: NotifyLevel.ALL
    val inherit = if (session.projectPath != null) {
        "プロジェクトに合わせる" to "今のプロジェクトの設定: ${notifyLevelLabel(projectLevel)}"
    } else {
        "既定" to levelDescription(NotifyLevel.ALL)
    }
    val options: List<Triple<String?, String, String>> = listOf(Triple(null, inherit.first, inherit.second)) +
        listOf(NotifyLevel.ALL, NotifyLevel.ATTENTION, NotifyLevel.OFF).map { Triple(it, notifyLevelLabel(it), levelDescription(it)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("このセッションの通知") },
        text = {
            Column(Modifier.selectableGroup()) {
                options.forEach { (level, label, description) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = session.notify == level, role = Role.RadioButton, onClick = { onSelect(level) })
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = session.notify == level, onClick = null)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(label, style = MaterialTheme.typography.bodyLarge)
                            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("閉じる") } },
    )
}

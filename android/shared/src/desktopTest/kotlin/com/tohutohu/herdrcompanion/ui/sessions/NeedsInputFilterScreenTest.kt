package com.tohutohu.herdrcompanion.ui.sessions

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.tohutohu.herdrcompanion.data.api.Status
import com.tohutohu.herdrcompanion.model.SessionUiModel
import com.tohutohu.herdrcompanion.ui.theme.SharedTheme
import java.io.File
import javax.imageio.ImageIO
import org.junit.Rule
import org.junit.Test

/** The session list's quiet way to the waiting sessions: a count on the filter button and a filter. */
class NeedsInputFilterScreenTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun フィルターに入力待ちの件数を出し入力待ちのみで絞り込める() {
        rule.setContent {
            var filter by remember { mutableStateOf(SessionNotifyFilter.ALL) }
            SharedTheme {
                Box(Modifier.size(412.dp, 640.dp)) {
                    SessionListScreen(
                        state = SessionListUiState(
                            sessions = listOf(
                                row("a", "テストを直す", Status.RUNNING, 500),
                                row("b", "READMEを英訳する", Status.WAITING_INPUT, 300),
                                row("c", "DBマイグレーションの適用", Status.WAITING_APPROVAL, 100),
                                row("d", "依存を更新する", Status.COMPLETED, 400),
                            ),
                            isLoaded = true,
                        ),
                        onAction = {},
                        showNewSessionFab = false,
                        notifyFilter = filter,
                        onNotifyFilterChange = { filter = it },
                    )
                }
            }
        }
        screenshot("android-session-list-badge")

        rule.onNodeWithContentDescription("フィルター: すべてのセッション、入力待ち2件").performClick()
        rule.onNodeWithText("入力待ちのみ（2）").performClick()

        rule.onNodeWithText("テストを直す").assertDoesNotExist()
        rule.onNodeWithText("READMEを英訳する").assertExists()
        rule.onNodeWithText("DBマイグレーションの適用").assertExists()
        screenshot("android-session-list-needs-input")
    }

    private fun row(id: String, title: String, status: String, updatedAt: Long) = SessionListItemUiState(
        session = SessionUiModel(
            id = id, provider = "claude", providerName = "Claude Code", project = "herdr-android-client",
            title = title, cwd = null, status = status, lastMessage = "最後の発言", canSend = true,
            model = null, effort = null, mode = null, contextUsedTokens = null,
            contextWindowTokens = null, contextUsedPercent = null, costUsd = null,
            costEstimated = null, archived = false, live = true, updatedAtMillis = updatedAt,
        ),
        relativeUpdatedAt = "2分前",
    )

    /** Saves the screen when HERDR_NEEDS_INPUT_SHOTS names a folder. */
    private fun screenshot(name: String) {
        val dir = System.getenv("HERDR_NEEDS_INPUT_SHOTS")?.let(::File) ?: return
        dir.mkdirs()
        ImageIO.write(rule.onRoot().captureToImage().toAwtImage(), "png", File(dir, "$name.png"))
    }
}

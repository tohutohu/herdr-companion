package com.tohutohu.herdrcompanion.ui.files

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.tohutohu.herdrcompanion.data.api.MentionedFileDto
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test

class SessionFilesScreenTest {
    @get:Rule val rule = createComposeRule()

    private val log = MentionedFileDto("logs/v2.md", "v2.md", size = 5, mentionedAt = "t1")
    private val apk = MentionedFileDto("app.apk", "app.apk", size = 7, mentionedAt = "t2")
    private val gone = MentionedFileDto("gone.md", "gone.md", mentionedAt = "t3", missing = true)
    private var state by mutableStateOf(SessionFilesUiState())
    private val events = mutableListOf<String>()

    private fun show(initial: SessionFilesUiState) {
        state = initial
        rule.setContent {
            MaterialTheme {
                SessionFilesScreen(
                    state = state, resolveUrl = { it }, formatFileSize = { "$it B" }, formatTime = { "at $it" },
                    onBack = { events += "back" }, onShowTools = { events += "tools $it" }, onRefresh = { events += "refresh" },
                    onOpen = { events += "open ${it.path}" },
                    downloadAction = { file -> TextButton(onClick = { events += "download ${file.path}" }) { Text("get ${file.name}") } },
                )
            }
        }
    }

    @Test
    fun 挙げられたファイルを並べ選んだものを開くかダウンロードする() {
        show(SessionFilesUiState(files = listOf(log, apk)))
        rule.onNodeWithText("logs").assertExists()
        rule.onNodeWithText("5 B · at t1").assertExists()
        rule.onNodeWithText("get app.apk").performClick()
        rule.onNodeWithText("v2.md").performClick()
        rule.onNodeWithText("Include tool calls").performClick()
        rule.runOnIdle { assertEquals(listOf("download app.apk", "open logs/v2.md", "tools true"), events) }
    }

    @Test
    fun なくなったファイルは開くこともダウンロードもできない() {
        show(SessionFilesUiState(files = listOf(gone)))
        rule.onNodeWithText("No longer there · at t3").assertExists()
        rule.onNodeWithText("get gone.md").assertDoesNotExist()
        rule.onNodeWithText("gone.md").performClick()
        rule.runOnIdle { assertEquals(emptyList(), events) }
    }

    @Test
    fun ファイルがないときと読めないときはその理由を出す() {
        show(SessionFilesUiState(files = emptyList()))
        rule.onNodeWithText("No files mentioned in the replies.").assertExists()
        rule.runOnIdle { state = SessionFilesUiState(files = null, error = "This Gateway cannot list them.") }
        rule.onNodeWithText("This Gateway cannot list them.").assertExists()
        rule.onNodeWithText("Retry").performClick()
        rule.runOnIdle { assertEquals(listOf("refresh"), events) }
    }
}

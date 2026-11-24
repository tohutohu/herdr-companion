package com.tohutohu.herdrcompanion.ui.detail

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import com.tohutohu.herdrcompanion.data.Message
import com.tohutohu.herdrcompanion.data.api.BlockDto
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test

class JumpToNewestTest {
    @get:Rule val rule = createComposeRule()

    private fun message(index: Int) = Message("message-$index", if (index % 2 == 0) "assistant" else "user", index.toLong(), listOf(
        BlockDto("text", text = (1..2).joinToString("\n\n") { "Message $index paragraph $it" }),
    ))

    private var messages by mutableStateOf((1..30).map(::message))
    private val transcript = SemanticsMatcher.keyIsDefined(SemanticsActions.ScrollToIndex)

    private fun show() {
        rule.setContent {
            MaterialTheme {
                Box(Modifier.size(500.dp)) {
                    SessionDetailScreen(
                        state = SessionDetailUiState("session", null, messages, emptyList(), error = null, answering = false),
                        resolveUrl = { it }, formatFileSize = { "$it bytes" }, formatTime = { "$it" }, onAction = {},
                    )
                }
            }
        }
        rule.mainClock.advanceTimeBy(1_000)
    }

    private fun scroll() = rule.onNode(transcript).fetchSemanticsNode()
        .config[SemanticsProperties.VerticalScrollAxisRange].value()

    @Test
    fun 履歴を読んでいる間に新着が来ると最新へ移るボタンが出て押すと最新へ戻る() {
        show()
        repeat(3) {
            rule.onNode(transcript).performTouchInput {
                swipe(Offset(centerX, height * 0.72f), Offset(centerX, height * 0.97f))
            }
        }
        rule.waitForIdle()
        assertTrue(scroll() > 0f, "履歴へスクロールしている")
        rule.onNodeWithTag("jumpToNewest").assertDoesNotExist()

        rule.runOnIdle { messages = messages + message(31) }
        rule.mainClock.advanceTimeBy(1_000)
        assertTrue(scroll() > 0f, "新着では履歴位置を保つ")
        rule.onNodeWithTag("jumpToNewest").performClick()
        rule.mainClock.advanceTimeBy(2_000)
        assertEquals(0f, scroll(), "最新へ戻る")
        rule.onNodeWithTag("jumpToNewest").assertDoesNotExist()
    }

    @Test
    fun 最新を見ているときは新着でもボタンは出ない() {
        show()
        rule.runOnIdle { messages = messages + message(31) }
        rule.mainClock.advanceTimeBy(1_000)
        assertEquals(0f, scroll())
        rule.onNodeWithTag("jumpToNewest").assertDoesNotExist()
    }
}

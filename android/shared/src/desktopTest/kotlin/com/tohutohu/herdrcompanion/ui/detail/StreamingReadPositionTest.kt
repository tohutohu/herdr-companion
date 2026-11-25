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
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import com.tohutohu.herdrcompanion.data.Message
import com.tohutohu.herdrcompanion.data.api.BlockDto
import kotlin.math.abs
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test

class StreamingReadPositionTest {
    @get:Rule val rule = createComposeRule()

    private fun message(index: Int, paragraphs: Int = 2) = Message("message-$index", if (index % 2 == 0) "assistant" else "user", index.toLong(), listOf(
        BlockDto("text", text = (1..paragraphs).joinToString("\n\n") { "Message $index paragraph $it" }),
    ))

    private var messages by mutableStateOf((1..29).map { message(it) } + message(30, paragraphs = 20))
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

    private fun top(text: String) = rule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

    @Test
    fun 出力中のメッセージを遡って読んでいる間は伸びても読んでいる行が動かない() {
        show()
        rule.onNode(transcript).performTouchInput {
            swipe(Offset(centerX, height * 0.6f), Offset(centerX, height * 0.97f))
        }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        val anchor = "Message 30 paragraph 8"
        val before = top(anchor)

        for (paragraphs in 21..26) {
            rule.runOnIdle { messages = messages.dropLast(1) + message(30, paragraphs) }
            repeat(4) {
                rule.mainClock.advanceTimeByFrame()
                val now = top(anchor)
                assertTrue(abs(now - before) < 1f, "伸びた直後のフレームでも位置を保つ: $before → $now")
            }
        }
    }

    @Test
    fun 最新の末尾を見ているときは伸びた分だけ末尾へ追従する() {
        show()
        val last = "Message 30 paragraph 20"
        val before = top(last)
        rule.runOnIdle { messages = messages.dropLast(1) + message(30, 24) }
        rule.mainClock.advanceTimeBy(1_000)
        assertTrue(top(last) < before - 1f, "古い行は上へ送られる")
        rule.onNodeWithText("Message 30 paragraph 24").assertExists()
        assertTrue(top("Message 30 paragraph 24") < 500f * 2, "末尾が見えている")
    }
}

package com.tohutohu.herdrcompanion.ui.detail

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.ScrollWheel
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.unit.dp
import com.tohutohu.herdrcompanion.data.Message
import com.tohutohu.herdrcompanion.data.api.BlockDto
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class WheelScrollFollowTest {
    @get:Rule val rule = createComposeRule()

    private fun message(index: Int, paragraphs: Int = 2) = Message("message-$index", if (index % 2 == 0) "assistant" else "user", index.toLong(), listOf(
        BlockDto("text", text = (1..paragraphs).joinToString("\n\n") { "Message $index paragraph $it" }),
    ))

    private var messages by mutableStateOf((1..30).map { message(it) })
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

    /** Wheels toward older messages (up) and lets the scroll come to rest. */
    private fun wheelUp() {
        repeat(4) { rule.onNode(transcript).performMouseInput { moveTo(center); scroll(-3f, ScrollWheel.Vertical) } }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
    }

    @Test
    fun ホイールで履歴へ遡った後は新着が来ても最新へ引き戻されない() {
        show()
        wheelUp()
        val reading = scroll()
        assertTrue(reading > 0f, "履歴へスクロールしている")

        rule.runOnIdle { messages = messages + message(31) }
        rule.mainClock.advanceTimeBy(1_000)
        assertTrue(scroll() > 0f, "新着では履歴位置を保つ")
        rule.onNodeWithTag("jumpToNewest").assertExists()
    }

    @Test
    fun ホイールで遡った後に出力中のメッセージが伸びても最新へ引き戻されない() {
        show()
        wheelUp()
        assertTrue(scroll() > 0f, "履歴へスクロールしている")

        for (paragraphs in 3..8) {
            rule.runOnIdle { messages = messages.dropLast(1) + message(30, paragraphs) }
            rule.mainClock.advanceTimeBy(300)
            assertTrue(scroll() > 0f, "伸びても履歴位置を保つ ($paragraphs)")
        }
    }

    @Test
    fun ホイールで最新の末尾へ戻ると再び新着に追従する() {
        show()
        wheelUp()
        assertTrue(scroll() > 0f)
        repeat(12) { rule.onNode(transcript).performMouseInput { moveTo(center); scroll(3f, ScrollWheel.Vertical) } }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(0f, scroll(), "末尾へ戻っている")

        rule.runOnIdle { messages = messages + message(31) }
        rule.mainClock.advanceTimeBy(1_000)
        assertEquals(0f, scroll(), "新着に追従する")
        rule.onNodeWithTag("jumpToNewest").assertDoesNotExist()
    }
}

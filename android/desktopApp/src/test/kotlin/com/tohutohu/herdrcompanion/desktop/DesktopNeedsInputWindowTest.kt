package com.tohutohu.herdrcompanion.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.tohutohu.herdrcompanion.data.api.BlockDto
import com.tohutohu.herdrcompanion.data.api.InteractionDto
import com.tohutohu.herdrcompanion.data.api.InteractionResponseDto
import com.tohutohu.herdrcompanion.data.api.MessageDto
import com.tohutohu.herdrcompanion.data.api.OptionDto
import com.tohutohu.herdrcompanion.data.api.QuestionDto
import com.tohutohu.herdrcompanion.data.api.Status
import com.tohutohu.herdrcompanion.model.SessionUiModel
import com.tohutohu.herdrcompanion.ui.sessions.NeedsInputKind
import com.tohutohu.herdrcompanion.ui.sessions.pendingInteractionSummary
import com.tohutohu.herdrcompanion.ui.theme.SharedTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test

/** The Need Inputs window's content, without a gateway. */
class DesktopNeedsInputWindowTest {
    @get:Rule val rule = createComposeRule()

    private val now = 1_800_000_000_000L

    private fun session(id: String, title: String, project: String, status: String, updatedMinutesAgo: Long) = SessionUiModel(
        id = id, provider = "claude", providerName = "Claude Code", project = project, title = title, cwd = "/w/$project",
        status = status, lastMessage = null, canSend = true, model = null, effort = null, mode = null,
        contextUsedTokens = null, contextWindowTokens = null, contextUsedPercent = null, costUsd = null,
        costEstimated = null, archived = false, live = true, updatedAtMillis = now - updatedMinutesAgo * 60_000,
    )

    private val question = InteractionDto(
        id = "q1", type = "questions", state = "pending", supported = true,
        questions = listOf(
            QuestionDto(
                id = "heading", type = "select", question = "見出しの訳語は「概要」と「はじめに」のどちらにしますか？",
                options = listOf(OptionDto("概要"), OptionDto("はじめに")),
            ),
        ),
    )

    private val approval = InteractionDto(
        id = "a1", type = "approval", state = "pending", supported = true,
        title = "Bash を実行", detail = "psql -f migrate/2026_12_add_index.sql",
        decisions = listOf("approve", "deny"),
    )

    private fun summary(interaction: InteractionDto, kind: NeedsInputKind, minutesAgo: Long) = NeedsInputSummaryEntry(
        "k",
        pendingInteractionSummary(listOf(MessageDto("m", "assistant", "2026-01-01T00:00:00Z", listOf(BlockDto("interaction", interaction = interaction)))))!!
            .copy(kind = kind, sinceMillis = now - minutesAgo * 60_000),
        failed = false,
    )

    private val sessions = listOf(
        session("new", "READMEを英訳する", "herdr-android-client", Status.WAITING_INPUT, 3),
        session("running", "動いているだけ", "bot", Status.RUNNING, 500),
        session("old", "DBマイグレーションの適用", "billing-tools", Status.WAITING_APPROVAL, 90),
        session("unread", "要約がまだ読めていない", "mercari-watch", Status.WAITING_INPUT, 20),
    )

    private val summaries = mapOf(
        "new" to summary(question, NeedsInputKind.QUESTION, 3),
        "old" to summary(approval, NeedsInputKind.APPROVAL, 95),
    )

    @Test
    fun `入力待ちのセッションだけを待ちが長い順に並べ待ち開始は質問の時刻を使う`() {
        val rows = needsInputRows(sessions, summaries)

        assertEquals(listOf("old", "unread", "new"), rows.map { it.session.id })
        assertEquals(now - 95 * 60_000, rows.first().sinceMillis)
        assertEquals(NeedsInputKind.QUESTION, rows[1].kind)
        assertEquals("1時間", waitedLabel(rows.first().sinceMillis!!, now))
    }

    @Test
    fun `セッションを移動せずにその場で承認と選択肢に答えられる`() {
        val responses = mutableListOf<Pair<String, InteractionResponseDto>>()
        rule.setContent {
            Content(needsInputRows(sessions, summaries), onRespond = { id, response -> responses += id to response })
        }
        rule.onNodeWithText("psql -f migrate/2026_12_add_index.sql", substring = true).assertExists()
        rule.onNodeWithText("内容を読み込み中…").assertExists()
        screenshot("needs-input-window")

        rule.onNodeWithText("Approve").performClick()
        rule.onNodeWithText("概要").performClick()
        rule.onNodeWithText("Answer").performClick()

        assertEquals(listOf("old", "new"), responses.map { it.first })
        assertEquals("approve", responses[0].second.decision)
        assertEquals("a1", responses[0].second.interactionId)
        assertEquals("q1", responses[1].second.interactionId)
        assertEquals(listOf("概要"), responses[1].second.answers?.get("heading")?.selected)
    }

    @Test
    fun `セッションを開くボタンでそのセッションを開く`() {
        var opened: String? = null
        rule.setContent { Content(needsInputRows(sessions, summaries), onOpen = { opened = it }) }
        rule.onAllNodesWithText("セッションを開く")[0].performClick()
        assertEquals("old", opened)
    }

    @Test
    fun `入力待ちが無ければ空の表示を出す`() {
        rule.setContent { Content(emptyList()) }
        rule.onNodeWithText("入力待ちのセッションはありません").assertExists()
        screenshot("needs-input-window-empty")
    }

    @androidx.compose.runtime.Composable
    private fun Content(
        rows: List<NeedsInputRow>,
        onOpen: (String) -> Unit = {},
        onRespond: (String, InteractionResponseDto) -> Unit = { _, _ -> },
    ) {
        SharedTheme {
            Box(Modifier.size(560.dp, 720.dp)) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    NeedsInputContent(
                        rows = rows, loaded = true, error = null, nowMillis = now,
                        onOpen = onOpen, onRespond = onRespond,
                    )
                }
            }
        }
    }

    /** Saves the screen when HERDR_NEEDS_INPUT_SHOTS names a folder. */
    private fun screenshot(name: String) {
        val dir = System.getenv("HERDR_NEEDS_INPUT_SHOTS")?.let(::File) ?: return
        dir.mkdirs()
        ImageIO.write(rule.onRoot().captureToImage().toAwtImage(), "png", File(dir, "$name.png"))
    }
}

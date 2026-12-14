package com.tohutohu.herdrcompanion.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.tohutohu.herdrcompanion.data.api.Status
import com.tohutohu.herdrcompanion.model.SessionUiModel
import com.tohutohu.herdrcompanion.ui.sessions.NeedsInputKind
import com.tohutohu.herdrcompanion.ui.sessions.PendingInteractionSummary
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

    private fun summary(text: String, kind: NeedsInputKind, minutesAgo: Long) =
        NeedsInputSummaryEntry("k", PendingInteractionSummary("i", kind, text, now - minutesAgo * 60_000), failed = false)

    private val sessions = listOf(
        session("new", "READMEを英訳する", "herdr-android-client", Status.WAITING_INPUT, 3),
        session("running", "動いているだけ", "bot", Status.RUNNING, 500),
        session("old", "DBマイグレーションの適用", "billing-tools", Status.WAITING_APPROVAL, 90),
        session("unread", "要約がまだ読めていない", "mercari-watch", Status.WAITING_INPUT, 20),
    )

    private val summaries = mapOf(
        "new" to summary("見出しの訳語は「概要」と「はじめに」のどちらにしますか？", NeedsInputKind.QUESTION, 3),
        "old" to summary("Bash を実行 — psql -f migrate/2026_12_add_index.sql", NeedsInputKind.APPROVAL, 95),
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
    fun `項目を選ぶとそのセッションを開く`() {
        var opened: String? = null
        rule.setContent {
            Content(needsInputRows(sessions, summaries)) { opened = it }
        }
        rule.onNodeWithText("Bash を実行 — psql -f migrate/2026_12_add_index.sql").assertExists()
        rule.onNodeWithText("内容を読み込み中…").assertExists()
        screenshot("needs-input-window")
        rule.onNodeWithText("DBマイグレーションの適用").performClick()
        assertEquals("old", opened)
    }

    @Test
    fun `入力待ちが無ければ空の表示を出す`() {
        rule.setContent { Content(emptyList()) {} }
        rule.onNodeWithText("入力待ちのセッションはありません").assertExists()
        screenshot("needs-input-window-empty")
    }

    @androidx.compose.runtime.Composable
    private fun Content(rows: List<NeedsInputRow>, onOpen: (String) -> Unit) {
        SharedTheme {
            Box(Modifier.size(560.dp, 520.dp)) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    NeedsInputContent(rows = rows, loaded = true, error = null, nowMillis = now, onOpen = onOpen)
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

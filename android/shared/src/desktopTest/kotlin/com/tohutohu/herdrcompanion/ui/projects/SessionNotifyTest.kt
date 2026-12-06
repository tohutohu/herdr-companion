package com.tohutohu.herdrcompanion.ui.projects

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.tohutohu.herdrcompanion.data.api.NotifyLevel
import com.tohutohu.herdrcompanion.data.api.Status
import com.tohutohu.herdrcompanion.model.SessionUiModel
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Rule
import org.junit.Test

/** A session's own notification level, over its project's. */
class SessionNotifyTest {
    @get:Rule val rule = createComposeRule()

    private fun session(project: String? = "/w/bot", projectNotify: String? = null, notify: String? = null) = SessionUiModel(
        id = "claude:s1", provider = "claude", providerName = "Claude Code", project = "bot", title = "採点", cwd = project,
        status = Status.RUNNING, lastMessage = null, canSend = true, model = null, effort = null, mode = null,
        contextUsedTokens = null, contextWindowTokens = null, contextUsedPercent = null, costUsd = null, costEstimated = null,
        archived = false, live = true, projectPath = project, projectNotify = projectNotify, notify = notify,
    )

    @Test
    fun `セッション個別の段階がプロジェクトの段階より優先される`() {
        assertNull(session().notifyLevel)
        assertEquals(NotifyLevel.OFF, session(projectNotify = NotifyLevel.OFF).notifyLevel)
        assertEquals(NotifyLevel.ALL, session(projectNotify = NotifyLevel.OFF, notify = NotifyLevel.ALL).notifyLevel)
        assertEquals(NotifyLevel.OFF, session(notify = NotifyLevel.OFF).notifyLevel)
    }

    @Test
    fun `メニューの表示は有効な段階とその出どころを示す`() {
        assertEquals("通知: オフ（プロジェクト）", sessionNotifyMenuLabel(session(projectNotify = NotifyLevel.OFF)))
        assertEquals("通知: すべて", sessionNotifyMenuLabel(session(projectNotify = NotifyLevel.OFF, notify = NotifyLevel.ALL)))
        assertEquals("通知: すべて", sessionNotifyMenuLabel(session(project = null)))
    }

    @Test
    fun `通知を切ったプロジェクトのセッションで個別にすべてを選べる`() {
        val selected = mutableListOf<String?>()
        rule.setContent {
            MaterialTheme {
                SessionNotifyDialog(session(projectNotify = NotifyLevel.OFF), onSelect = { selected += it }, onDismiss = {})
            }
        }
        rule.onNodeWithText("今のプロジェクトの設定: オフ").assertExists()
        rule.onNodeWithText("すべて").performClick()
        rule.onNodeWithText("プロジェクトに合わせる").performClick()
        assertEquals(listOf(NotifyLevel.ALL, null), selected)
    }

    @Test
    fun `個別に通知をオンにしたセッションは一覧で印が付く`() {
        rule.setContent {
            MaterialTheme { SessionNotifyMark(session(projectNotify = NotifyLevel.OFF, notify = NotifyLevel.ALL)) }
        }
        rule.onNodeWithContentDescription("通知: すべて（このセッションの設定）").assertExists()
    }
}

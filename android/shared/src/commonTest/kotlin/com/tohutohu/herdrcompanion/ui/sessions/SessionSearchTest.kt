package com.tohutohu.herdrcompanion.ui.sessions

import com.tohutohu.herdrcompanion.model.SessionUiModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SessionSearchTest {
    @Test
    fun `session search matches useful fields case insensitively`() {
        val rows = listOf(
            row(id = "claude-1", project = "herdr-mobile", model = "opus-4", provider = "claude"),
            row(id = "codex-2", project = "billing-tools", model = "gpt-5-codex", provider = "codex"),
        )

        assertEquals(listOf("claude-1"), rows.filterSessionSearch(" HERDR ").map { it.session.id })
        assertEquals(listOf("codex-2"), rows.filterSessionSearch("gpt-5").map { it.session.id })
        assertEquals(listOf("claude-1"), rows.filterSessionSearch("CLAUDE").map { it.session.id })
        assertTrue(rows.filterSessionSearch("missing").isEmpty())
        assertEquals(2, rows.filterSessionSearch("").size)
    }

    @Test
    fun `メモの本文でもセッションを検索できる`() {
        val waiting = row(id = "claude-1", project = "herdr-mobile", model = "opus-4", provider = "claude")
            .let { it.copy(session = it.session.copy(notes = listOf("PRのレビュー待ち"))) }
        val other = row(id = "codex-2", project = "billing-tools", model = "gpt-5-codex", provider = "codex")

        assertEquals(listOf("claude-1"), listOf(waiting, other).filterSessionSearch("レビュー").map { it.session.id })
    }

    private fun notifying(id: String, project: String?, own: String? = null, status: String = "running") =
        row(id = id, project = "p", model = "m", provider = "claude")
            .let { it.copy(session = it.session.copy(projectNotify = project, notify = own, status = status)) }

    private fun List<SessionListItemUiState>.shownIds() = filterNotify(SessionNotifyFilter.NOTIFYING).map { it.session.id }

    @Test
    fun `通知オンのみでは通知がオフと要対応のみのセッションを除く`() {
        val rows = listOf(notifying("none", null), notifying("attention", "attention"), notifying("off", "off"))

        assertEquals(listOf("none"), rows.shownIds())
        assertEquals(3, rows.filterNotify(SessionNotifyFilter.ALL).size)
    }

    @Test
    fun `要対応のみのセッションは要対応の状態のあいだだけ通知オンのみに出る`() {
        val rows = listOf("waiting_input", "waiting_approval", "failed", "completed", "idle", "running")
            .map { notifying(it, "attention", status = it) }

        assertEquals(listOf("waiting_input", "waiting_approval", "failed"), rows.shownIds())
    }

    @Test
    fun `通知がオフのセッションは要対応の状態でも通知オンのみに出ない`() {
        assertTrue(listOf(notifying("off", "off", status = "waiting_input")).shownIds().isEmpty())
    }

    @Test
    fun `セッション自身の通知設定がプロジェクトの設定より優先される`() {
        val rows = listOf(
            notifying("own-all-in-off", "off", own = "all"),
            notifying("own-all-in-attention", "attention", own = "all"),
            notifying("own-off", null, own = "off"),
            notifying("own-attention-in-off", "off", own = "attention"),
            notifying("own-attention-waiting", "off", own = "attention", status = "waiting_approval"),
        )

        assertEquals(listOf("own-all-in-off", "own-all-in-attention", "own-attention-waiting"), rows.shownIds())
    }

    @Test
    fun `保存された名前が不明ならすべてのセッションを表示する`() {
        assertEquals(SessionNotifyFilter.NOTIFYING, SessionNotifyFilter.fromStorage("NOTIFYING"))
        assertEquals(SessionNotifyFilter.ALL, SessionNotifyFilter.fromStorage(null))
        assertEquals(SessionNotifyFilter.ALL, SessionNotifyFilter.fromStorage("unknown"))
    }

    private fun row(
        id: String,
        project: String,
        model: String,
        provider: String,
    ) = SessionListItemUiState(
        session = SessionUiModel(
            id = id,
            provider = provider,
            providerName = provider,
            project = project,
            title = null,
            cwd = "/Users/test/$project",
            status = "running",
            lastMessage = "working",
            canSend = true,
            model = model,
            effort = null,
            mode = null,
            contextUsedTokens = null,
            contextWindowTokens = null,
            contextUsedPercent = null,
            costUsd = null,
            costEstimated = null,
            archived = false,
            live = true,
        ),
        relativeUpdatedAt = "just now",
    )
}

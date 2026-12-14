package com.tohutohu.herdrcompanion.ui.sessions

import com.tohutohu.herdrcompanion.data.api.BlockDto
import com.tohutohu.herdrcompanion.data.api.InteractionDto
import com.tohutohu.herdrcompanion.data.api.MessageDto
import com.tohutohu.herdrcompanion.data.api.QuestionDto
import com.tohutohu.herdrcompanion.model.SessionUiModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NeedsInputTest {
    @Test
    fun `入力待ちのみは質問と承認の待ちだけを待ちが長い順に並べる`() {
        val rows = listOf(
            row("new-question", "waiting_input", updatedAt = 300),
            row("running", "running", updatedAt = 50),
            row("failed", "failed", updatedAt = 10),
            row("old-approval", "waiting_approval", updatedAt = 100),
            row("unknown-time", "waiting_input", updatedAt = null),
        )

        assertEquals(
            listOf("old-approval", "new-question", "unknown-time"),
            rows.filterNotify(SessionNotifyFilter.NEEDS_INPUT).map { it.session.id },
        )
        assertEquals(SessionNotifyFilter.NEEDS_INPUT, SessionNotifyFilter.fromStorage("NEEDS_INPUT"))
    }

    @Test
    fun `保留中の質問を最新のものから要約する`() {
        val messages = listOf(
            message("2026-12-14T01:00:00Z", interaction("old", "questions", state = "answered", question = "古い質問")),
            message(
                "2026-12-14T02:00:00.5Z",
                interaction("q", "questions", state = "pending", question = "どちらの案で進めますか？", extraQuestion = "期限は？"),
            ),
        )

        val summary = pendingInteractionSummary(messages)!!

        assertEquals("q", summary.interactionId)
        assertEquals(NeedsInputKind.QUESTION, summary.kind)
        assertEquals("どちらの案で進めますか？（ほか1件）", summary.text)
        assertEquals(parseEpochMillis("2026-12-14T02:00:00.500Z"), summary.sinceMillis)
    }

    @Test
    fun `プランの承認待ちは質問形式でも承認として扱う`() {
        val plan = interaction("p", "questions", state = "pending", question = "このプランで進めますか？").copy(kind = "plan")
        val approval = interaction("a", "approval", state = "pending", question = null)
            .copy(title = "Bash を実行", detail = "rm -rf build")

        assertEquals(NeedsInputKind.APPROVAL, pendingInteractionSummary(listOf(message("2026-12-14T00:00:00Z", plan)))?.kind)
        val summary = pendingInteractionSummary(listOf(message("2026-12-14T00:00:00Z", approval)))!!
        assertEquals(NeedsInputKind.APPROVAL, summary.kind)
        assertEquals("Bash を実行 — rm -rf build", summary.text)
    }

    @Test
    fun `保留中のものが無ければ要約はない`() {
        assertNull(pendingInteractionSummary(listOf(message("2026-12-14T00:00:00Z", interaction("x", "approval", "closed", null)))))
    }

    private fun interaction(id: String, type: String, state: String, question: String?, extraQuestion: String? = null) = InteractionDto(
        id = id,
        type = type,
        state = state,
        questions = listOfNotNull(question, extraQuestion).mapIndexed { i, text -> QuestionDto(id = "$id-$i", type = "select", question = text) },
    )

    private fun message(timestamp: String, interaction: InteractionDto) = MessageDto(
        id = "m-${interaction.id}",
        role = "assistant",
        timestamp = timestamp,
        blocks = listOf(BlockDto(type = "interaction", interaction = interaction)),
    )

    private fun row(id: String, status: String, updatedAt: Long?) = SessionListItemUiState(
        session = SessionUiModel(
            id = id,
            provider = "claude",
            providerName = "Claude Code",
            project = "p",
            title = null,
            cwd = "/w/p",
            status = status,
            lastMessage = null,
            canSend = true,
            model = null,
            effort = null,
            mode = null,
            contextUsedTokens = null,
            contextWindowTokens = null,
            contextUsedPercent = null,
            costUsd = null,
            costEstimated = null,
            archived = false,
            live = true,
            updatedAtMillis = updatedAt,
        ),
        relativeUpdatedAt = "",
    )
}

package com.tohutohu.herdrcompanion.ui.sessions

import com.tohutohu.herdrcompanion.data.api.InteractionDto
import com.tohutohu.herdrcompanion.data.api.MessageDto
import com.tohutohu.herdrcompanion.data.api.Status
import com.tohutohu.herdrcompanion.model.SessionUiModel
import kotlin.time.Instant

/**
 * "Need Inputs": sessions stopped until the user answers them, a question
 * (`waiting_input`) or an approval, finished plans included (`waiting_approval`).
 * A failed session is not one: nothing is waiting there to be answered.
 */
val NEEDS_INPUT_STATUSES = setOf(Status.WAITING_INPUT, Status.WAITING_APPROVAL)

val SessionUiModel.needsInput: Boolean get() = status in NEEDS_INPUT_STATUSES

enum class NeedsInputKind(val label: String) {
    QUESTION("質問"),
    APPROVAL("承認"),
    ;

    companion object {
        fun of(status: String): NeedsInputKind? = when (status) {
            Status.WAITING_INPUT -> QUESTION
            Status.WAITING_APPROVAL -> APPROVAL
            else -> null
        }
    }
}

/**
 * Longest-waiting first, so an old question is not buried under new ones.
 * A row whose time is unknown goes last; ties keep a stable order by id.
 */
fun <T> List<T>.sortedLongestWaitingFirst(id: (T) -> String, since: (T) -> Long?): List<T> =
    sortedWith(compareBy<T, Long?>(nullsLast()) { since(it) }.thenBy { id(it) })

/** The sessions waiting for the user, longest-waiting first. */
fun List<SessionListItemUiState>.needsInputLongestWaitingFirst(): List<SessionListItemUiState> =
    filter { it.session.needsInput }.sortedLongestWaitingFirst({ it.session.id }, { it.session.updatedAtMillis })

/** What a waiting session asks, taken from its newest pending question or approval. */
data class PendingInteractionSummary(
    val interactionId: String,
    val kind: NeedsInputKind,
    val text: String,
    /** When the question or approval was asked, in epoch milliseconds; null when unknown. */
    val sinceMillis: Long?,
    /** The pending interaction itself, so it can be answered where it is listed. */
    val interaction: InteractionDto,
)

/** The newest pending interaction in [messages], summarized for a list row; null when there is none. */
fun pendingInteractionSummary(messages: List<MessageDto>): PendingInteractionSummary? {
    for (message in messages.asReversed()) {
        val interaction = message.blocks.asReversed()
            .firstNotNullOfOrNull { block -> block.interaction?.takeIf { it.state == "pending" } }
            ?: continue
        return PendingInteractionSummary(
            interactionId = interaction.id,
            kind = if (interaction.type == "approval" || interaction.kind == "plan") NeedsInputKind.APPROVAL else NeedsInputKind.QUESTION,
            text = (interaction.translation ?: interaction).summaryText(),
            sinceMillis = parseEpochMillis(message.timestamp),
            interaction = interaction,
        )
    }
    return null
}

private fun InteractionDto.summaryText(): String {
    val questionTexts = questions.map { it.question.trim() }.filter { it.isNotEmpty() }
    val head = when {
        questionTexts.isNotEmpty() -> questionTexts.first() +
            if (questionTexts.size > 1) "（ほか${questionTexts.size - 1}件）" else ""
        else -> listOfNotNull(title, detail).map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" — ")
    }
    return head.replace(Regex("\\s+"), " ").trim()
}

/** An RFC 3339 time as the gateway writes it, in epoch milliseconds; null when it does not parse. */
fun parseEpochMillis(value: String?): Long? =
    value?.let { runCatching { Instant.parse(it).toEpochMilliseconds() }.getOrNull() }

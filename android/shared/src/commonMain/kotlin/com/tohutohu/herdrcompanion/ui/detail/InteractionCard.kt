package com.tohutohu.herdrcompanion.ui.detail

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tohutohu.herdrcompanion.data.api.AnswerDto
import com.tohutohu.herdrcompanion.data.api.InteractionDto
import com.tohutohu.herdrcompanion.data.api.InteractionResponseDto
import com.tohutohu.herdrcompanion.data.api.QuestionDto
import com.tohutohu.herdrcompanion.ui.SwapContent
import com.tohutohu.herdrcompanion.ui.UiMotion

/** Sentinel used as the "Other" option key. */
private const val OTHER = "__herdr_other__"

// Save only Bundle-compatible values, so pending answers survive screen
// recreation and a lazy transcript row leaving composition.
private val QuestionSelectionsSaver = mapSaver<SnapshotStateMap<String, Set<String>>>(
    save = { answers -> answers.mapValues { it.value.toList() } },
    restore = { saved ->
        mutableStateMapOf<String, Set<String>>().apply {
            saved.forEach { (id, labels) -> put(id, (labels as List<*>).map { it as String }.toSet()) }
        }
    },
)
private val QuestionTextsSaver = mapSaver<SnapshotStateMap<String, String>>(
    save = { it.toMap() },
    restore = { saved ->
        mutableStateMapOf<String, String>().apply {
            saved.forEach { (id, text) -> put(id, text as String) }
        }
    },
)

/**
 * Colors inside the card come only from the card's container/content pair. With
 * dynamic color the pending card's tertiaryContainer can be light even in dark
 * theme, so other roles (primary, tertiary, onSurfaceVariant) may not contrast
 * with it. The content color is used as the accent and the container color as
 * the color drawn on top of the accent.
 */
private val LocalCardContainer = staticCompositionLocalOf { Color.Unspecified }

private val Muted: Color
    @Composable @ReadOnlyComposable get() = LocalContentColor.current.copy(alpha = 0.75f)

private val Accent: Color
    @Composable @ReadOnlyComposable get() = LocalContentColor.current

private val OnAccent: Color
    @Composable @ReadOnlyComposable get() = LocalCardContainer.current

@Composable
fun InteractionCard(
    interaction: InteractionDto,
    enabled: Boolean,
    onRespond: (InteractionResponseDto) -> Unit,
) {
    val translated = interaction.translation != null && !LocalOriginalText.current
    CompositionLocalProvider(LocalInteractionTranslated provides translated) {
        InteractionCardContent(if (translated) interaction.translation else interaction, enabled, onRespond)
    }
}

/**
 * [InteractionCard] outside a transcript, such as the Mac's Need Inputs window.
 * [accepted] are the interactions whose answer the gateway took, which stay
 * busy until the session moves on.
 */
@Composable
fun StandaloneInteractionCard(
    interaction: InteractionDto,
    enabled: Boolean,
    accepted: Set<String>,
    onRespond: (InteractionResponseDto) -> Unit,
) {
    CompositionLocalProvider(LocalAnsweredInteractions provides accepted) {
        InteractionCard(interaction, enabled, onRespond)
    }
}

private val LocalInteractionTranslated = staticCompositionLocalOf { false }

@Composable
private fun dialogLabel(english: String, japanese: String): String =
    if (LocalInteractionTranslated.current) japanese else english

@Composable
private fun InteractionCardContent(
    interaction: InteractionDto,
    enabled: Boolean,
    onRespond: (InteractionResponseDto) -> Unit,
) {
    val pending = interaction.isPending
    // An accepted answer keeps the card busy until the transcript reports it
    // answered; otherwise the controls come back and a second press fails.
    val accepted = interaction.id in LocalAnsweredInteractions.current
    val active = enabled && !accepted
    // Remember which control was pressed, but use the caller's request state
    // to drive progress. Re-enabling after a failure restores the same control.
    var submitted by remember(interaction.id) { mutableStateOf<InteractionResponseDto?>(null) }
    LaunchedEffect(active, pending) {
        if (active || !pending) submitted = null
    }
    val respond: (InteractionResponseDto) -> Unit = {
        submitted = it
        onRespond(it)
    }
    val responding = pending && !active && (submitted != null || accepted)
    // Answering settles the card: its colours fade and the controls give way
    // to the summary instead of snapping.
    val container by animateColorAsState(
        if (pending) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        animationSpec = UiMotion.feedback(),
        label = "cardContainer",
    )
    val content by animateColorAsState(
        if (pending) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = UiMotion.feedback(),
        label = "cardContent",
    )
    Card(
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
        modifier = Modifier.fillMaxWidth(),
    ) {
        CompositionLocalProvider(LocalCardContainer provides container) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                interaction.title?.let { Text(it, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold) }
                AnimatedContent(
                    targetState = pending,
                    transitionSpec = { resizeFade() },
                    label = "interaction",
                ) { open ->
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        when {
                            !open -> AnsweredSummary(interaction)
                            !interaction.supported -> Unsupported(interaction)
                            interaction.type == "approval" -> Approval(interaction, active, if (responding) submitted?.decision else null, respond)
                            interaction.type == "questions" -> Questions(interaction, active, responding, respond)
                            else -> Unsupported(interaction)
                        }
                    }
                }
            }
        }
    }
}

/** Swaps content in the same time a row takes to open, without bouncing. */
private fun AnimatedContentTransitionScope<*>.resizeFade(): ContentTransform =
    fadeIn(tween(UiMotion.FadeInMs)) togetherWith fadeOut(tween(UiMotion.FadeOutMs)) using
        SizeTransform(clip = false) { _, _ -> UiMotion.resize() }

@Composable
private fun AnsweredSummary(interaction: InteractionDto) {
    interaction.questions.forEach { Text("• ${it.question}", style = MaterialTheme.typography.bodySmall) }
    interaction.detail?.let { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
    val summary = when (interaction.state) {
        "answered" -> interaction.answer?.takeIf { it.isNotBlank() }?.let { "Answered: $it" } ?: dialogLabel("Answered", "回答済み")
        else -> dialogLabel("No longer waiting for an answer", "回答待ちは終了しました")
    }
    Text(summary, style = MaterialTheme.typography.bodySmall, color = Muted)
}

/** A prompt the app cannot answer, shown read-only. */
@Composable
private fun Unsupported(interaction: InteractionDto) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        interaction.questions.forEach { Text("• ${it.question}", style = MaterialTheme.typography.bodySmall) }
        interaction.detail?.takeIf { it.isNotBlank() }?.let {
            Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
        Text(dialogLabel("This prompt can't be answered from the app.", "この確認にはアプリから回答できません。"), style = MaterialTheme.typography.bodySmall, color = Muted)
    }
}

@Composable
private fun filledButtonColors() = ButtonDefaults.buttonColors(
    containerColor = Accent,
    contentColor = OnAccent,
    disabledContainerColor = LocalContentColor.current.copy(alpha = 0.12f),
    disabledContentColor = LocalContentColor.current.copy(alpha = 0.38f),
)

@Composable
private fun outlinedButtonColors() = ButtonDefaults.outlinedButtonColors(
    contentColor = LocalContentColor.current,
    disabledContentColor = LocalContentColor.current.copy(alpha = 0.38f),
)

@Composable
private fun Approval(
    interaction: InteractionDto,
    enabled: Boolean,
    submittingDecision: String?,
    onRespond: (InteractionResponseDto) -> Unit,
) {
    interaction.detail?.let {
        Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        interaction.decisions.forEach { d ->
            val label = when (d) {
                "approve" -> dialogLabel("Approve", "承認")
                "approve_session" -> dialogLabel("Always", "このセッションで許可")
                "deny" -> dialogLabel("Deny", "拒否")
                else -> d
            }
            val onClick = { onRespond(InteractionResponseDto(interactionId = interaction.id, decision = d)) }
            if (d == "deny") {
                OutlinedButton(onClick = onClick, enabled = enabled, colors = outlinedButtonColors()) {
                    ResponseButtonLabel(label, busy = submittingDecision == d)
                }
            } else {
                Button(onClick = onClick, enabled = enabled, colors = filledButtonColors()) {
                    ResponseButtonLabel(label, busy = submittingDecision == d)
                }
            }
        }
    }
}

@Composable
private fun Questions(
    interaction: InteractionDto,
    enabled: Boolean,
    responding: Boolean,
    onRespond: (InteractionResponseDto) -> Unit,
) {
    // question id -> selected labels (OTHER marks the free-text choice)
    val selections = rememberSaveable(interaction.id, saver = QuestionSelectionsSaver) { mutableStateMapOf<String, Set<String>>() }
    val otherTexts = rememberSaveable(interaction.id, saver = QuestionTextsSaver) { mutableStateMapOf<String, String>() }

    interaction.questions.forEach { q ->
        QuestionView(
            q,
            selected = selections[q.id].orEmpty(),
            otherText = otherTexts[q.id].orEmpty(),
            enabled = enabled,
            onSelect = { selections[q.id] = it },
            onOtherText = { otherTexts[q.id] = it },
        )
    }

    fun answerFor(q: QuestionDto): AnswerDto? {
        val sel = selections[q.id].orEmpty()
        val other = otherTexts[q.id].orEmpty().trim()
        val labels = sel.filter { it != OTHER }
        val useOther = OTHER in sel || q.type == "text"
        return when {
            q.type == "multiselect" -> if (labels.isEmpty() && !(useOther && other.isNotEmpty())) null
            else AnswerDto(selected = labels, text = other.takeIf { useOther && it.isNotEmpty() })
            useOther -> if (other.isEmpty()) null else AnswerDto(text = other)
            labels.isNotEmpty() -> AnswerDto(selected = labels.take(1))
            else -> null
        }
    }

    val answers = interaction.questions.associate { it.id to answerFor(it) }
    val complete = answers.values.all { it != null }
    Button(
        enabled = enabled && complete,
        colors = filledButtonColors(),
        onClick = {
            onRespond(
                InteractionResponseDto(
                    interactionId = interaction.id,
                    answers = answers.mapValues { it.value!! },
                ),
            )
        },
    ) { ResponseButtonLabel(dialogLabel("Answer", "回答する"), busy = responding) }
}

/** Keep the button's label-sized footprint while the request is in flight. */
@Composable
private fun ResponseButtonLabel(label: String, busy: Boolean) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.semantics {
            if (busy) {
                contentDescription = label
                stateDescription = "Sending response"
            }
        },
    ) {
        Text(label, modifier = Modifier.alpha(0f).clearAndSetSemantics {})
        SwapContent(busy) { sending ->
            if (sending) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = LocalContentColor.current,
                )
            } else {
                Text(label)
            }
        }
    }
}

/** An option's preview, kept unwrapped so ASCII mockups keep their shape. */
@Composable
private fun OptionPreview(label: String, preview: String) {
    Column(
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .background(LocalContentColor.current.copy(alpha = 0.08f), RoundedCornerShape(8.dp))
            .padding(8.dp),
    ) {
        Text("Preview: $label", style = MaterialTheme.typography.labelMedium, color = Muted)
        Text(
            preview,
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall,
            softWrap = false,
            modifier = Modifier.horizontalScroll(rememberScrollState()),
        )
    }
}

@Composable
private fun QuestionView(
    q: QuestionDto,
    selected: Set<String>,
    otherText: String,
    enabled: Boolean,
    onSelect: (Set<String>) -> Unit,
    onOtherText: (String) -> Unit,
) {
    val multi = q.type == "multiselect"
    Column(
        modifier = if (multi) Modifier else Modifier.selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        q.header?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = Muted)
        }
        Text(q.question, style = MaterialTheme.typography.bodyLarge)

        val onResize = LocalRowResize.current
        fun toggle(key: String) {
            // A choice can bring up its preview or the text field.
            onResize()
            onSelect(
                if (multi) {
                    if (key in selected) selected - key else selected + key
                } else {
                    setOf(key)
                },
            )
        }

        val choices = q.options.map { (it.value ?: it.label) to it.description } +
            if (q.allowOther && q.type != "text") listOf(OTHER to null) else emptyList()
        choices.forEach { (key, description) ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .then(
                        if (multi) Modifier.toggleable(
                            value = key in selected,
                            enabled = enabled,
                            role = Role.Checkbox,
                            onValueChange = { toggle(key) },
                        ) else Modifier.selectable(
                            selected = key in selected,
                            enabled = enabled,
                            role = Role.RadioButton,
                            onClick = { toggle(key) },
                        ),
                    ),
            ) {
                if (multi) {
                    Checkbox(
                        modifier = Modifier.size(48.dp),
                        checked = key in selected,
                        enabled = enabled,
                        onCheckedChange = null,
                        colors = CheckboxDefaults.colors(
                            checkedColor = Accent,
                            checkmarkColor = OnAccent,
                            uncheckedColor = LocalContentColor.current.copy(alpha = 0.6f),
                        ),
                    )
                } else {
                    RadioButton(
                        modifier = Modifier.size(48.dp),
                        selected = key in selected,
                        enabled = enabled,
                        onClick = null,
                        colors = RadioButtonDefaults.colors(
                            selectedColor = Accent,
                            unselectedColor = LocalContentColor.current.copy(alpha = 0.6f),
                        ),
                    )
                }
                Column {
                    Text(if (key == OTHER) q.otherLabel?.let { "$it…" } ?: dialogLabel("Other…", "その他…")
                        else q.options.firstOrNull { (it.value ?: it.label) == key }?.label ?: key)
                    description?.takeIf { it.isNotBlank() }?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                }
            }
        }
        // Like Claude Code, show the preview of the chosen option, or of the
        // first one until something is chosen.
        val previewed = q.options.firstOrNull { (it.value ?: it.label) in selected && !it.preview.isNullOrBlank() }
            ?: q.options.firstOrNull { !it.preview.isNullOrBlank() }.takeIf { selected.isEmpty() }
        AnimatedContent(
            targetState = previewed,
            transitionSpec = { resizeFade() },
            label = "preview",
        ) { option ->
            if (option != null) OptionPreview(option.label, option.preview.orEmpty())
        }
        AnimatedVisibility(
            visible = OTHER in selected || q.type == "text",
            enter = expandVertically(UiMotion.resize()) + fadeIn(tween(UiMotion.FadeInMs)),
            exit = shrinkVertically(UiMotion.resize()) + fadeOut(tween(UiMotion.FadeOutMs)),
        ) {
            OutlinedTextField(
                value = otherText,
                enabled = enabled,
                onValueChange = onOtherText,
                placeholder = { Text(q.otherLabel ?: dialogLabel("Your answer", "回答を入力")) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = LocalContentColor.current,
                    unfocusedTextColor = LocalContentColor.current,
                    cursorColor = Accent,
                    focusedBorderColor = Accent,
                    unfocusedBorderColor = LocalContentColor.current.copy(alpha = 0.4f),
                    focusedPlaceholderColor = Muted,
                    unfocusedPlaceholderColor = Muted,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

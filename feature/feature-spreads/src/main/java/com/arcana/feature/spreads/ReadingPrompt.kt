package com.arcana.feature.spreads

import android.content.Context
import com.arcana.core.domain.model.DrawnCard
import com.arcana.core.domain.model.Orientation
import com.arcana.core.domain.model.Spread
import com.arcana.core.domain.prompt.PromptTemplateEngine
import com.arcana.core.domain.prompt.PromptValue
import com.arcana.core.domain.prompt.RenderResult
import com.arcana.service.ai.InterpretationTone

/**
 * Builds the structured prompt a reader can paste into any AI chat: role and output rules,
 * the spread and its positions, the drawn cards with keywords, the question and the tone.
 */
fun buildReadingPrompt(
    context: Context,
    spread: Spread,
    drawn: List<DrawnCard>,
    question: String,
    tone: InterpretationTone,
    customTemplate: String = "",
): String {
    if (customTemplate.isNotBlank()) {
        val sortedPositions = spread.positions.sortedBy { it.index }
        val positionItems = sortedPositions.map { position ->
            mapOf(
                "index" to PromptValue.Number(position.index),
                "position_label" to PromptValue.Text(position.label),
                "position_meaning" to PromptValue.Text(position.meaning),
            )
        }
        val positionsText = sortedPositions.joinToString("\n") { position ->
            if (position.meaning.isNotBlank()) {
                context.getString(R.string.spreads_prompt_position, position.index, position.label, position.meaning)
            } else {
                context.getString(R.string.spreads_prompt_position_plain, position.index, position.label)
            }
        }
        val sortedDrawn = drawn.sortedBy { it.positionIndex }
        val cardItems = sortedDrawn.mapIndexed { index, drawnCard ->
            val reversed = drawnCard.orientation == Orientation.REVERSED
            val orientation = context.getString(if (reversed) R.string.spreads_prompt_reversed else R.string.spreads_prompt_upright)
            val position = spread.positions.firstOrNull { it.index == drawnCard.positionIndex }
            val keywords = if (reversed) drawnCard.card.keywordsReversed else drawnCard.card.keywordsUpright
            mapOf(
                "number" to PromptValue.Number(index + 1),
                "card_name" to PromptValue.Text(drawnCard.card.name),
                "orientation" to PromptValue.Text(orientation),
                "position_label" to PromptValue.Text(position?.label.orEmpty()),
                "position_meaning" to PromptValue.Text(position?.meaning.orEmpty()),
                "keywords" to PromptValue.Text(keywords.joinToString(", ")),
            )
        }
        val cardsText = buildString {
            sortedDrawn.forEachIndexed { index, drawnCard ->
                val reversed = drawnCard.orientation == Orientation.REVERSED
                val orientation = context.getString(if (reversed) R.string.spreads_prompt_reversed else R.string.spreads_prompt_upright)
                val position = spread.positions.firstOrNull { it.index == drawnCard.positionIndex }
                if (position != null) {
                    appendLine(context.getString(R.string.spreads_prompt_card, index + 1, position.label, drawnCard.card.name, orientation))
                } else {
                    appendLine(context.getString(R.string.spreads_prompt_card_plain, index + 1, drawnCard.card.name, orientation))
                }
                val keywords = if (reversed) drawnCard.card.keywordsReversed else drawnCard.card.keywordsUpright
                if (keywords.isNotEmpty()) {
                    appendLine(context.getString(R.string.spreads_prompt_keywords, keywords.joinToString(", ")))
                }
            }
        }.trimEnd()
        val trimmedQuestion = question.trim()
        val ctx = mapOf(
            "spread_name" to PromptValue.Text(spread.name),
            "positions_text" to PromptValue.Text(positionsText),
            "positions" to PromptValue.Items(positionItems),
            "question" to PromptValue.Text(trimmedQuestion),
            "has_question" to PromptValue.Flag(trimmedQuestion.isNotBlank()),
            "tone" to PromptValue.Text(context.getString(tone.labelRes())),
            "language" to PromptValue.Text(readingLanguage(context)),
            "cards" to PromptValue.Items(cardItems),
            "cards_text" to PromptValue.Text(cardsText),
        )
        val rendered = PromptTemplateEngine.render(customTemplate, ctx)
        if (rendered is RenderResult.Success) return rendered.text
    }
    return defaultReadingPrompt(context, spread, drawn, question, tone)
}

private fun readingLanguage(context: Context): String {
    val locale = context.resources.configuration.locales[0]
    if (locale.language == "zh") {
        val traditional = locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO")
        return if (traditional) "Traditional Chinese" else "Simplified Chinese"
    }
    return locale.getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }
}

private fun defaultReadingPrompt(
    context: Context,
    spread: Spread,
    drawn: List<DrawnCard>,
    question: String,
    tone: InterpretationTone,
): String = buildString {
    appendLine(context.getString(R.string.spreads_prompt_intro))
    appendLine()
    appendLine(context.getString(R.string.spreads_prompt_spread, spread.name))
    for (position in spread.positions.sortedBy { it.index }) {
        if (position.meaning.isNotBlank()) {
            appendLine(context.getString(R.string.spreads_prompt_position, position.index, position.label, position.meaning))
        } else {
            appendLine(context.getString(R.string.spreads_prompt_position_plain, position.index, position.label))
        }
    }
    appendLine()
    if (question.isNotBlank()) {
        appendLine(context.getString(R.string.spreads_prompt_question, question.trim()))
    }
    appendLine(context.getString(R.string.spreads_prompt_tone, context.getString(tone.labelRes())))
    appendLine()
    appendLine(context.getString(R.string.spreads_prompt_cards))
    drawn.sortedBy { it.positionIndex }.forEachIndexed { index, drawnCard ->
        val reversed = drawnCard.orientation == Orientation.REVERSED
        val orientation = context.getString(if (reversed) R.string.spreads_prompt_reversed else R.string.spreads_prompt_upright)
        val position = spread.positions.firstOrNull { it.index == drawnCard.positionIndex }
        if (position != null) {
            appendLine(context.getString(R.string.spreads_prompt_card, index + 1, position.label, drawnCard.card.name, orientation))
        } else {
            appendLine(context.getString(R.string.spreads_prompt_card_plain, index + 1, drawnCard.card.name, orientation))
        }
        val keywords = if (reversed) drawnCard.card.keywordsReversed else drawnCard.card.keywordsUpright
        if (keywords.isNotEmpty()) {
            appendLine(context.getString(R.string.spreads_prompt_keywords, keywords.joinToString(", ")))
        }
    }
    appendLine()
    append(context.getString(R.string.spreads_prompt_rules))
    appendLine()
    append(context.getString(R.string.spreads_prompt_language, readingLanguage(context)))
}

package com.arcana.feature.spreads

import android.content.Context
import com.arcana.core.domain.model.Arcana
import com.arcana.core.domain.model.DrawnCard
import com.arcana.core.domain.model.Element
import com.arcana.core.domain.model.Rank
import com.arcana.core.domain.model.SpreadDifficulty
import com.arcana.core.domain.model.SpreadLayout
import com.arcana.core.domain.model.Suit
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
                "keywords" to PromptValue.Text(keywords.joinToString(if (readingLanguage(context).contains("Chinese")) "、" else ", ")),
            ) + cardMetadata(drawnCard, readingLanguage(context).contains("Chinese"))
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
        ) + spreadMetadata(spread, readingLanguage(context).contains("Chinese"))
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

private fun cardMetadata(drawnCard: DrawnCard, chinese: Boolean): Map<String, PromptValue> {
    val card = drawnCard.card
    val arcana = card.arcana
    return mapOf(
        "upright_meaning" to PromptValue.Text(card.uprightMeaning),
        "reversed_meaning" to PromptValue.Text(card.reversedMeaning),
        "card_description" to PromptValue.Text(card.description),
        "element" to PromptValue.Text(card.element?.let { elementName(it, chinese) }.orEmpty()),
        "astrology" to PromptValue.Text(card.astrology.orEmpty()),
        "numerology" to PromptValue.Text(card.numerology.orEmpty()),
        "arcana_type" to PromptValue.Text(if (card.isMajor) { if (chinese) "大阿卡纳" else "Major Arcana" } else { if (chinese) "小阿卡纳" else "Minor Arcana" }),
        "arcana_number" to PromptValue.Text(when (arcana) { is Arcana.Major -> arcana.number.toString(); is Arcana.Minor -> arcana.rank.numericValue.toString() }),
        "suit" to PromptValue.Text(card.suit?.let { suitName(it, chinese) }.orEmpty()),
        "rank" to PromptValue.Text((arcana as? Arcana.Minor)?.rank?.let { rankName(it, chinese) }.orEmpty()),
    )
}

private fun spreadMetadata(spread: Spread, chinese: Boolean): Map<String, PromptValue> = mapOf(
    "spread_description" to PromptValue.Text(spread.description),
    "spread_layout" to PromptValue.Text(spreadLayoutName(spread.layout, chinese)),
    "spread_difficulty" to PromptValue.Text(spreadDifficultyName(spread.difficulty, chinese)),
    "spread_card_count" to PromptValue.Number(spread.cardCount),
)

private fun elementName(value: Element, chinese: Boolean) = when (value) {
    Element.FIRE -> if (chinese) "火" else "Fire"
    Element.WATER -> if (chinese) "水" else "Water"
    Element.AIR -> if (chinese) "风" else "Air"
    Element.EARTH -> if (chinese) "土" else "Earth"
    Element.SPIRIT -> if (chinese) "灵性" else "Spirit"
}

private fun suitName(value: Suit, chinese: Boolean) = when (value) {
    Suit.WANDS -> if (chinese) "权杖" else "Wands"
    Suit.CUPS -> if (chinese) "圣杯" else "Cups"
    Suit.SWORDS -> if (chinese) "宝剑" else "Swords"
    Suit.PENTACLES -> if (chinese) "星币" else "Pentacles"
}

private fun rankName(value: Rank, chinese: Boolean) = if (!chinese) value.displayName else when (value) {
    Rank.ACE -> "王牌"; Rank.TWO -> "二"; Rank.THREE -> "三"; Rank.FOUR -> "四"; Rank.FIVE -> "五";
    Rank.SIX -> "六"; Rank.SEVEN -> "七"; Rank.EIGHT -> "八"; Rank.NINE -> "九"; Rank.TEN -> "十";
    Rank.PAGE -> "侍从"; Rank.KNIGHT -> "骑士"; Rank.QUEEN -> "王后"; Rank.KING -> "国王"
}

private fun spreadLayoutName(value: SpreadLayout, chinese: Boolean) = when (value) {
    SpreadLayout.LINEAR -> if (chinese) "线性排列" else "Linear"; SpreadLayout.GRID -> if (chinese) "网格排列" else "Grid";
    SpreadLayout.CELTIC_CROSS -> if (chinese) "凯尔特十字" else "Celtic Cross"; SpreadLayout.HORSESHOE -> if (chinese) "马蹄形" else "Horseshoe";
    SpreadLayout.YEAR_WHEEL -> if (chinese) "年轮" else "Year Wheel"; SpreadLayout.CUSTOM -> if (chinese) "自定义" else "Custom"
}

private fun spreadDifficultyName(value: SpreadDifficulty, chinese: Boolean) = when (value) {
    SpreadDifficulty.BEGINNER -> if (chinese) "初级" else "Beginner";
    SpreadDifficulty.INTERMEDIATE -> if (chinese) "中级" else "Intermediate";
    SpreadDifficulty.ADVANCED -> if (chinese) "高级" else "Advanced"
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

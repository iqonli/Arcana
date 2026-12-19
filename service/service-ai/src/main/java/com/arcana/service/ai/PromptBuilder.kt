package com.arcana.service.ai

import android.content.Context
import com.arcana.core.domain.model.Orientation
import com.arcana.core.domain.prompt.PromptTemplateEngine
import com.arcana.core.domain.prompt.PromptValue
import com.arcana.core.domain.prompt.RenderResult
import java.util.Locale

/**
 * The prompt for a large hosted model, which can be trusted with the whole reading at once. The
 * on-device model gets [ReadingScript] instead.
 */
internal object PromptBuilder {

    fun system(
        tone: InterpretationTone,
        language: String? = null,
        summaryHeading: String = "## Summary",
        customTemplate: String = "",
    ): String {
        if (customTemplate.isNotBlank()) {
            val ctx = mapOf(
                "tone" to PromptValue.Text(tone.name.lowercase(Locale.ROOT).replaceFirstChar(Char::uppercase)),
                "tone_hint" to PromptValue.Text(ReadingScript.voice(tone)),
                "language" to PromptValue.Text(language.orEmpty()),
                "summary_heading" to PromptValue.Text(summaryHeading),
            )
            val rendered = PromptTemplateEngine.render(customTemplate, ctx)
            if (rendered is RenderResult.Success) return rendered.text
        }
        return defaultSystem(tone, language, summaryHeading)
    }

    private fun defaultSystem(
        tone: InterpretationTone,
        language: String?,
        summaryHeading: String,
    ): String = buildString {
        append(ReadingScript.voice(tone))
        append("\n\n")
        append("Format the reading in Markdown, exactly like this:\n\n")
        append("One section per card, in the order given, each under the heading shown for it and 2 or 3 sentences long. Tie the card's meaning to its place in the spread.\n\n")
        append("Then a last section headed \"$summaryHeading\": 2 to 4 sentences on what the cards add up to. If a question was asked, answer it plainly here.\n\n")
        append("Cover every card. Do not add cards that were not drawn. No preamble and no sign-off.")
        if (!language.isNullOrBlank()) {
            append("\n\nAnswer in $language.")
        }
    }

    fun user(
        request: InterpretationRequest,
        language: String? = null,
        customTemplate: String = "",
    ): String {
        if (customTemplate.isNotBlank()) {
            val drawn = request.drawnCards.sortedBy { it.positionIndex }
            val question = ReadingScript.question(request)
            val chinese = language?.contains("Chinese", ignoreCase = true) == true
            val cardItems = drawn.mapIndexed { i, card ->
                val position = request.spread.positions.firstOrNull { it.index == card.positionIndex }
                val reversed = card.orientation == Orientation.REVERSED
                val keywords = if (reversed) card.card.keywordsReversed else card.card.keywordsUpright
                mapOf(
                    "number" to PromptValue.Number(i + 1),
                    "card_name" to PromptValue.Text(card.card.name),
                    "orientation" to PromptValue.Text(if (reversed) "reversed" else "upright"),
                    "position_label" to PromptValue.Text(position?.label.orEmpty()),
                    "position_meaning" to PromptValue.Text(position?.meaning.orEmpty()),
                    "keywords" to PromptValue.Text(keywords.joinToString(", ")),
                    "heading" to PromptValue.Text(ReadingScript.heading(card, position, numbered = drawn.size > 1, chinese = chinese)),
                    "card_brief" to PromptValue.Text(ReadingScript.cardBrief(i + 1, drawn.size, card, position)),
                )
            }
            val cardsText = cardItems.joinToString("\n\n") {
                "${it["card_brief"]!!.asText()}\nHeading to use: ${it["heading"]!!.asText()}"
            }
            val ctx = mapOf(
                "question" to PromptValue.Text(question.orEmpty()),
                "has_question" to PromptValue.Flag(question?.isNotBlank() == true),
                "spread_name" to PromptValue.Text(request.spread.name),
                "card_count" to PromptValue.Number(drawn.size),
                "cards" to PromptValue.Items(cardItems),
                "cards_text" to PromptValue.Text(cardsText),
            )
            val rendered = PromptTemplateEngine.render(customTemplate, ctx)
            if (rendered is RenderResult.Success) return rendered.text
        }
        return defaultUser(request, language)
    }

    private fun defaultUser(request: InterpretationRequest, language: String?): String = buildString {
        val drawn = request.drawnCards.sortedBy { it.positionIndex }
        val question = ReadingScript.question(request)
        val chinese = language?.contains("Chinese", ignoreCase = true) == true
        appendLine(if (question != null) "The reader asks: \"$question\"" else "The reader has no particular question. They want to know where things stand right now.")
        appendLine("Spread: ${request.spread.name}.")
        appendLine()
        drawn.forEachIndexed { i, card ->
            val position = request.spread.positions.firstOrNull { it.index == card.positionIndex }
            appendLine(ReadingScript.cardBrief(i + 1, drawn.size, card, position))
            appendLine("Heading to use: ${ReadingScript.heading(card, position, numbered = drawn.size > 1, chinese = chinese)}")
            appendLine()
        }
    }

    fun responseLanguage(context: Context): String {
        val locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
        return when (locale.language) {
            "zh" -> {
                val traditional = locale.script == "Hant" || locale.country == "TW" || locale.country == "HK" || locale.country == "MO"
                if (traditional) "Traditional Chinese" else "Simplified Chinese"
            }
            "en" -> "English"
            else -> locale.getDisplayLanguage(Locale.ENGLISH).ifBlank { "English" }
        }
    }
}

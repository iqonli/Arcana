package com.arcana.service.ai

import com.arcana.core.domain.model.DrawnCard
import com.arcana.core.domain.model.Orientation
import com.arcana.core.domain.model.Position
import com.arcana.core.domain.model.Spread
import com.arcana.core.domain.model.SpreadLayout
import com.arcana.core.domain.prompt.PromptTemplateEngine
import com.arcana.core.domain.prompt.PromptTemplates
import com.arcana.core.domain.prompt.PromptValue
import com.arcana.core.domain.prompt.RenderResult
import java.util.Locale

/**
 * A reading, planned as a conversation for a small on-device model.
 *
 * Small models drift when asked to hold a format across a whole reading: they skip cards, invent
 * ones that were not drawn, and mangle headings. So the app keeps the structure and the model is
 * only ever asked for a few sentences about one card at a time, with that card's own keywords in
 * front of it. The headings are written by the app and never pass through the model.
 *
 * The wording here was settled by running it against real models with `tools/reading-cli`. What
 * mattered most, in order: asking as a brief ("write to the reader") rather than in the reader's
 * own voice, which the smallest models answered in the first person; making each reply open on
 * "You"; and keeping the reply to whole sentences with a grammar.
 */
data class ReadingScript(
    val system: String,
    /** What is being read: the question and the spread. It leads the first turn. */
    val opening: String,
    val turns: List<Turn>,
    val chinese: Boolean = false,
) {
    data class Turn(
        /** Markdown shown above what the model writes. */
        val heading: String,
        /** What the model is asked. */
        val prompt: String,
        /** The shape the answer must take, in llama.cpp's GBNF. */
        val grammar: String,
        val maxTokens: Int,
        /** One line that stands for this card when the conversation has to be started over. */
        val recap: String?,
    )

    /**
     * What to say to begin the conversation at turn [index]: the opening, the cards before it in a
     * line each, then the turn. Turn 0 always starts this way. A later turn does when the model's
     * context has filled up, which a spread of twenty-odd cards can do.
     */
    fun promptFrom(index: Int): String = buildString {
        append(opening)
        val before = turns.take(index).mapNotNull { it.recap }
        if (before.isNotEmpty()) {
            append(if (chinese) "已经解读的牌：\n" else "Cards already read:\n")
            before.forEach { append(it).append('\n') }
            append('\n')
        }
        append(turns[index].prompt)
    }

    /** Who a reply opens on. */
    enum class Subject { READER, SOMEONE_ELSE }

    companion object {
        private const val CARD_TOKENS = 260
        private const val SUMMARY_TOKENS = 340
        private const val QUESTION_LIMIT = 300

        fun of(
            request: InterpretationRequest,
            language: String? = null,
            summaryHeading: String = "## Summary",
            templates: PromptTemplates = PromptTemplates(),
            chinese: Boolean = language == "Simplified Chinese" || language == "Traditional Chinese",
        ): ReadingScript {
            val drawn = request.drawnCards.sortedBy { it.positionIndex }
            val question = question(request)
            val single = drawn.size == 1
            // A long spread gets less on each card, or reading it takes minutes.
            val length = when {
                single -> 3..4
                drawn.size <= 5 -> 2..3
                else -> 2..2
            }
            val turns = ArrayList<Turn>()

            drawn.forEachIndexed { i, card ->
                val position = request.spread.positions.firstOrNull { it.index == card.positionIndex }
                val brief = cardBrief(i + 1, drawn.size, card, position, chinese)
                val defaultPrompt = if (chinese) {
                    brief + "\n\n请面向求牌者写 ${if (length.first == length.last) length.first.toString() else "${length.first} 至 ${length.last}"} 句话，说明这张牌" +
                        if (question != null) "对其问题的启示。" else "对其当下生活的启示。"
                } else {
                    brief + "\n\n" +
                        "Write ${count(length)} sentences to the reader about what this card says" +
                        (if (question != null) " about their question." else " about their life right now.")
                }
                val customCardPrompt = if (templates.localCard.isNotBlank()) {
                    val reversed = card.orientation == Orientation.REVERSED
                    val keywords = if (reversed) card.card.keywordsReversed else card.card.keywordsUpright
                    val ctx = mapOf(
                        "number" to PromptValue.Number(i + 1),
                        "total" to PromptValue.Number(drawn.size),
                        "card_name" to PromptValue.Text(card.card.name),
                        "orientation" to PromptValue.Text(if (reversed) { if (chinese) "逆位" else "reversed" } else { if (chinese) "正位" else "upright" }),
                        "position_label" to PromptValue.Text(position?.label.orEmpty()),
                        "position_meaning" to PromptValue.Text(position?.meaning.orEmpty()),
                        "keywords" to PromptValue.Text(keywords.joinToString(if (chinese) "、" else ", ")),
                        "card_brief" to PromptValue.Text(cardBrief(i + 1, drawn.size, card, position, chinese)),
                        "sentence_count" to PromptValue.Text(if (chinese) { if (length.first == length.last) length.first.toString() else "${length.first} 至 ${length.last}" } else count(length)),
                        "question" to PromptValue.Text(question.orEmpty()),
                        "has_question" to PromptValue.Flag(question != null),
                    ) + cardMetadata(card, chinese) + spreadMetadata(request.spread, chinese)
                    (PromptTemplateEngine.render(templates.localCard, ctx) as? RenderResult.Success)?.text
                } else {
                    null
                }
                // Only Turn.prompt may be replaced by user templates; grammar, maxTokens, heading, and recap stay immutable.
                turns += Turn(
                    heading = heading(card, position, numbered = !single, chinese = chinese),
                    prompt = customCardPrompt ?: defaultPrompt,
                    grammar = sentences(length, subject(position), chinese = chinese),
                    maxTokens = CARD_TOKENS,
                    recap = recap(card, position, chinese),
                )
            }

            if (!single) {
                val defaultSummaryPrompt = if (chinese) {
                    "这是最后一张牌。请用 2 至 4 句话将全部 ${drawn.size} 张牌联系起来" +
                        (if (question != null) "，并直接回答求牌者的问题。" else "，并说明值得带入接下来生活的启示。")
                } else {
                    "That was the last card. Write 2 to 4 sentences to the reader that tie all ${drawn.size} cards together" +
                        (if (question != null) " and answer their question plainly." else " and say what to carry forward.")
                }
                val customSummaryPrompt = if (templates.localSummary.isNotBlank()) {
                    val ctx = mapOf(
                        "total" to PromptValue.Number(drawn.size),
                        "spread_name" to PromptValue.Text(request.spread.name),
                        "question" to PromptValue.Text(question.orEmpty()),
                        "has_question" to PromptValue.Flag(question != null),
                    ) + spreadMetadata(request.spread, chinese)
                    (PromptTemplateEngine.render(templates.localSummary, ctx) as? RenderResult.Success)?.text
                } else {
                    null
                }
                turns += Turn(
                    heading = summaryHeading,
                    prompt = customSummaryPrompt ?: defaultSummaryPrompt,
                    grammar = sentences(2..4, Subject.READER, chinese = chinese),
                    maxTokens = SUMMARY_TOKENS,
                    recap = null,
                )
            }

            val opening = buildString {
                append(
                    if (question != null) {
                        if (chinese) "求牌者的问题：“$question”\n" else "The reader asks: \"$question\"\n"
                    } else {
                        if (chinese) "求牌者没有提出具体问题，只想了解目前的情况。\n"
                        else "The reader has no particular question. They want to know where things stand right now.\n"
                    },
                )
                append(if (chinese) "牌阵：${request.spread.name}。\n\n" else "Spread: ${request.spread.name}.\n\n")
            }
            return ReadingScript(system(request.tone, language, templates.localSystem, chinese), opening, turns, chinese)
        }

        internal fun cardMetadata(card: DrawnCard, chinese: Boolean): Map<String, PromptValue> {
            val arcana = card.card.arcana
            return mapOf(
                "upright_meaning" to PromptValue.Text(card.card.uprightMeaning),
                "reversed_meaning" to PromptValue.Text(card.card.reversedMeaning),
                "card_description" to PromptValue.Text(card.card.description),
                "element" to PromptValue.Text(card.card.element?.let { elementName(it, chinese) }.orEmpty()),
                "astrology" to PromptValue.Text(card.card.astrology.orEmpty()),
                "numerology" to PromptValue.Text(card.card.numerology.orEmpty()),
                "arcana_type" to PromptValue.Text(if (card.card.isMajor) { if (chinese) "大阿卡纳" else "Major Arcana" } else { if (chinese) "小阿卡纳" else "Minor Arcana" }),
                "arcana_number" to PromptValue.Text(when (arcana) { is com.arcana.core.domain.model.Arcana.Major -> arcana.number.toString(); is com.arcana.core.domain.model.Arcana.Minor -> arcana.rank.numericValue.toString() }),
                "suit" to PromptValue.Text(card.card.suit?.let { suitName(it, chinese) }.orEmpty()),
                "rank" to PromptValue.Text((arcana as? com.arcana.core.domain.model.Arcana.Minor)?.rank?.let { rankName(it, chinese) }.orEmpty()),
            )
        }

        internal fun spreadMetadata(spread: Spread, chinese: Boolean): Map<String, PromptValue> = mapOf(
            "spread_description" to PromptValue.Text(spread.description),
            "spread_layout" to PromptValue.Text(spreadLayoutName(spread.layout, chinese)),
            "spread_difficulty" to PromptValue.Text(spreadDifficultyName(spread.difficulty, chinese)),
            "spread_card_count" to PromptValue.Number(spread.cardCount),
        )

        private fun elementName(value: com.arcana.core.domain.model.Element, chinese: Boolean) = when (value) {
            com.arcana.core.domain.model.Element.FIRE -> if (chinese) "火" else "Fire"
            com.arcana.core.domain.model.Element.WATER -> if (chinese) "水" else "Water"
            com.arcana.core.domain.model.Element.AIR -> if (chinese) "风" else "Air"
            com.arcana.core.domain.model.Element.EARTH -> if (chinese) "土" else "Earth"
            com.arcana.core.domain.model.Element.SPIRIT -> if (chinese) "灵性" else "Spirit"
        }

        private fun suitName(value: com.arcana.core.domain.model.Suit, chinese: Boolean) = when (value) {
            com.arcana.core.domain.model.Suit.WANDS -> if (chinese) "权杖" else "Wands"
            com.arcana.core.domain.model.Suit.CUPS -> if (chinese) "圣杯" else "Cups"
            com.arcana.core.domain.model.Suit.SWORDS -> if (chinese) "宝剑" else "Swords"
            com.arcana.core.domain.model.Suit.PENTACLES -> if (chinese) "星币" else "Pentacles"
        }

        private fun rankName(value: com.arcana.core.domain.model.Rank, chinese: Boolean) = if (!chinese) value.displayName else when (value) {
            com.arcana.core.domain.model.Rank.ACE -> "王牌"; com.arcana.core.domain.model.Rank.TWO -> "二"; com.arcana.core.domain.model.Rank.THREE -> "三";
            com.arcana.core.domain.model.Rank.FOUR -> "四"; com.arcana.core.domain.model.Rank.FIVE -> "五"; com.arcana.core.domain.model.Rank.SIX -> "六";
            com.arcana.core.domain.model.Rank.SEVEN -> "七"; com.arcana.core.domain.model.Rank.EIGHT -> "八"; com.arcana.core.domain.model.Rank.NINE -> "九";
            com.arcana.core.domain.model.Rank.TEN -> "十"; com.arcana.core.domain.model.Rank.PAGE -> "侍从"; com.arcana.core.domain.model.Rank.KNIGHT -> "骑士";
            com.arcana.core.domain.model.Rank.QUEEN -> "王后"; com.arcana.core.domain.model.Rank.KING -> "国王"
        }

        private fun spreadLayoutName(value: SpreadLayout, chinese: Boolean) = when (value) {
            SpreadLayout.LINEAR -> if (chinese) "线性排列" else "Linear"; SpreadLayout.GRID -> if (chinese) "网格排列" else "Grid";
            SpreadLayout.CELTIC_CROSS -> if (chinese) "凯尔特十字" else "Celtic Cross"; SpreadLayout.HORSESHOE -> if (chinese) "马蹄形" else "Horseshoe";
            SpreadLayout.YEAR_WHEEL -> if (chinese) "年轮" else "Year Wheel"; SpreadLayout.CUSTOM -> if (chinese) "自定义" else "Custom"
        }

        private fun spreadDifficultyName(value: com.arcana.core.domain.model.SpreadDifficulty, chinese: Boolean) = when (value) {
            com.arcana.core.domain.model.SpreadDifficulty.BEGINNER -> if (chinese) "初级" else "Beginner";
            com.arcana.core.domain.model.SpreadDifficulty.INTERMEDIATE -> if (chinese) "中级" else "Intermediate";
            com.arcana.core.domain.model.SpreadDifficulty.ADVANCED -> if (chinese) "高级" else "Advanced"
        }
        /** The question as it goes into a prompt: one line, no quote marks of its own, not too long. */
        fun question(request: InterpretationRequest): String? =
            request.question?.replace(Regex("\\s+"), " ")?.replace('"', '\'')?.trim()?.take(QUESTION_LIMIT)?.takeIf { it.isNotEmpty() }

        /** How the reading should sound, whoever writes it. */
        fun voice(tone: InterpretationTone, chinese: Boolean = false): String =
            (if (chinese) {
                "你负责撰写塔罗解读。请直接面向求牌者，以日常、清晰的语言表达。结合每张牌在牌阵中的位置，说明牌义对求牌者生活的意义。不要解释塔罗是什么；除非提示词明确提供并要求使用图像描述，否则不要描述牌面图像。"
            } else {
                "You write tarot readings. You speak straight to the reader as \"you\", in plain everyday sentences. " +
                    "Each card comes with its meaning: say what it means for the reader's own life, in the place it fell in the spread. " +
                    "Never explain what tarot is. Do not describe the picture on the card unless the prompt explicitly provides and asks you to use its description. "
            }) + tone.systemHint

        fun system(
            tone: InterpretationTone,
            language: String? = null,
            customTemplate: String = "",
            chinese: Boolean = false,
        ): String {
            if (customTemplate.isNotBlank()) {
                val ctx = mapOf(
                    "tone" to PromptValue.Text(tone.name.lowercase(Locale.ROOT).replaceFirstChar(Char::uppercase)),
                    "tone_hint" to PromptValue.Text(voice(tone, chinese)),
                    "language" to PromptValue.Text(language.orEmpty()),
                    "has_language" to PromptValue.Flag(!language.isNullOrBlank()),
                )
                val rendered = PromptTemplateEngine.render(customTemplate, ctx)
                if (rendered is RenderResult.Success) return rendered.text
            }
            return voice(tone, chinese) +
                (if (chinese) " 不要使用列表或标题。" else " Write no lists and no headings.") +
                (if (!language.isNullOrBlank()) {
                    if (chinese) " 请使用 $language 进行解读。" else " Write the reading in $language."
                } else "")
        }

        /** The heading for one card: position first, since that is how a spread is read. */
        fun heading(card: DrawnCard, position: Position?, numbered: Boolean, chinese: Boolean = false): String {
            val place = position?.label?.takeIf { it.isNotBlank() }
                ?: if (chinese) "第 ${card.positionIndex} 张" else "Card ${card.positionIndex}"
            val reversed = if (card.orientation == Orientation.REVERSED) (if (chinese) "（逆位）" else " (reversed)") else ""
            val number = if (numbered) "${card.positionIndex}. " else ""
            return if (chinese) "### $number$place：${card.card.name}$reversed" else "### $number$place: ${card.card.name}$reversed"
        }

        /**
         * Everything the model is told about one card. The keywords are the app's own, from
         * `cards.json`: a small model's memory of what a card means is not to be relied on.
         */
        fun cardBrief(number: Int, total: Int, card: DrawnCard, position: Position?, chinese: Boolean = false): String = buildString {
            val reversed = card.orientation == Orientation.REVERSED
            val label = position?.label?.trim().orEmpty()
            val keywords = if (reversed) card.card.keywordsReversed else card.card.keywordsUpright
            if (chinese) {
                append("第 $number 张（共 $total 张）")
                if (label.isNotEmpty()) {
                    append("位于「$label」")
                    meaning(position)?.let { append("（$it）") }
                }
                append("。\n牌面：${card.card.name}${if (reversed) "，逆位" else ""}。")
                if (keywords.isNotEmpty()) append(" 关键词：${keywords.joinToString("、")}。")
            } else {
                append("Card $number of $total")
                if (label.isNotEmpty()) {
                    append(" fell in the place called \"${label.replace('"', '\'')}\"")
                    meaning(position)?.let { append(" ($it)") }
                }
                append(".\nThe card is ${card.card.name}${if (reversed) ", reversed" else ""}.")
                if (keywords.isNotEmpty()) append(" It means: ${keywords.joinToString(", ")}.")
            }
        }
        private fun recap(card: DrawnCard, position: Position?, chinese: Boolean): String {
            val reversed = card.orientation == Orientation.REVERSED
            val keywords = if (reversed) card.card.keywordsReversed else card.card.keywordsUpright
            val place = position?.label?.trim()?.takeIf { it.isNotEmpty() }?.let { if (chinese) "$it：" else "$it: " }.orEmpty()
            val orientation = if (reversed) { if (chinese) "，逆位" else ", reversed" } else ""
            val keywordText = if (keywords.isNotEmpty()) {
                if (chinese) "（${keywords.joinToString("、")}）" else " (${keywords.joinToString(", ")})"
            } else ""
            return "$place${card.card.name}$orientation$keywordText"
        }
        /** What a position stands for, worded to sit inside a sentence. */
        private fun meaning(position: Position?): String? =
            position?.meaning?.replace(Regex("\\s+"), " ")?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() }?.replaceFirstChar(Char::lowercase)

        // A place in the spread that is about another person ("Them", "What they want") is read
        // about them. Every other place is read about the reader.
        private val someoneElse = Regex("\\b(them|they|their)\\b|对方|他们|她们|(?<!其)他|她", RegexOption.IGNORE_CASE)

        private fun subject(position: Position?): Subject =
            if (position != null && someoneElse.containsMatchIn(position.label + " " + position.meaning)) Subject.SOMEONE_ELSE else Subject.READER

        private fun count(range: IntRange) = if (range.first == range.last) "${range.first}" else "${range.first} or ${range.last}"

        /**
         * A grammar for a short run of ordinary sentences. Each holds no line break, list marker,
         * heading mark or dash, and ends at the first full stop, so the reply cannot run on and
         * cannot turn into a list. The first one opens on its [subject]: left to themselves the
         * smaller models open with a greeting, or talk about the reader instead of to them.
         */
        fun sentences(range: IntRange, subject: Subject, chinese: Boolean = false): String {
            if (chinese) return chineseSentences(range, subject)
            val optional = range.last - range.first
            // "Your" is not allowed to lead into "question", which the smallest models reach for.
            val opener = when (subject) {
                Subject.READER -> "\"You\" [ '\\u2019] | \"Your \" [a-pr-z]"
                Subject.SOMEONE_ELSE -> "\"They\" [ '\\u2019] | \"Their \""
            }
            return buildString {
                append("root ::= first")
                repeat(range.first - 1) { append(" \" \" sentence") }
                if (optional > 0) append(" (\" \" sentence){0,$optional}")
                append("\n")
                append("first ::= ($opener) char{10,$SENTENCE_CHARS} end\n")
                append("sentence ::= [A-Z0-9\"'] char{12,$SENTENCE_CHARS} end\n")
                append("char ::= [^\\n.!?#*<>\\[\\]{}|\\u2013\\u2014]\n")
                append("end ::= [.!?] [\"']?\n")
            }
        }

        private fun chineseSentences(range: IntRange, subject: Subject): String {
            val optional = range.last - range.first
            val opener = when (subject) {
                Subject.READER -> "\"你\" | \"您\""
                Subject.SOMEONE_ELSE -> "\"他\" | \"她\""
            }
            return buildString {
                append("root ::= first")
                repeat(range.first - 1) { append(" (\" \"? sentence)") }
                if (optional > 0) append(" (\" \"? sentence){0,$optional}")
                append("\n")
                append("first ::= ($opener) char{6,$SENTENCE_CHARS} end\n")
                append("sentence ::= [A-Z0-9\"'\\u4e00-\\u9fff] char{6,$SENTENCE_CHARS} end\n")
                append("char ::= [^\\n.!?#*<>\\[\\]{}|\\u2013\\u2014。！？]\n")
                append("end ::= [.!?。！？] [\"'”]?\n")
            }
        }

        private const val SENTENCE_CHARS = 300
    }
}

package com.arcana.core.domain.prompt

enum class PromptTemplateGroup {
    CLAUDE,
    LOCAL,
    EXPORT,
}

enum class PromptTemplateId(
    val storageKey: String,
    val group: PromptTemplateGroup,
) {
    CLAUDE_SYSTEM("prompt_tpl_claude_system", PromptTemplateGroup.CLAUDE),
    CLAUDE_USER("prompt_tpl_claude_user", PromptTemplateGroup.CLAUDE),
    LOCAL_SYSTEM("prompt_tpl_local_system", PromptTemplateGroup.LOCAL),
    LOCAL_CARD("prompt_tpl_local_card", PromptTemplateGroup.LOCAL),
    LOCAL_SUMMARY("prompt_tpl_local_summary", PromptTemplateGroup.LOCAL),
    EXPORT_PROMPT("prompt_tpl_export_prompt", PromptTemplateGroup.EXPORT),
}

/**
 * Optional per-slot template overrides stored in DataStore.
 * Blank string always means "not overridden" and falls back directly to the
 * original prompt builder logic.
 */
data class PromptTemplates(
    val claudeSystem: String = "",
    val claudeUser: String = "",
    val localSystem: String = "",
    val localCard: String = "",
    val localSummary: String = "",
    val exportPrompt: String = "",
) {
    fun get(id: PromptTemplateId): String = when (id) {
        PromptTemplateId.CLAUDE_SYSTEM -> claudeSystem
        PromptTemplateId.CLAUDE_USER -> claudeUser
        PromptTemplateId.LOCAL_SYSTEM -> localSystem
        PromptTemplateId.LOCAL_CARD -> localCard
        PromptTemplateId.LOCAL_SUMMARY -> localSummary
        PromptTemplateId.EXPORT_PROMPT -> exportPrompt
    }

    fun with(id: PromptTemplateId, value: String): PromptTemplates = when (id) {
        PromptTemplateId.CLAUDE_SYSTEM -> copy(claudeSystem = value)
        PromptTemplateId.CLAUDE_USER -> copy(claudeUser = value)
        PromptTemplateId.LOCAL_SYSTEM -> copy(localSystem = value)
        PromptTemplateId.LOCAL_CARD -> copy(localCard = value)
        PromptTemplateId.LOCAL_SUMMARY -> copy(localSummary = value)
        PromptTemplateId.EXPORT_PROMPT -> copy(exportPrompt = value)
    }

    fun isCustomized(id: PromptTemplateId): Boolean = get(id).isNotBlank()
}

sealed interface PromptValue {
    data class Text(val value: String) : PromptValue
    data class Flag(val value: Boolean) : PromptValue
    data class Number(val value: Int) : PromptValue
    data class Items(val items: List<Map<String, PromptValue>>) : PromptValue

    fun asText(): String = when (this) {
        is Text -> value
        is Flag -> value.toString()
        is Number -> value.toString()
        is Items -> ""
    }

    fun asBool(): Boolean = when (this) {
        is Flag -> value
        is Text -> value.isNotBlank()
        is Number -> value != 0
        is Items -> items.isNotEmpty()
    }
}

sealed interface RenderResult {
    data class Success(val text: String) : RenderResult
    data object Fallback : RenderResult
}

data class TemplateValidationResult(
    val isValid: Boolean,
    val error: String? = null,
)

/**
 * Lightweight tokenizer + AST template engine supporting:
 * - {{variable}}
 * - {{#if condition}}...{{else}}...{{/if}}
 * - {{#each list}}...{{/each}}
 *
 * Unknown/null variables render as empty string. Unknown conditions evaluate to false.
 * Empty lists render nothing. Parse errors or blank rendered outputs trigger [RenderResult.Fallback].
 */
object PromptTemplateEngine {

    private sealed interface Token {
        data class Text(val value: String) : Token
        data class Var(val name: String) : Token
        data class IfOpen(val name: String) : Token
        data object Else : Token
        data object IfClose : Token
        data class EachOpen(val name: String) : Token
        data object EachClose : Token
    }

    private sealed interface Node {
        data class Text(val value: String) : Node
        data class Var(val name: String) : Node
        data class If(
            val condition: String,
            val thenNodes: List<Node>,
            val elseNodes: List<Node>,
        ) : Node
        data class Each(
            val listName: String,
            val body: List<Node>,
        ) : Node
    }

    private class ParseException(message: String) : RuntimeException(message)

    fun validate(
        template: String,
        allowedVariables: Set<String>? = null,
        allowedLists: Set<String>? = null,
        allowedItemVariables: Map<String, Set<String>> = emptyMap(),
    ): TemplateValidationResult {
        if (template.isBlank()) return TemplateValidationResult(isValid = true)
        return try {
            val tokens = tokenize(template)
            val ast = parse(tokens)
            if (allowedVariables != null || allowedLists != null) {
                validateNodes(
                    nodes = ast,
                    allowedVariables = allowedVariables ?: emptySet(),
                    allowedLists = allowedLists ?: emptySet(),
                    allowedItemVariables = allowedItemVariables,
                    activeItemVars = emptySet(),
                )
            }
            TemplateValidationResult(isValid = true)
        } catch (e: ParseException) {
            TemplateValidationResult(isValid = false, error = e.message ?: "Invalid template syntax")
        }
    }

    fun render(
        template: String,
        context: Map<String, PromptValue>,
    ): RenderResult {
        if (template.isBlank()) return RenderResult.Fallback
        return try {
            val tokens = tokenize(template)
            val ast = parse(tokens)
            val out = StringBuilder()
            evalNodes(ast, context, out)
            val result = out.toString().trim()
            if (result.isEmpty()) RenderResult.Fallback else RenderResult.Success(result)
        } catch (_: Exception) {
            RenderResult.Fallback
        }
    }

    private fun tokenize(input: String): List<Token> {
        val tokens = mutableListOf<Token>()
        var idx = 0
        val len = input.length
        while (idx < len) {
            val open = input.indexOf("{{", idx)
            if (open == -1) {
                tokens += Token.Text(input.substring(idx))
                break
            }
            if (open > idx) {
                tokens += Token.Text(input.substring(idx, open))
            }
            val close = input.indexOf("}}", open + 2)
            if (close == -1) {
                throw ParseException("Unclosed tag '{{'")
            }
            val raw = input.substring(open + 2, close).trim()
            if (raw.isEmpty()) {
                throw ParseException("Empty tag '{{}}'")
            }
            tokens += when {
                raw.startsWith("#if ") -> {
                    val name = raw.removePrefix("#if ").trim()
                    if (!isValidIdentifier(name)) throw ParseException("Invalid #if variable '$name'")
                    Token.IfOpen(name)
                }
                raw == "else" -> Token.Else
                raw == "/if" -> Token.IfClose
                raw.startsWith("#each ") -> {
                    val name = raw.removePrefix("#each ").trim()
                    if (!isValidIdentifier(name)) throw ParseException("Invalid #each list '$name'")
                    Token.EachOpen(name)
                }
                raw == "/each" -> Token.EachClose
                isValidIdentifier(raw) -> Token.Var(raw)
                else -> throw ParseException("Unsupported tag '{{$raw}}'")
            }
            idx = close + 2
        }
        return tokens
    }

    private fun isValidIdentifier(name: String): Boolean {
        if (name.isEmpty()) return false
        return name.all { it.isLetterOrDigit() || it == '_' || it == '.' }
    }

    private class Cursor(val tokens: List<Token>, var index: Int = 0) {
        fun hasNext(): Boolean = index < tokens.size
        fun peek(): Token = tokens[index]
        fun next(): Token = tokens[index++]
    }

    private fun parse(tokens: List<Token>): List<Node> {
        val cursor = Cursor(tokens)
        val nodes = parseBlock(cursor, stopOnElse = false, expectedClose = null)
        if (cursor.hasNext()) {
            throw ParseException("Unexpected tag: ${cursor.peek()}")
        }
        return nodes
    }

    private fun parseBlock(
        cursor: Cursor,
        stopOnElse: Boolean,
        expectedClose: String?,
    ): List<Node> {
        val out = mutableListOf<Node>()
        while (cursor.hasNext()) {
            when (val token = cursor.peek()) {
                is Token.Text -> {
                    cursor.next()
                    out += Node.Text(token.value)
                }
                is Token.Var -> {
                    cursor.next()
                    out += Node.Var(token.name)
                }
                is Token.IfOpen -> {
                    cursor.next()
                    val thenBranch = parseBlock(cursor, stopOnElse = true, expectedClose = "/if")
                    val elseBranch = if (cursor.hasNext() && cursor.peek() is Token.Else) {
                        cursor.next()
                        parseBlock(cursor, stopOnElse = false, expectedClose = "/if")
                    } else {
                        emptyList()
                    }
                    if (!cursor.hasNext() || cursor.peek() !is Token.IfClose) {
                        throw ParseException("Unclosed {{#if ${token.name}}}")
                    }
                    cursor.next()
                    out += Node.If(token.name, thenBranch, elseBranch)
                }
                is Token.EachOpen -> {
                    cursor.next()
                    val body = parseBlock(cursor, stopOnElse = false, expectedClose = "/each")
                    if (!cursor.hasNext() || cursor.peek() !is Token.EachClose) {
                        throw ParseException("Unclosed {{#each ${token.name}}}")
                    }
                    cursor.next()
                    out += Node.Each(token.name, body)
                }
                is Token.Else -> {
                    if (stopOnElse) return out
                    throw ParseException("Unexpected {{else}}")
                }
                is Token.IfClose -> {
                    if (expectedClose == "/if") return out
                    throw ParseException("Unexpected {{/if}}")
                }
                is Token.EachClose -> {
                    if (expectedClose == "/each") return out
                    throw ParseException("Unexpected {{/each}}")
                }
            }
        }
        if (expectedClose != null) {
            throw ParseException("Missing {{$expectedClose}}")
        }
        return out
    }

    private fun validateNodes(
        nodes: List<Node>,
        allowedVariables: Set<String>,
        allowedLists: Set<String>,
        allowedItemVariables: Map<String, Set<String>>,
        activeItemVars: Set<String>,
    ) {
        val visibleVars = allowedVariables + activeItemVars
        for (node in nodes) {
            when (node) {
                is Node.Text -> Unit
                is Node.Var -> {
                    if (node.name !in visibleVars) {
                        throw ParseException("Unknown variable '{{${node.name}}}'")
                    }
                }
                is Node.If -> {
                    if (node.condition !in visibleVars) {
                        throw ParseException("Unknown condition '{{#if ${node.condition}}}'")
                    }
                    validateNodes(node.thenNodes, allowedVariables, allowedLists, allowedItemVariables, activeItemVars)
                    validateNodes(node.elseNodes, allowedVariables, allowedLists, allowedItemVariables, activeItemVars)
                }
                is Node.Each -> {
                    if (node.listName !in allowedLists) {
                        throw ParseException("Unsupported loop '{{#each ${node.listName}}}'")
                    }
                    val itemVars = allowedItemVariables[node.listName] ?: emptySet()
                    validateNodes(node.body, emptySet(), emptySet(), emptyMap(), itemVars)
                }
            }
        }
    }

    private fun evalNodes(
        nodes: List<Node>,
        context: Map<String, PromptValue>,
        out: StringBuilder,
    ) {
        for (node in nodes) {
            when (node) {
                is Node.Text -> out.append(node.value)
                is Node.Var -> {
                    val value = context[node.name]
                    if (value != null) out.append(value.asText())
                }
                is Node.If -> {
                    val cond = context[node.condition]?.asBool() ?: false
                    evalNodes(if (cond) node.thenNodes else node.elseNodes, context, out)
                }
                is Node.Each -> {
                    val items = (context[node.listName] as? PromptValue.Items)?.items.orEmpty()
                    for (item in items) {
                        // Inside {{#each}}, resolve strictly from the current item map.
                        evalNodes(node.body, item, out)
                    }
                }
            }
        }
    }
}

data class PromptVariableSpec(
    val insertText: String,
    val labelZh: String,
    val labelEn: String,
)

object PromptTemplateCatalog {

    private val cardItemVars = setOf(
        "number",
        "card_name",
        "orientation",
        "position_label",
        "position_meaning",
        "keywords",
        "heading",
        "card_brief",
    )

    private val positionItemVars = setOf(
        "index",
        "position_label",
        "position_meaning",
    )

    // Export cards are built by ReadingPrompt and intentionally expose only these fields.
    private val exportCardItemVars = setOf(
        "number",
        "card_name",
        "orientation",
        "position_label",
        "position_meaning",
        "keywords",
    )

    fun variablesFor(id: PromptTemplateId): List<PromptVariableSpec> = when (id) {
        PromptTemplateId.CLAUDE_SYSTEM -> listOf(
            PromptVariableSpec("{{tone}}", "风格名称", "Tone"),
            PromptVariableSpec("{{tone_hint}}", "风格指导", "Tone hint"),
            PromptVariableSpec("{{language}}", "语言", "Language"),
            PromptVariableSpec("{{summary_heading}}", "总结标题", "Summary heading"),
        )
        PromptTemplateId.CLAUDE_USER -> listOf(
            PromptVariableSpec("{{question}}", "问题", "Question"),
            PromptVariableSpec("{{#if has_question}}...{{else}}...{{/if}}", "问题条件", "If question"),
            PromptVariableSpec("{{spread_name}}", "牌阵名称", "Spread"),
            PromptVariableSpec("{{card_count}}", "牌数", "Card count"),
            PromptVariableSpec("{{cards_text}}", "完整牌面文本", "Cards text"),
            PromptVariableSpec(
                """{{#each cards}}
{{card_brief}}
Heading to use: {{heading}}

{{/each}}""",
                "遍历牌面",
                "Each card",
            ),
        )
        PromptTemplateId.LOCAL_SYSTEM -> listOf(
            PromptVariableSpec("{{tone}}", "风格名称", "Tone"),
            PromptVariableSpec("{{tone_hint}}", "风格指导", "Tone hint"),
            PromptVariableSpec("{{language}}", "语言", "Language"),
            PromptVariableSpec("{{#if has_language}}...{{/if}}", "语言存在时", "If language is set"),
        )
        PromptTemplateId.LOCAL_CARD -> listOf(
            PromptVariableSpec("{{number}}", "序号", "Number"),
            PromptVariableSpec("{{total}}", "总牌数", "Total"),
            PromptVariableSpec("{{card_name}}", "牌名", "Card"),
            PromptVariableSpec("{{orientation}}", "正逆位", "Orientation"),
            PromptVariableSpec("{{position_label}}", "位置名称", "Position"),
            PromptVariableSpec("{{position_meaning}}", "位置释义", "Meaning"),
            PromptVariableSpec("{{keywords}}", "关键词", "Keywords"),
            PromptVariableSpec("{{card_brief}}", "单牌描述", "Card brief"),
            PromptVariableSpec("{{sentence_count}}", "句数", "Sentences"),
            PromptVariableSpec("{{question}}", "问题", "Question"),
            PromptVariableSpec("{{#if has_question}}...{{else}}...{{/if}}", "问题条件", "If question"),
        )
        PromptTemplateId.LOCAL_SUMMARY -> listOf(
            PromptVariableSpec("{{total}}", "总牌数", "Total"),
            PromptVariableSpec("{{spread_name}}", "牌阵名称", "Spread"),
            PromptVariableSpec("{{question}}", "问题", "Question"),
            PromptVariableSpec("{{#if has_question}}...{{else}}...{{/if}}", "问题条件", "If question"),
        )
        PromptTemplateId.EXPORT_PROMPT -> listOf(
            PromptVariableSpec("{{spread_name}}", "牌阵名称", "Spread"),
            PromptVariableSpec("{{positions_text}}", "位置列表", "Positions text"),
            PromptVariableSpec("{{question}}", "问题", "Question"),
            PromptVariableSpec("{{#if has_question}}...{{/if}}", "问题条件", "If question"),
            PromptVariableSpec("{{tone}}", "风格", "Tone"),
            PromptVariableSpec("{{language}}", "语言", "Language"),
            PromptVariableSpec("{{cards_text}}", "完整牌面", "Cards text"),
            PromptVariableSpec(
                """{{#each cards}}
{{number}}. {{position_label}}: {{card_name}} ({{orientation}})
Keywords: {{keywords}}
{{/each}}""",
                "遍历牌面",
                "Each card",
            ),
            PromptVariableSpec(
                """{{#each positions}}
{{index}}. {{position_label}}: {{position_meaning}}
{{/each}}""",
                "遍历位置",
                "Each position",
            ),
        )
    }

    fun allowedVariablesFor(id: PromptTemplateId): Set<String> = when (id) {
        PromptTemplateId.CLAUDE_SYSTEM -> setOf("tone", "tone_hint", "language", "summary_heading")
        PromptTemplateId.CLAUDE_USER -> setOf("question", "has_question", "spread_name", "card_count", "cards_text")
        PromptTemplateId.LOCAL_SYSTEM -> setOf("tone", "tone_hint", "language", "has_language")
        PromptTemplateId.LOCAL_CARD -> setOf(
            "number", "total", "card_name", "orientation", "position_label",
            "position_meaning", "keywords", "card_brief", "sentence_count",
            "question", "has_question",
        )
        PromptTemplateId.LOCAL_SUMMARY -> setOf("total", "spread_name", "question", "has_question")
        PromptTemplateId.EXPORT_PROMPT -> setOf(
            "spread_name", "positions_text", "question", "has_question", "tone", "language", "cards_text",
        )
    }

    fun allowedListsFor(id: PromptTemplateId): Set<String> = when (id) {
        PromptTemplateId.CLAUDE_USER -> setOf("cards")
        PromptTemplateId.EXPORT_PROMPT -> setOf("cards", "positions")
        else -> emptySet()
    }

    fun allowedItemVariablesFor(id: PromptTemplateId): Map<String, Set<String>> = when (id) {
        PromptTemplateId.CLAUDE_USER -> mapOf("cards" to cardItemVars)
        PromptTemplateId.EXPORT_PROMPT -> mapOf("cards" to exportCardItemVars, "positions" to positionItemVars)
        else -> emptyMap()
    }

    /**
     * Editable starting text matching the original app's prompt structure.
     * Used ONLY when the user loads the default into the editor; runtime keeps calling
     * the original builders directly when DataStore is blank.
     */
    fun defaultEditableTemplate(id: PromptTemplateId): String = when (id) {
        PromptTemplateId.CLAUDE_SYSTEM -> """
            {{tone_hint}}

            Format the reading in Markdown, exactly like this:

            One section per card, in the order given, each under the heading shown for it and 2 or 3 sentences long. Tie the card's meaning to its place in the spread.

            Then a last section headed "{{summary_heading}}": 2 to 4 sentences on what the cards add up to. If a question was asked, answer it plainly here.

            Cover every card. Do not add cards that were not drawn. No preamble and no sign-off.

            Answer in {{language}}.
        """.trimIndent()

        PromptTemplateId.CLAUDE_USER -> """
            {{#if has_question}}The reader asks: "{{question}}"{{else}}The reader has no particular question. They want to know where things stand right now.{{/if}}
            Spread: {{spread_name}}.

            {{#each cards}}{{card_brief}}
            Heading to use: {{heading}}

            {{/each}}
        """.trimIndent()

        PromptTemplateId.LOCAL_SYSTEM -> """
            {{tone_hint}} Write no lists and no headings.{{#if has_language}} Write the reading in {{language}}.{{/if}}
        """.trimIndent()

        PromptTemplateId.LOCAL_CARD -> """
            {{card_brief}}

            Write {{sentence_count}} sentences to the reader about what this card says {{#if has_question}}about their question.{{else}}about their life right now.{{/if}}
        """.trimIndent()

        PromptTemplateId.LOCAL_SUMMARY -> """
            That was the last card. Write 2 to 4 sentences to the reader that tie all {{total}} cards together {{#if has_question}}and answer their question plainly.{{else}}and say what to carry forward.{{/if}}
        """.trimIndent()

        PromptTemplateId.EXPORT_PROMPT -> """
            You are an experienced tarot reader. Write a reading for the cards below.

            Spread: {{spread_name}}
            {{positions_text}}

            {{#if has_question}}Question: {{question}}
            {{/if}}Tone: {{tone}}
            Answer in {{language}}.

            Drawn cards:
            {{cards_text}}

            Write one section per card (2-3 sentences), then a short summary. Do not add cards that were not drawn.
        """.trimIndent()
    }

    fun sampleContext(chinese: Boolean): Map<String, PromptValue> {
        val sampleCards = listOf(
            mapOf(
                "number" to PromptValue.Number(1),
                "card_name" to PromptValue.Text(if (chinese) "愚者" else "The Fool"),
                "orientation" to PromptValue.Text(if (chinese) "正位" else "upright"),
                "position_label" to PromptValue.Text(if (chinese) "现状" else "Present"),
                "position_meaning" to PromptValue.Text(if (chinese) "你此刻所处的位置" else "where you stand right now"),
                "keywords" to PromptValue.Text(if (chinese) "开始, 信任, 自由" else "beginnings, trust, freedom"),
                "heading" to PromptValue.Text(if (chinese) "### 1. 现状：愚者" else "### 1. Present: The Fool"),
                "card_brief" to PromptValue.Text(
                    if (chinese) "第 1 张（共 2 张），位置「现状」（你此刻所处的位置）。牌面：愚者。关键词：开始, 信任, 自由。"
                    else "Card 1 of 2 fell in the place called \"Present\" (where you stand right now).\nThe card is The Fool. It means: beginnings, trust, freedom.",
                ),
            ),
            mapOf(
                "number" to PromptValue.Number(2),
                "card_name" to PromptValue.Text(if (chinese) "太阳" else "The Sun"),
                "orientation" to PromptValue.Text(if (chinese) "逆位" else "reversed"),
                "position_label" to PromptValue.Text(if (chinese) "建议" else "Advice"),
                "position_meaning" to PromptValue.Text(if (chinese) "下一步值得关注的方向" else "what to carry forward"),
                "keywords" to PromptValue.Text(if (chinese) "迟疑, 过度期待, 暂停" else "delay, dimmed joy, pause"),
                "heading" to PromptValue.Text(if (chinese) "### 2. 建议：太阳（逆位）" else "### 2. Advice: The Sun (reversed)"),
                "card_brief" to PromptValue.Text(
                    if (chinese) "第 2 张（共 2 张），位置「建议」（下一步值得关注的方向）。牌面：太阳，逆位。关键词：迟疑, 过度期待, 暂停。"
                    else "Card 2 of 2 fell in the place called \"Advice\" (what to carry forward).\nThe card is The Sun, reversed. It means: delay, dimmed joy, pause.",
                ),
            ),
        )
        val samplePositions = listOf(
            mapOf(
                "index" to PromptValue.Number(1),
                "position_label" to PromptValue.Text(if (chinese) "现状" else "Present"),
                "position_meaning" to PromptValue.Text(if (chinese) "你此刻所处的位置" else "where you stand right now"),
            ),
            mapOf(
                "index" to PromptValue.Number(2),
                "position_label" to PromptValue.Text(if (chinese) "建议" else "Advice"),
                "position_meaning" to PromptValue.Text(if (chinese) "下一步值得关注的方向" else "what to carry forward"),
            ),
        )
        val cardsText = sampleCards.joinToString("\n") { it["card_brief"]!!.asText() }
        val positionsText = samplePositions.joinToString("\n") {
            "${it["index"]!!.asText()}. ${it["position_label"]!!.asText()}: ${it["position_meaning"]!!.asText()}"
        }
        return mapOf(
            "tone" to PromptValue.Text(if (chinese) "平实" else "Grounded"),
            "tone_hint" to PromptValue.Text(
                "You write tarot readings. You speak straight to the reader as \"you\", in plain everyday sentences. Be grounded, honest and plainspoken. No mysticism for its own sake.",
            ),
            "language" to PromptValue.Text(if (chinese) "Simplified Chinese" else "English"),
            "has_language" to PromptValue.Flag(true),
            "summary_heading" to PromptValue.Text(if (chinese) "## 总结" else "## Summary"),
            "question" to PromptValue.Text(if (chinese) "我接下来三个月的工作方向怎么样？" else "How should I approach my work over the next three months?"),
            "has_question" to PromptValue.Flag(true),
            "spread_name" to PromptValue.Text(if (chinese) "两张牌指引" else "Two-Card Guidance"),
            "card_count" to PromptValue.Number(2),
            "total" to PromptValue.Number(2),
            "number" to PromptValue.Number(1),
            "card_name" to PromptValue.Text(if (chinese) "愚者" else "The Fool"),
            "orientation" to PromptValue.Text(if (chinese) "正位" else "upright"),
            "position_label" to PromptValue.Text(if (chinese) "现状" else "Present"),
            "position_meaning" to PromptValue.Text(if (chinese) "你此刻所处的位置" else "where you stand right now"),
            "keywords" to PromptValue.Text(if (chinese) "开始, 信任, 自由" else "beginnings, trust, freedom"),
            "heading" to PromptValue.Text(if (chinese) "### 1. 现状：愚者" else "### 1. Present: The Fool"),
            "card_brief" to sampleCards.first()["card_brief"]!!,
            "sentence_count" to PromptValue.Text("2 or 3"),
            "cards" to PromptValue.Items(sampleCards),
            "cards_text" to PromptValue.Text(cardsText),
            "positions" to PromptValue.Items(samplePositions),
            "positions_text" to PromptValue.Text(positionsText),
        )
    }

    /**
     * Preview context keeps the preformatted card text (`cards_text`) separate from
     * the structured card list (`cards`), so both forms can be used in one template.
     */
    fun validateTemplate(id: PromptTemplateId, template: String): TemplateValidationResult =
        PromptTemplateEngine.validate(
            template = template,
            allowedVariables = allowedVariablesFor(id),
            allowedLists = allowedListsFor(id),
            allowedItemVariables = allowedItemVariablesFor(id),
        )
}

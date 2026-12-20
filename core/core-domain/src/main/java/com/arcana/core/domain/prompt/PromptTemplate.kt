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
        "upright_meaning", "reversed_meaning", "card_description", "element", "astrology",
        "numerology", "arcana_type", "arcana_number", "suit", "rank",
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
        "upright_meaning", "reversed_meaning", "card_description", "element", "astrology",
        "numerology", "arcana_type", "arcana_number", "suit", "rank",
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
            PromptVariableSpec("{{spread_description}}", "牌阵描述", "Spread description"),
            PromptVariableSpec("{{spread_layout}}", "牌阵布局", "Spread layout"),
            PromptVariableSpec("{{spread_difficulty}}", "牌阵难度", "Spread difficulty"),
            PromptVariableSpec("{{spread_card_count}}", "牌阵牌数", "Spread card count"),
            PromptVariableSpec("{{card_count}}", "牌数", "Card count"),
            PromptVariableSpec("{{cards_text}}", "完整牌面文本", "Cards text"),
            PromptVariableSpec(
                """{{#each cards}}
{{card_brief}}
Heading to use: {{heading}}
Upright meaning: {{upright_meaning}}
Reversed meaning: {{reversed_meaning}}
Description: {{card_description}}
Element: {{element}}
Astrology: {{astrology}}
Numerology: {{numerology}}
Arcana type: {{arcana_type}}
Arcana number: {{arcana_number}}
Suit: {{suit}}
Rank: {{rank}}

{{/each}}""",
                "遍历牌面",
                "Each card",
            ),
            PromptVariableSpec("{{#each cards}}{{upright_meaning}}{{/each}}", "正位牌义（逐张）", "Upright meaning (each card)"),
            PromptVariableSpec("{{#each cards}}{{reversed_meaning}}{{/each}}", "逆位牌义（逐张）", "Reversed meaning (each card)"),
            PromptVariableSpec("{{#each cards}}{{card_description}}{{/each}}", "图像描述（逐张）", "Card description (each card)"),
            PromptVariableSpec("{{#each cards}}{{element}}{{/each}}", "对应元素（逐张）", "Element (each card)"),
            PromptVariableSpec("{{#each cards}}{{astrology}}{{/each}}", "占星（逐张）", "Astrology (each card)"),
            PromptVariableSpec("{{#each cards}}{{numerology}}{{/each}}", "数字象征（逐张）", "Numerology (each card)"),
            PromptVariableSpec("{{#each cards}}{{arcana_type}}{{/each}}", "牌组类型（逐张）", "Arcana type (each card)"),
            PromptVariableSpec("{{#each cards}}{{arcana_number}}{{/each}}", "牌组数字（逐张）", "Arcana number (each card)"),
            PromptVariableSpec("{{#each cards}}{{suit}}{{/each}}", "花色（逐张）", "Suit (each card)"),
            PromptVariableSpec("{{#each cards}}{{rank}}{{/each}}", "牌阶（逐张）", "Rank (each card)"),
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
            PromptVariableSpec("{{upright_meaning}}", "正位牌义", "Upright meaning"),
            PromptVariableSpec("{{reversed_meaning}}", "逆位牌义", "Reversed meaning"),
            PromptVariableSpec("{{card_description}}", "图像描述", "Card description"),
            PromptVariableSpec("{{element}}", "对应元素", "Element"),
            PromptVariableSpec("{{astrology}}", "占星", "Astrology"),
            PromptVariableSpec("{{numerology}}", "数字象征", "Numerology"),
            PromptVariableSpec("{{arcana_type}}", "牌组类型", "Arcana type"),
            PromptVariableSpec("{{arcana_number}}", "牌组数字", "Arcana number"),
            PromptVariableSpec("{{suit}}", "花色", "Suit"),
            PromptVariableSpec("{{rank}}", "牌阶", "Rank"),
            PromptVariableSpec("{{spread_description}}", "牌阵描述", "Spread description"),
            PromptVariableSpec("{{spread_layout}}", "牌阵布局", "Spread layout"),
            PromptVariableSpec("{{spread_difficulty}}", "牌阵难度", "Spread difficulty"),
            PromptVariableSpec("{{spread_card_count}}", "牌阵牌数", "Spread card count"),
            PromptVariableSpec("{{sentence_count}}", "句数", "Sentences"),
            PromptVariableSpec("{{question}}", "问题", "Question"),
            PromptVariableSpec("{{#if has_question}}...{{else}}...{{/if}}", "问题条件", "If question"),
        )
        PromptTemplateId.LOCAL_SUMMARY -> listOf(
            PromptVariableSpec("{{total}}", "总牌数", "Total"),
            PromptVariableSpec("{{spread_name}}", "牌阵名称", "Spread"),
            PromptVariableSpec("{{spread_description}}", "牌阵描述", "Spread description"),
            PromptVariableSpec("{{spread_layout}}", "牌阵布局", "Spread layout"),
            PromptVariableSpec("{{spread_difficulty}}", "牌阵难度", "Spread difficulty"),
            PromptVariableSpec("{{spread_card_count}}", "牌阵牌数", "Spread card count"),
            PromptVariableSpec("{{question}}", "问题", "Question"),
            PromptVariableSpec("{{#if has_question}}...{{else}}...{{/if}}", "问题条件", "If question"),
        )
        PromptTemplateId.EXPORT_PROMPT -> listOf(
            PromptVariableSpec("{{spread_name}}", "牌阵名称", "Spread"),
            PromptVariableSpec("{{spread_description}}", "牌阵描述", "Spread description"),
            PromptVariableSpec("{{spread_layout}}", "牌阵布局", "Spread layout"),
            PromptVariableSpec("{{spread_difficulty}}", "牌阵难度", "Spread difficulty"),
            PromptVariableSpec("{{spread_card_count}}", "牌阵牌数", "Spread card count"),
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
Upright meaning: {{upright_meaning}}
Reversed meaning: {{reversed_meaning}}
Description: {{card_description}}
Element: {{element}}
Astrology: {{astrology}}
Numerology: {{numerology}}
Arcana type: {{arcana_type}}
Arcana number: {{arcana_number}}
Suit: {{suit}}
Rank: {{rank}}
{{/each}}""",
                "遍历牌面",
                "Each card",
            ),
            PromptVariableSpec("{{#each cards}}{{upright_meaning}}{{/each}}", "正位牌义（逐张）", "Upright meaning (each card)"),
            PromptVariableSpec("{{#each cards}}{{reversed_meaning}}{{/each}}", "逆位牌义（逐张）", "Reversed meaning (each card)"),
            PromptVariableSpec("{{#each cards}}{{card_description}}{{/each}}", "图像描述（逐张）", "Card description (each card)"),
            PromptVariableSpec("{{#each cards}}{{element}}{{/each}}", "对应元素（逐张）", "Element (each card)"),
            PromptVariableSpec("{{#each cards}}{{astrology}}{{/each}}", "占星（逐张）", "Astrology (each card)"),
            PromptVariableSpec("{{#each cards}}{{numerology}}{{/each}}", "数字象征（逐张）", "Numerology (each card)"),
            PromptVariableSpec("{{#each cards}}{{arcana_type}}{{/each}}", "牌组类型（逐张）", "Arcana type (each card)"),
            PromptVariableSpec("{{#each cards}}{{arcana_number}}{{/each}}", "牌组数字（逐张）", "Arcana number (each card)"),
            PromptVariableSpec("{{#each cards}}{{suit}}{{/each}}", "花色（逐张）", "Suit (each card)"),
            PromptVariableSpec("{{#each cards}}{{rank}}{{/each}}", "牌阶（逐张）", "Rank (each card)"),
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
        PromptTemplateId.CLAUDE_USER -> setOf("question", "has_question", "spread_name", "spread_description", "spread_layout", "spread_difficulty", "spread_card_count", "card_count", "cards_text")
        PromptTemplateId.LOCAL_SYSTEM -> setOf("tone", "tone_hint", "language", "has_language")
        PromptTemplateId.LOCAL_CARD -> setOf(
            "number", "total", "card_name", "orientation", "position_label",
            "position_meaning", "keywords", "card_brief", "upright_meaning", "reversed_meaning",
            "card_description", "element", "astrology", "numerology", "arcana_type", "arcana_number",
            "suit", "rank", "spread_description", "spread_layout", "spread_difficulty",
            "spread_card_count", "sentence_count",
            "question", "has_question",
        )
        PromptTemplateId.LOCAL_SUMMARY -> setOf("total", "spread_name", "spread_description", "spread_layout", "spread_difficulty", "spread_card_count", "question", "has_question")
        PromptTemplateId.EXPORT_PROMPT -> setOf(
            "spread_name", "spread_description", "spread_layout", "spread_difficulty", "spread_card_count",
            "positions_text", "question", "has_question", "tone", "language", "cards_text",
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
    fun defaultEditableTemplate(id: PromptTemplateId, chinese: Boolean = false): String = if (chinese) when (id) {
        PromptTemplateId.CLAUDE_SYSTEM -> """
            {{tone_hint}}

            请严格按照以下 Markdown 格式解读：

            按给定顺序为每张牌写一个小节，使用对应标题，每张牌写 2 至 3 句话，并结合它在牌阵中的位置解释牌义。

            最后以“{{summary_heading}}”为标题写 2 至 4 句话，总结所有牌共同表达的内容。如果求牌者提出了问题，请在此直接回答。

            覆盖所有抽出的牌，不得添加未抽出的牌。不要写开场白或结束语。

            使用 {{language}} 作答。
        """.trimIndent()
        PromptTemplateId.CLAUDE_USER -> """
            {{#if has_question}}求牌者的问题：“{{question}}”{{else}}求牌者没有提出具体问题，只想了解目前的情况。{{/if}}
            牌阵：{{spread_name}}
            牌阵描述：{{spread_description}}
            牌阵布局：{{spread_layout}}
            牌阵难度：{{spread_difficulty}}
            牌阵牌数：{{spread_card_count}}

            {{#each cards}}{{card_brief}}
            使用此标题：{{heading}}
            正位牌义：{{upright_meaning}}
            逆位牌义：{{reversed_meaning}}
            图像描述：{{card_description}}
            对应元素：{{element}}
            占星：{{astrology}}
            数字象征：{{numerology}}
            牌组类型：{{arcana_type}}
            牌组数字：{{arcana_number}}
            花色：{{suit}}
            牌阶：{{rank}}

            {{/each}}
        """.trimIndent()
        PromptTemplateId.LOCAL_SYSTEM -> """
            {{tone_hint}} 不要使用列表或标题。{{#if has_language}}请使用 {{language}} 进行解读。{{/if}}
        """.trimIndent()
        PromptTemplateId.LOCAL_CARD -> """
            {{card_brief}}

            正位牌义：{{upright_meaning}}
            逆位牌义：{{reversed_meaning}}
            图像描述：{{card_description}}
            对应元素：{{element}}
            占星：{{astrology}}
            数字象征：{{numerology}}
            牌组类型：{{arcana_type}}
            牌组数字：{{arcana_number}}
            花色：{{suit}}
            牌阶：{{rank}}
            牌阵描述：{{spread_description}}
            牌阵布局：{{spread_layout}}
            牌阵难度：{{spread_difficulty}}
            牌阵牌数：{{spread_card_count}}

            请面向求牌者写 {{sentence_count}} 句话，说明这张牌对{{#if has_question}}其问题{{else}}其当下生活{{/if}}的启示。
        """.trimIndent()
        PromptTemplateId.LOCAL_SUMMARY -> """
            这是最后一张牌。请用 2 至 4 句话将全部 {{total}} 张牌联系起来，{{#if has_question}}并直接回答求牌者的问题。{{else}}并说明值得带入接下来生活的启示。{{/if}}
            牌阵：{{spread_name}}
            牌阵描述：{{spread_description}}
            牌阵布局：{{spread_layout}}
            牌阵难度：{{spread_difficulty}}
            牌阵牌数：{{spread_card_count}}
        """.trimIndent()
        PromptTemplateId.EXPORT_PROMPT -> """
            你是一位经验丰富的塔罗解读者。请解读以下抽出的牌。

            牌阵：{{spread_name}}
            牌阵描述：{{spread_description}}
            牌阵布局：{{spread_layout}}
            牌阵难度：{{spread_difficulty}}
            牌阵牌数：{{spread_card_count}}
            {{positions_text}}

            {{#if has_question}}问题：{{question}}
            {{/if}}风格：{{tone}}
            使用 {{language}} 作答。

            抽出的牌：
            {{cards_text}}

            牌面补充信息：
            {{#each cards}}
            {{number}}. {{position_label}}：{{card_name}}（{{orientation}}）
            正位牌义：{{upright_meaning}}
            逆位牌义：{{reversed_meaning}}
            图像描述：{{card_description}}
            对应元素：{{element}}
            占星：{{astrology}}
            数字象征：{{numerology}}
            牌组类型：{{arcana_type}}
            牌组数字：{{arcana_number}}
            花色：{{suit}}
            牌阶：{{rank}}
            {{/each}}

            每张牌写一个小节（2 至 3 句话），最后写一段简短总结。不得添加未抽出的牌。
        """.trimIndent()
    } else when (id) {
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
            Spread: {{spread_name}}
            Description: {{spread_description}}
            Layout: {{spread_layout}}
            Difficulty: {{spread_difficulty}}
            Card count: {{spread_card_count}}

            {{#each cards}}{{card_brief}}
            Heading to use: {{heading}}
            Upright meaning: {{upright_meaning}}
            Reversed meaning: {{reversed_meaning}}
            Card description: {{card_description}}
            Element: {{element}}
            Astrology: {{astrology}}
            Numerology: {{numerology}}
            Arcana type: {{arcana_type}}
            Arcana number: {{arcana_number}}
            Suit: {{suit}}
            Rank: {{rank}}

            {{/each}}
        """.trimIndent()

        PromptTemplateId.LOCAL_SYSTEM -> """
            {{tone_hint}} Write no lists and no headings.{{#if has_language}} Write the reading in {{language}}.{{/if}}
        """.trimIndent()

        PromptTemplateId.LOCAL_CARD -> """
            {{card_brief}}

            Upright meaning: {{upright_meaning}}
            Reversed meaning: {{reversed_meaning}}
            Card description: {{card_description}}
            Element: {{element}}
            Astrology: {{astrology}}
            Numerology: {{numerology}}
            Arcana type: {{arcana_type}}
            Arcana number: {{arcana_number}}
            Suit: {{suit}}
            Rank: {{rank}}
            Spread description: {{spread_description}}
            Spread layout: {{spread_layout}}
            Spread difficulty: {{spread_difficulty}}
            Spread card count: {{spread_card_count}}

            Write {{sentence_count}} sentences to the reader about what this card says {{#if has_question}}about their question.{{else}}about their life right now.{{/if}}
        """.trimIndent()

        PromptTemplateId.LOCAL_SUMMARY -> """
            That was the last card. Write 2 to 4 sentences to the reader that tie all {{total}} cards together {{#if has_question}}and answer their question plainly.{{else}}and say what to carry forward.{{/if}}
            Spread: {{spread_name}}
            Description: {{spread_description}}
            Layout: {{spread_layout}}
            Difficulty: {{spread_difficulty}}
            Card count: {{spread_card_count}}
        """.trimIndent()

        PromptTemplateId.EXPORT_PROMPT -> """
            You are an experienced tarot reader. Write a reading for the cards below.

            Spread: {{spread_name}}
            Description: {{spread_description}}
            Layout: {{spread_layout}}
            Difficulty: {{spread_difficulty}}
            Card count: {{spread_card_count}}
            {{positions_text}}

            {{#if has_question}}Question: {{question}}
            {{/if}}Tone: {{tone}}
            Answer in {{language}}.

            Drawn cards:
            {{cards_text}}

            Additional card information:
            {{#each cards}}
            {{number}}. {{position_label}}: {{card_name}} ({{orientation}})
            Upright meaning: {{upright_meaning}}
            Reversed meaning: {{reversed_meaning}}
            Card description: {{card_description}}
            Element: {{element}}
            Astrology: {{astrology}}
            Numerology: {{numerology}}
            Arcana type: {{arcana_type}}
            Arcana number: {{arcana_number}}
            Suit: {{suit}}
            Rank: {{rank}}
            {{/each}}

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
                "upright_meaning" to PromptValue.Text(if (chinese) "新的开始、信任直觉，勇敢迈出第一步。" else "New beginnings, trust your instincts, and take the first step."),
                "reversed_meaning" to PromptValue.Text(if (chinese) "鲁莽、准备不足，或忽视现实风险。" else "Recklessness, poor preparation, or ignoring real risks."),
                "card_description" to PromptValue.Text(if (chinese) "一位年轻旅人站在悬崖边，身旁有一只小白狗。" else "A young traveler stands near a cliff with a small white dog."),
                "element" to PromptValue.Text(if (chinese) "风" else "Air"),
                "astrology" to PromptValue.Text(if (chinese) "天王星" else "Uranus"),
                "numerology" to PromptValue.Text(if (chinese) "0：无限潜能" else "0: unlimited potential"),
                "arcana_type" to PromptValue.Text(if (chinese) "大阿卡纳" else "Major Arcana"),
                "arcana_number" to PromptValue.Text("0"),
                "suit" to PromptValue.Text(if (chinese) "无" else "None"),
                "rank" to PromptValue.Text(if (chinese) "无" else "None"),
                "heading" to PromptValue.Text(if (chinese) "### 1. 现状：愚者" else "### 1. Present: The Fool"),
                "card_brief" to PromptValue.Text(
                    if (chinese) "第 1 张（共 2 张）位于「现状」。\n牌面：愚者。关键词：开始、信任、自由。"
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
                "upright_meaning" to PromptValue.Text(if (chinese) "乐观、活力、成功与清晰。" else "Optimism, vitality, success, and clarity."),
                "reversed_meaning" to PromptValue.Text(if (chinese) "喜悦受阻、过度期待，或暂时缺乏信心。" else "Dimmed joy, unrealistic expectations, or temporary self-doubt."),
                "card_description" to PromptValue.Text(if (chinese) "明亮的太阳照耀着骑在白马上的孩子。" else "A bright sun shines over a child riding a white horse."),
                "element" to PromptValue.Text(if (chinese) "火" else "Fire"),
                "astrology" to PromptValue.Text(if (chinese) "太阳" else "Sun"),
                "numerology" to PromptValue.Text(if (chinese) "19：圆满与成功" else "19: fulfillment and success"),
                "arcana_type" to PromptValue.Text(if (chinese) "大阿卡纳" else "Major Arcana"),
                "arcana_number" to PromptValue.Text("19"),
                "suit" to PromptValue.Text(if (chinese) "无" else "None"),
                "rank" to PromptValue.Text(if (chinese) "无" else "None"),
                "heading" to PromptValue.Text(if (chinese) "### 2. 建议：太阳（逆位）" else "### 2. Advice: The Sun (reversed)"),
                "card_brief" to PromptValue.Text(
                    if (chinese) "第 2 张（共 2 张）位于「建议」。\n牌面：太阳，逆位。关键词：迟疑、过度期待、暂停。"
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
                if (chinese) "你负责撰写塔罗解读。直接面向求牌者，以平实、诚恳、清晰的日常语言表达，不要刻意营造神秘感。"
                else "You write tarot readings. You speak straight to the reader as \"you\", in plain everyday sentences. Be grounded, honest and plainspoken. No mysticism for its own sake.",
            ),
            "language" to PromptValue.Text(if (chinese) "简体中文" else "English"),
            "has_language" to PromptValue.Flag(true),
            "summary_heading" to PromptValue.Text(if (chinese) "## 总结" else "## Summary"),
            "question" to PromptValue.Text(if (chinese) "我接下来三个月的工作方向怎么样？" else "How should I approach my work over the next three months?"),
            "has_question" to PromptValue.Flag(true),
            "spread_name" to PromptValue.Text(if (chinese) "两张牌指引" else "Two-Card Guidance"),
            "spread_description" to PromptValue.Text(if (chinese) "通过两张牌了解当前情况与下一步建议。" else "A two-card reading for the present situation and the next step."),
            "spread_layout" to PromptValue.Text(if (chinese) "线性排列" else "Linear"),
            "spread_difficulty" to PromptValue.Text(if (chinese) "初级" else "Beginner"),
            "spread_card_count" to PromptValue.Number(2),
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
            "upright_meaning" to sampleCards.first()["upright_meaning"]!!,
            "reversed_meaning" to sampleCards.first()["reversed_meaning"]!!,
            "card_description" to sampleCards.first()["card_description"]!!,
            "element" to sampleCards.first()["element"]!!,
            "astrology" to sampleCards.first()["astrology"]!!,
            "numerology" to sampleCards.first()["numerology"]!!,
            "arcana_type" to sampleCards.first()["arcana_type"]!!,
            "arcana_number" to sampleCards.first()["arcana_number"]!!,
            "suit" to sampleCards.first()["suit"]!!,
            "rank" to sampleCards.first()["rank"]!!,
            "sentence_count" to PromptValue.Text(if (chinese) "2 至 3" else "2 or 3"),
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

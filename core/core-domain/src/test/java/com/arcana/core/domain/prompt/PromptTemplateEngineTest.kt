package com.arcana.core.domain.prompt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptTemplateEngineTest {

    @Test
    fun replacesKnownVariablesAndDropsMissing() {
        val result = PromptTemplateEngine.render(
            template = "Spread: {{spread_name}}, Missing: [{{unknown}}]",
            context = mapOf("spread_name" to PromptValue.Text("Three Card")),
        )
        assertEquals(RenderResult.Success("Spread: Three Card, Missing: []"), result)
    }

    @Test
    fun evaluatesIfElseBranches() {
        val tpl = "{{#if has_question}}Q: {{question}}{{else}}General reading{{/if}}"
        val withQ = PromptTemplateEngine.render(
            tpl,
            mapOf(
                "has_question" to PromptValue.Flag(true),
                "question" to PromptValue.Text("Career path?"),
            ),
        )
        val withoutQ = PromptTemplateEngine.render(
            tpl,
            mapOf("has_question" to PromptValue.Flag(false)),
        )
        assertEquals(RenderResult.Success("Q: Career path?"), withQ)
        assertEquals(RenderResult.Success("General reading"), withoutQ)
    }

    @Test
    fun iteratesStructuredListWithoutLeakingOuterScope() {
        val tpl = "{{#each cards}}{{number}}. {{card_name}} ({{orientation}})[{{spread_name}}]\n{{/each}}"
        val result = PromptTemplateEngine.render(
            tpl,
            mapOf(
                "spread_name" to PromptValue.Text("ShouldNotLeak"),
                "cards" to PromptValue.Items(
                    listOf(
                        mapOf(
                            "number" to PromptValue.Number(1),
                            "card_name" to PromptValue.Text("The Fool"),
                            "orientation" to PromptValue.Text("upright"),
                        ),
                        mapOf(
                            "number" to PromptValue.Number(2),
                            "card_name" to PromptValue.Text("The Sun"),
                            "orientation" to PromptValue.Text("reversed"),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(
            RenderResult.Success("1. The Fool (upright)[]\n2. The Sun (reversed)[]"),
            result,
        )
    }

    @Test
    fun supportsNestedIfInsideEach() {
        val tpl = "{{#each cards}}{{card_name}}{{#if keywords}}: {{keywords}}{{/if}}\n{{/each}}"
        val result = PromptTemplateEngine.render(
            tpl,
            mapOf(
                "cards" to PromptValue.Items(
                    listOf(
                        mapOf("card_name" to PromptValue.Text("The Fool"), "keywords" to PromptValue.Text("trust")),
                        mapOf("card_name" to PromptValue.Text("The Tower"), "keywords" to PromptValue.Text("")),
                    ),
                ),
            ),
        )
        assertEquals(RenderResult.Success("The Fool: trust\nThe Tower"), result)
    }

    @Test
    fun supportsStructuredCardsAndPreformattedCardsTextTogether() {
        val template = "{{#each cards}}{{card_name}} {{/each}}|{{cards_text}}"
        val result = PromptTemplateEngine.render(
            template,
            mapOf(
                "cards" to PromptValue.Items(
                    listOf(mapOf("card_name" to PromptValue.Text("The Fool"))),
                ),
                "cards_text" to PromptValue.Text("The Fool — upright"),
            ),
        )
        assertEquals(RenderResult.Success("The Fool |The Fool — upright"), result)
    }

    @Test
    fun handlesEmptyListAndBlankOutputByFallingBack() {
        val emptyListResult = PromptTemplateEngine.render(
            "{{#each cards}}{{card_name}}{{/each}}",
            mapOf("cards" to PromptValue.Items(emptyList())),
        )
        assertEquals(RenderResult.Fallback, emptyListResult)

        val emptyTplResult = PromptTemplateEngine.render("   ", emptyMap())
        assertEquals(RenderResult.Fallback, emptyTplResult)
    }

    @Test
    fun rejectsUnclosedAndUnknownTagsInValidation() {
        val unclosed = PromptTemplateCatalog.validateTemplate(
            PromptTemplateId.CLAUDE_USER,
            "{{#if has_question}}Hello",
        )
        assertFalse(unclosed.isValid)

        val unknownVar = PromptTemplateCatalog.validateTemplate(
            PromptTemplateId.LOCAL_SUMMARY,
            "Summary for {{seed_hex}}",
        )
        assertFalse(unknownVar.isValid)

        val badLoop = PromptTemplateCatalog.validateTemplate(
            PromptTemplateId.LOCAL_CARD,
            "{{#each cards}}{{card_name}}{{/each}}",
        )
        assertFalse(badLoop.isValid)

        val valid = PromptTemplateCatalog.validateTemplate(
            PromptTemplateId.CLAUDE_SYSTEM,
            PromptTemplateCatalog.defaultEditableTemplate(PromptTemplateId.CLAUDE_SYSTEM),
        )
        assertTrue(valid.isValid)
    }

    @Test
    fun localSystemDefaultOmitsLanguageInstructionWhenLanguageIsMissing() {
        val template = PromptTemplateCatalog.defaultEditableTemplate(PromptTemplateId.LOCAL_SYSTEM)
        val result = PromptTemplateEngine.render(
            template,
            mapOf(
                "tone_hint" to PromptValue.Text("Use a grounded tone."),
                "language" to PromptValue.Text(""),
                "has_language" to PromptValue.Flag(false),
            ),
        )
        assertEquals(RenderResult.Success("Use a grounded tone. Write no lists and no headings."), result)
    }

    @Test
    fun exportTemplateRejectsCardFieldsNotProvidedByExportContext() {
        val invalid = PromptTemplateCatalog.validateTemplate(
            PromptTemplateId.EXPORT_PROMPT,
            "{{#each cards}}{{heading}} {{card_brief}}{{/each}}",
        )
        assertFalse(invalid.isValid)

        val valid = PromptTemplateCatalog.validateTemplate(
            PromptTemplateId.EXPORT_PROMPT,
            "{{#each cards}}{{number}}. {{card_name}} ({{orientation}}){{/each}}",
        )
        assertTrue(valid.isValid)
    }

    @Test
    fun localSystemDefaultOmitsLanguageInstructionWhenLanguageIsUnavailable() {
        val context = PromptTemplateCatalog.sampleContext(chinese = false) + mapOf(
            "language" to PromptValue.Text(""),
            "has_language" to PromptValue.Flag(false),
        )
        val result = PromptTemplateEngine.render(
            PromptTemplateCatalog.defaultEditableTemplate(PromptTemplateId.LOCAL_SYSTEM),
            context,
        )
        val renderedText = (result as? RenderResult.Success)?.text.orEmpty()
        assertTrue(renderedText.isNotEmpty())
        assertFalse(renderedText.contains("reading in ."))
        assertFalse(renderedText.contains("Write the reading in"))
    }

    @Test
    fun exportTemplateRejectsCardFieldsNotProvidedByExportContext() {
        val invalid = PromptTemplateCatalog.validateTemplate(
            PromptTemplateId.EXPORT_PROMPT,
            "{{#each cards}}{{heading}} {{card_brief}}{{/each}}",
        )
        val valid = PromptTemplateCatalog.validateTemplate(
            PromptTemplateId.EXPORT_PROMPT,
            "{{#each cards}}{{number}}. {{card_name}} ({{orientation}}){{/each}}",
        )
        assertFalse(invalid.isValid)
        assertTrue(valid.isValid)
    }

    @Test
    fun runtimeFallsBackOnMalformedTemplate() {
        val result = PromptTemplateEngine.render(
            "{{#if has_question}}Hello",
            mapOf("has_question" to PromptValue.Flag(true)),
        )
        assertEquals(RenderResult.Fallback, result)
    }
}

package com.arcana.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.arcana.core.domain.prompt.PromptTemplateCatalog
import com.arcana.core.domain.prompt.PromptTemplateEngine
import com.arcana.core.domain.prompt.PromptTemplateGroup
import com.arcana.core.domain.prompt.PromptTemplateId
import com.arcana.core.domain.prompt.RenderResult

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PromptTemplatesScreen(
    onBack: () -> Unit,
    viewModel: PromptTemplatesViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val focusManager = LocalFocusManager.current
    var selectedGroup by remember { mutableStateOf(PromptTemplateGroup.EXPORT) }
    val drafts = remember { mutableStateMapOf<PromptTemplateId, String>() }
    var previewTitle by remember { mutableStateOf<String?>(null) }
    var previewText by remember { mutableStateOf<String?>(null) }

    val locale = LocalConfiguration.current.locales[0]
    val chinese = locale?.language == "zh"
    val savedMsg = stringResource(R.string.prompt_tpl_saved)

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        snackbar.showSnackbar(msg, withDismissAction = true)
        viewModel.dismissMessage()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_prompt_templates_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null)
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (!state.loaded) {
            Box(Modifier.padding(padding).fillMaxSize())
            return@Scaffold
        }
        val groupIds = remember(selectedGroup) {
            PromptTemplateId.entries.filter { it.group == selectedGroup }
        }
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize().pointerInput(focusManager) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val up = waitForUpOrCancellation()
                    if (up != null && !down.isConsumed && !up.isConsumed) focusManager.clearFocus()
                }
            },
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                val groups = listOf(
                    PromptTemplateGroup.EXPORT to stringResource(R.string.prompt_tpl_group_export),
                    PromptTemplateGroup.LOCAL to stringResource(R.string.prompt_tpl_group_local),
                    PromptTemplateGroup.CLAUDE to stringResource(R.string.prompt_tpl_group_claude),
                )
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    groups.forEachIndexed { index, (group, label) ->
                        SegmentedButton(
                            selected = selectedGroup == group,
                            onClick = { focusManager.clearFocus(); selectedGroup = group },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = groups.size),
                        ) {
                            Text(label)
                        }
                    }
                }
            }


            items(groupIds, key = { it.name }) { id ->
                val title = stringResource(templateTitleRes(id))
                val desc = stringResource(templateHintRes(id))
                TemplateEditorCard(
                    id = id,
                    title = title,
                    description = desc,
                    savedValue = state.saved.get(id),
                    draftValue = drafts[id] ?: state.saved.get(id),
                    chinese = chinese,
                    onDraftChange = { drafts[id] = it },
                    onSave = {
                        drafts.remove(id)
                        viewModel.save(id, it, savedMsg)
                    },
                    onPreview = { draft ->
                        val effective = draft.ifBlank { PromptTemplateCatalog.defaultEditableTemplate(id, chinese) }
                        val sample = PromptTemplateCatalog.sampleContext(chinese)
                        val rendered = PromptTemplateEngine.render(effective, sample)
                        previewTitle = title
                        previewText = when (rendered) {
                            is RenderResult.Success -> rendered.text
                            RenderResult.Fallback -> null
                        }
                    },
                )
            }
        }
    }

    if (previewTitle != null) {
        AlertDialog(
            onDismissRequest = {
                previewTitle = null
                previewText = null
            },
            title = { Text(previewTitle!!) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = previewText ?: stringResource(R.string.prompt_tpl_preview_fallback),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    modifier = Modifier.height(32.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    onClick = {
                        previewTitle = null
                        previewText = null
                    },
                ) {
                    Text(stringResource(android.R.string.ok))
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TemplateEditorCard(
    id: PromptTemplateId,
    title: String,
    description: String,
    savedValue: String,
    draftValue: String,
    chinese: Boolean,
    onDraftChange: (String) -> Unit,
    onSave: (String) -> Unit,
    onPreview: (String) -> Unit,
) {
    var field by remember(id, savedValue) {
        mutableStateOf(TextFieldValue(draftValue, TextRange(draftValue.length)))
    }
    val validation = remember(id, field.text) {
        PromptTemplateCatalog.validateTemplate(id, field.text)
    }
    val variables = remember(id) { PromptTemplateCatalog.variablesFor(id) }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val customized = savedValue.isNotBlank()
    val dirty = field.text != savedValue

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                    Text(
                        description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (customized) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Text(
                        text = stringResource(if (customized) R.string.prompt_tpl_badge_custom else R.string.prompt_tpl_badge_default),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (customized) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            OutlinedTextField(
                value = field,
                onValueChange = {
                    field = it
                    onDraftChange(it.text)
                },
                modifier = Modifier.fillMaxWidth(),
                minLines = 6,
                maxLines = 14,
                isError = !validation.isValid,
                placeholder = {
                    Text(
                        stringResource(R.string.prompt_tpl_placeholder),
                        style = MaterialTheme.typography.bodySmall,
                    )
                },
                supportingText = if (!validation.isValid && validation.error != null) {
                    { Text(validation.error!!) }
                } else null,
            )

            Text(
                text = stringResource(R.string.prompt_tpl_variables_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                variables.forEach { spec ->
                    val chipLabel = if (chinese) {
                        "${spec.labelZh}: ${spec.insertText.lineSequence().first()}"
                    } else {
                        "${spec.labelEn}: ${spec.insertText.lineSequence().first()}"
                    }
                    Surface(
                        onClick = {
                            focusManager.clearFocus()
                            val current = field.text
                            val start = field.selection.min.coerceIn(0, current.length)
                            val end = field.selection.max.coerceIn(0, current.length)
                            val updated = current.replaceRange(start, end, spec.insertText)
                            val cursor = start + spec.insertText.length
                            field = TextFieldValue(updated, TextRange(cursor))
                            onDraftChange(updated)
                        },
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            text = chipLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 1.dp),
                        )
                    }
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(
                    modifier = Modifier.height(32.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    onClick = {
                        focusManager.clearFocus()
                        val def = PromptTemplateCatalog.defaultEditableTemplate(id, chinese)
                        field = TextFieldValue(def, TextRange(def.length))
                        onDraftChange(def)
                    },
                ) {
                    Text(stringResource(R.string.prompt_tpl_load_default))
                }
                TextButton(
                    modifier = Modifier.height(32.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    onClick = { focusManager.clearFocus(); onPreview(field.text) },
                ) {
                    Text(stringResource(R.string.prompt_tpl_preview))
                }
                Button(
                    modifier = Modifier.height(32.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                    onClick = { focusManager.clearFocus(); onSave(field.text) },
                    enabled = validation.isValid && dirty,
                ) {
                    Text(stringResource(R.string.prompt_tpl_save))
                }
            }
        }
    }
}

private fun templateTitleRes(id: PromptTemplateId): Int = when (id) {
    PromptTemplateId.CLAUDE_SYSTEM -> R.string.prompt_tpl_claude_system_title
    PromptTemplateId.CLAUDE_USER -> R.string.prompt_tpl_claude_user_title
    PromptTemplateId.LOCAL_SYSTEM -> R.string.prompt_tpl_local_system_title
    PromptTemplateId.LOCAL_CARD -> R.string.prompt_tpl_local_card_title
    PromptTemplateId.LOCAL_SUMMARY -> R.string.prompt_tpl_local_summary_title
    PromptTemplateId.EXPORT_PROMPT -> R.string.prompt_tpl_export_title
}

private fun templateHintRes(id: PromptTemplateId): Int = when (id) {
    PromptTemplateId.CLAUDE_SYSTEM -> R.string.prompt_tpl_claude_system_hint
    PromptTemplateId.CLAUDE_USER -> R.string.prompt_tpl_claude_user_hint
    PromptTemplateId.LOCAL_SYSTEM -> R.string.prompt_tpl_local_system_hint
    PromptTemplateId.LOCAL_CARD -> R.string.prompt_tpl_local_card_hint
    PromptTemplateId.LOCAL_SUMMARY -> R.string.prompt_tpl_local_summary_hint
    PromptTemplateId.EXPORT_PROMPT -> R.string.prompt_tpl_export_hint
}

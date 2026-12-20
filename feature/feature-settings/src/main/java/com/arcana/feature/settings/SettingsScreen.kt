package com.arcana.feature.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.annotation.StringRes
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.arcana.core.domain.model.AiBackendType
import com.arcana.core.domain.model.DeckArt
import com.arcana.core.domain.model.ThemeMode
import com.arcana.core.data.util.AppLanguage
import com.arcana.core.domain.model.ThemePreset
import com.arcana.core.ui.util.formatBytes
import com.arcana.service.ai.cloud.ClaudeModels
import com.arcana.service.ai.local.ModelSpec
import com.arcana.service.ai.local.ModelStore
import com.arcana.service.ai.local.creditRes
import com.arcana.service.ai.local.summaryRes
import com.arcana.service.ai.local.titleRes

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onDisplayLanguage: () -> Unit = {},
    onManageDecks: () -> Unit,
    onPromptTemplates: () -> Unit = {},
    onBackupRestore: () -> Unit,
    /** Opens the list of recent changes. Null in a build that carries none. */
    onWhatsNew: (() -> Unit)? = null,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val appearance = state.appearance
    val ai = state.ai
    val snackbar = remember { SnackbarHostState() }
    var removing by remember { mutableStateOf<ModelSpec?>(null) }

    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        snackbar.showSnackbar(message, withDismissAction = true)
        viewModel.dismissMessage()
    }

    val pickModelFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importModel(uri)
    }
    val context = LocalContext.current
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val startDownload: (ModelSpec) -> Unit = { spec ->
        // The download shows its progress in a notification, which Android 13 and later ask about.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        viewModel.install(spec)
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.settings_title)) }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (appearance == null || ai == null) {
            Box(Modifier.padding(padding).fillMaxSize())
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { SectionLabel(stringResource(R.string.settings_section_appearance)) }
            item { ThemeModeSelector(mode = appearance.themeMode, onChange = viewModel::setThemeMode) }
            items(state.themes, key = { "theme-" + it.id }) { theme ->
                ThemeRow(preset = theme, selected = appearance.themeId == theme.id, onSelect = { viewModel.setTheme(theme.id) })
            }

            item { HorizontalDivider(Modifier.padding(top = 8.dp)) }
            item { SectionLabel(stringResource(R.string.settings_section_language)) }
            item {
                val currentTag = remember(context) { AppLanguage.get(context) }
                val currentLabel = when (currentTag) {
                    AppLanguage.ENGLISH -> stringResource(R.string.settings_language_en)
                    AppLanguage.SIMPLIFIED_CHINESE -> stringResource(R.string.settings_language_zh)
                    else -> stringResource(R.string.settings_language_system)
                }
                LinkCard(
                    title = stringResource(R.string.settings_language_entry_title),
                    hint = stringResource(R.string.settings_language_entry_hint, currentLabel),
                    onClick = onDisplayLanguage,
                )
            }

            item { HorizontalDivider(Modifier.padding(top = 8.dp)) }
            item { SectionLabel(stringResource(R.string.settings_section_card_deck)) }
            items(state.decks, key = { "deck-" + it.id }) { deck ->
                DeckRow(deck = deck, selected = appearance.deckArtId == deck.id, onSelect = { viewModel.setDeck(deck.id) })
            }
            item {
                LinkCard(
                    title = stringResource(R.string.settings_own_decks_title),
                    hint = stringResource(R.string.settings_own_decks_hint),
                    onClick = onManageDecks,
                )
            }

            item { HorizontalDivider(Modifier.padding(top = 8.dp)) }
            item { SectionLabel(stringResource(R.string.settings_section_who_writes)) }
            item {
                LinkCard(
                    title = stringResource(R.string.settings_prompt_templates_title),
                    hint = stringResource(R.string.settings_prompt_templates_hint),
                    onClick = onPromptTemplates,
                )
            }
            item {
                ChoiceRow(
                    title = stringResource(R.string.settings_backend_cards_title),
                    hint = stringResource(R.string.settings_backend_cards_hint),
                    selected = ai.backendType == AiBackendType.RULE_BASED,
                    onSelect = { viewModel.setBackend(AiBackendType.RULE_BASED) },
                )
            }
            item {
                ChoiceRow(
                    title = stringResource(R.string.settings_backend_local_title),
                    hint = stringResource(R.string.settings_backend_local_hint),
                    selected = ai.backendType == AiBackendType.LOCAL_LLM,
                    onSelect = { viewModel.setBackend(AiBackendType.LOCAL_LLM) },
                )
            }
            if (!state.localSupported) {
                item {
                    Text(
                        stringResource(R.string.settings_local_unsupported),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp),
                    )
                }
            } else {
                item {
                    Text(
                        stringResource(R.string.settings_times_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp),
                    )
                }
                items(state.models, key = { "model-" + it.spec.id }) { row ->
                    ModelCard(
                        row = row,
                        onUse = { viewModel.useModel(row.spec) },
                        onInstall = { startDownload(row.spec) },
                        onPause = { viewModel.pause(row.spec) },
                        onRemove = { removing = row.spec },
                        // Part of a download is not worth a question. A whole model is.
                        onDiscard = { viewModel.remove(row.spec) },
                    )
                }
                item {
                    TextButton(
                        onClick = { pickModelFile.launch(arrayOf("*/*")) },
                        enabled = !state.importing,
                        modifier = Modifier.padding(start = 8.dp),
                    ) {
                        Text(if (state.importing) stringResource(R.string.settings_model_import_copying) else stringResource(R.string.settings_model_import_use))
                    }
                }
            }
            item {
                ChoiceRow(
                    title = stringResource(R.string.settings_backend_claude_title),
                    hint = stringResource(R.string.settings_backend_claude_hint),
                    selected = ai.backendType == AiBackendType.CLAUDE_API,
                    onSelect = { viewModel.setBackend(AiBackendType.CLAUDE_API) },
                )
            }
            if (ai.backendType == AiBackendType.CLAUDE_API) {
                item { ClaudeSettings(key = ai.claudeApiKey, model = state.claudeModel, onSaveKey = viewModel::saveApiKey, onModel = viewModel::setClaudeModel) }
            }

            item { HorizontalDivider(Modifier.padding(top = 8.dp)) }
            item { SectionLabel(stringResource(R.string.settings_section_backup)) }
            item {
                LinkCard(
                    title = stringResource(R.string.settings_backup_title),
                    hint = stringResource(R.string.settings_backup_hint),
                    onClick = onBackupRestore,
                )
            }

            item { HorizontalDivider(Modifier.padding(top = 8.dp)) }
            item { SectionLabel(stringResource(R.string.settings_section_about)) }
            if (onWhatsNew != null) {
                item { LinkCard(title = stringResource(R.string.settings_whats_new_title), hint = stringResource(R.string.settings_whats_new_hint), onClick = onWhatsNew) }
            }
            item {
                val version = remember {
                    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
                }
                val engineSuffix = state.engineLibrary?.let {
                    stringResource(R.string.settings_about_engine_suffix, it.removePrefix("android_"))
                } ?: "."
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(R.string.settings_about_body, version, engineSuffix),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column {
                        Text(
                            stringResource(R.string.settings_about_translations_title),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            stringResource(R.string.settings_about_translations_list),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    removing?.let { spec ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.settings_remove_model_title, spec.titleRes()?.let { stringResource(it) } ?: spec.title)) },
            text = { Text(stringResource(R.string.settings_remove_model_body, formatBytes(spec.bytes))) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.remove(spec)
                    removing = null
                }) { Text(stringResource(R.string.settings_action_remove)) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.settings_action_keep)) } },
        )
    }
}

@StringRes
private fun ThemePreset.nameRes(): Int? = when (id) {
    "mystic_twilight" -> R.string.theme_mystic_twilight_name
    "moonlight" -> R.string.theme_moonlight_name
    "golden_sun" -> R.string.theme_golden_sun_name
    "forest_oracle" -> R.string.theme_forest_oracle_name
    "rider_waite_classic" -> R.string.theme_rider_waite_classic_name
    "midnight_ink" -> R.string.theme_midnight_ink_name
    "dynamic" -> R.string.theme_dynamic_name
    else -> null
}

@StringRes
private fun ThemePreset.descriptionRes(): Int? = when (id) {
    "mystic_twilight" -> R.string.theme_mystic_twilight_description
    "moonlight" -> R.string.theme_moonlight_description
    "golden_sun" -> R.string.theme_golden_sun_description
    "forest_oracle" -> R.string.theme_forest_oracle_description
    "rider_waite_classic" -> R.string.theme_rider_waite_classic_description
    "midnight_ink" -> R.string.theme_midnight_ink_description
    "dynamic" -> R.string.theme_dynamic_description
    else -> null
}

@Composable
private fun SectionLabel(text: String) {
    Text(text = text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThemeModeSelector(mode: ThemeMode, onChange: (ThemeMode) -> Unit) {
    val modes = listOf(
        ThemeMode.SYSTEM to stringResource(R.string.settings_theme_system),
        ThemeMode.LIGHT to stringResource(R.string.settings_theme_light),
        ThemeMode.DARK to stringResource(R.string.settings_theme_dark),
    )
    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
        modes.forEachIndexed { index, (m, label) ->
            SegmentedButton(
                shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size),
                selected = mode == m,
                onClick = { onChange(m) },
            ) { Text(label) }
        }
    }
}

@Composable
private fun selectableColors(selected: Boolean) = CardDefaults.cardColors(
    containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
    contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
)

@Composable
private fun ThemeRow(preset: ThemePreset, selected: Boolean, onSelect: () -> Unit) {
    Card(onClick = onSelect, modifier = Modifier.fillMaxWidth(), colors = selectableColors(selected)) {
        Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!preset.supportsDynamic) {
                ColorSwatch(preset.seedHex)
                ColorSwatch(preset.secondaryHex)
                ColorSwatch(preset.tertiaryHex)
            }
            Column(modifier = Modifier.weight(1f).padding(start = if (preset.supportsDynamic) 0.dp else 12.dp)) {
                Text(preset.nameRes()?.let { stringResource(it) } ?: preset.name, style = MaterialTheme.typography.titleSmall)
                Text(preset.descriptionRes()?.let { stringResource(it) } ?: preset.description, style = MaterialTheme.typography.bodySmall)
            }
            RadioButton(selected = selected, onClick = onSelect)
        }
    }
}

@Composable
private fun ColorSwatch(hex: String) {
    val color = remember(hex) { Color(android.graphics.Color.parseColor(hex)) }
    Box(
        modifier = Modifier
            .padding(end = 4.dp)
            .size(20.dp)
            .background(color, CircleShape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape),
    )
}

@Composable
private fun DeckRow(deck: DeckArt, selected: Boolean, onSelect: () -> Unit) {
    Card(onClick = onSelect, modifier = Modifier.fillMaxWidth(), colors = selectableColors(selected)) {
        Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(deck.name, style = MaterialTheme.typography.titleSmall)
                Text("${deck.artist}${deck.year?.let { " · $it" } ?: ""}", style = MaterialTheme.typography.labelMedium)
                if (deck.description.isNotBlank()) Text(deck.description, style = MaterialTheme.typography.bodySmall)
            }
            RadioButton(selected = selected, onClick = onSelect)
        }
    }
}

@Composable
internal fun ChoiceRow(title: String, hint: String, selected: Boolean, onSelect: () -> Unit) {
    Card(onClick = onSelect, modifier = Modifier.fillMaxWidth(), colors = selectableColors(selected)) {
        Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(hint, style = MaterialTheme.typography.bodySmall)
            }
            RadioButton(selected = selected, onClick = onSelect)
        }
    }
}

@Composable
private fun LinkCard(title: String, hint: String, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        Row(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * One model. It sits a step in from the choice above it, and carries its own download state and
 * buttons: picking a model and having it on the phone are separate things.
 */
@Composable
private fun ModelCard(
    row: ModelRow,
    onUse: () -> Unit,
    onInstall: () -> Unit,
    onPause: () -> Unit,
    onRemove: () -> Unit,
    onDiscard: () -> Unit,
) {
    val spec = row.spec
    val state = row.state
    Card(
        onClick = { if (state is ModelStore.State.Installed) onUse() },
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp),
        colors = selectableColors(row.inUse),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("${spec.titleRes()?.let { stringResource(it) } ?: spec.title} · ${formatBytes(spec.bytes)}", style = MaterialTheme.typography.titleSmall)
                    Text(spec.summaryRes()?.let { stringResource(it) } ?: spec.summary, style = MaterialTheme.typography.bodySmall)
                    Text(spec.creditRes()?.let { stringResource(it) } ?: spec.credit, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 2.dp))
                }
                if (state is ModelStore.State.Installed) RadioButton(selected = row.inUse, onClick = onUse)
            }
            when (state) {
                is ModelStore.State.Downloading -> {
                    Text(
                        stringResource(R.string.settings_model_progress, formatBytes(state.doneBytes), formatBytes(state.totalBytes)),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    LinearProgressIndicator(progress = { state.fraction }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                }
                is ModelStore.State.Verifying -> {
                    Text(stringResource(R.string.settings_model_checking), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                }
                is ModelStore.State.Paused -> Text(
                    stringResource(R.string.settings_model_paused_at, formatBytes(state.doneBytes), formatBytes(state.totalBytes)),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp),
                )
                is ModelStore.State.Failed -> Text(
                    state.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp),
                )
                else -> Unit
            }
            Row(modifier = Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (state) {
                    is ModelStore.State.Missing -> Button(onClick = onInstall) { Text(stringResource(R.string.settings_model_download)) }
                    is ModelStore.State.Downloading -> OutlinedButton(onClick = onPause) { Text(stringResource(R.string.settings_model_pause)) }
                    is ModelStore.State.Paused -> {
                        Button(onClick = onInstall) { Text(stringResource(R.string.settings_model_resume)) }
                        OutlinedButton(onClick = onDiscard) { Text(stringResource(R.string.settings_model_discard)) }
                    }
                    is ModelStore.State.Failed -> {
                        Button(onClick = onInstall) { Text(stringResource(R.string.settings_model_retry)) }
                        OutlinedButton(onClick = onDiscard) { Text(stringResource(R.string.settings_model_discard)) }
                    }
                    is ModelStore.State.Installed -> OutlinedButton(onClick = onRemove) { Text(stringResource(R.string.settings_action_remove)) }
                    is ModelStore.State.Verifying -> Unit
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ClaudeSettings(key: String, model: String, onSaveKey: (String) -> Unit, onModel: (String) -> Unit) {
    var draft by remember(key) { mutableStateOf(key) }
    var keyVisible by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth().padding(start = 16.dp)) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            label = { Text(stringResource(R.string.settings_claude_key_label)) },
            visualTransformation = if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
            trailingIcon = {
                IconButton(onClick = { keyVisible = !keyVisible }) {
                    Icon(
                        imageVector = if (keyVisible) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff,
                        contentDescription = stringResource(if (keyVisible) R.string.settings_key_hide else R.string.settings_key_show),
                    )
                }
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            stringResource(R.string.settings_claude_key_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
        )
        Button(onClick = { onSaveKey(draft) }, enabled = draft.trim() != key) {
            Text(if (draft.trim() == key && key.isNotEmpty()) stringResource(R.string.settings_claude_key_saved) else stringResource(R.string.settings_claude_key_save))
        }
        Text(stringResource(R.string.settings_claude_model_label), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ClaudeModels.offered.forEach { (id, name) ->
                FilterChip(selected = model == id, onClick = { onModel(id) }, label = { Text(name) })
            }
        }
    }
}

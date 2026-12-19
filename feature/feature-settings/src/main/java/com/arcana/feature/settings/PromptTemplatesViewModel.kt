package com.arcana.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.arcana.core.domain.prompt.PromptTemplateId
import com.arcana.core.domain.prompt.PromptTemplates
import com.arcana.core.domain.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class PromptTemplatesUiState(
    val saved: PromptTemplates = PromptTemplates(),
    val loaded: Boolean = false,
    val message: String? = null,
)

@HiltViewModel
class PromptTemplatesViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(PromptTemplatesUiState())
    val state: StateFlow<PromptTemplatesUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            settingsRepository.promptTemplates.collect { templates ->
                _state.update { it.copy(saved = templates, loaded = true) }
            }
        }
    }

    fun save(id: PromptTemplateId, text: String, savedMessage: String) {
        viewModelScope.launch {
            settingsRepository.setPromptTemplate(id, text)
            _state.update { it.copy(message = savedMessage) }
        }
    }

    fun dismissMessage() {
        _state.update { it.copy(message = null) }
    }
}

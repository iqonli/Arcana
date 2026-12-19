package com.arcana.service.ai.cloud

import android.content.Context
import com.arcana.core.domain.model.AiBackendType
import com.arcana.core.domain.repository.SettingsRepository
import com.arcana.service.ai.InterpretationChunk
import com.arcana.service.ai.InterpretationRequest
import com.arcana.service.ai.PromptBuilder
import com.arcana.service.ai.R
import com.arcana.service.ai.TarotInterpreter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import java.util.concurrent.TimeUnit
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Readings from Anthropic's Messages API, streamed. Used only when the user picks it and has
 * entered a key of their own; the key goes to api.anthropic.com and nowhere else.
 */
@Singleton
class ClaudeInterpreter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsRepository: SettingsRepository,
) : TarotInterpreter {

    override val type = AiBackendType.CLAUDE_API
    override val isAvailable: Boolean = true

    // The first token can take a while: no overall call limit, 120s between reads and 40s to
    // connect or write. A pooled connection may be closed by the server while idle, which ends
    // the stream early; retryOnConnectionFailure retries on a freshly opened one.
    private val client = OkHttpClient.Builder()
        .connectTimeout(40, TimeUnit.SECONDS)
        .writeTimeout(40, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override fun interpret(request: InterpretationRequest): Flow<InterpretationChunk> = flow {
        val ai = settingsRepository.ai.first()
        if (ai.claudeApiKey.isBlank()) {
            emit(InterpretationChunk.Error(context.getString(R.string.claude_error_no_api_key)))
            return@flow
        }
        emit(InterpretationChunk.Status(context.getString(R.string.claude_status_asking)))

        val language = PromptBuilder.responseLanguage(context)
        val templates = settingsRepository.promptTemplates.first()
        val body = ClaudeMessagesRequest(
            model = ai.claudeModelId.ifBlank { ClaudeModels.DEFAULT },
            max_tokens = 1500,
            system = PromptBuilder.system(
                tone = request.tone,
                language = language,
                summaryHeading = context.getString(R.string.prompt_summary_heading),
                customTemplate = templates.claudeSystem,
            ),
            messages = listOf(
                ClaudeMessage(
                    role = "user",
                    content = PromptBuilder.user(
                        request = request,
                        language = language,
                        customTemplate = templates.claudeUser,
                    ),
                ),
            ),
        )
        val httpRequest = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .addHeader("x-api-key", ai.claudeApiKey)
            .addHeader("anthropic-version", "2023-06-01")
            .addHeader("Accept", "text/event-stream")
            .post(json.encodeToString(ClaudeMessagesRequest.serializer(), body).toRequestBody(JSON_MEDIA))
            .build()

        emitAll(stream(httpRequest))
    }.flowOn(Dispatchers.IO)

    private fun stream(httpRequest: Request): Flow<InterpretationChunk> = callbackFlow {
        val listener = object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                val event = runCatching { json.decodeFromString(ClaudeStreamEvent.serializer(), data) }.getOrNull() ?: return
                when (event.type) {
                    "content_block_delta" -> event.delta?.text?.let { trySend(InterpretationChunk.Text(it)) }
                    "message_stop" -> {
                        trySend(InterpretationChunk.Complete)
                        close()
                    }
                    "error" -> {
                        trySend(InterpretationChunk.Error(event.error?.message ?: context.getString(R.string.claude_error_reported)))
                        close()
                    }
                }
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                val detail = runCatching { response?.body?.string() }.getOrNull()
                val message = when {
                    response?.code == 401 -> context.getString(R.string.claude_error_bad_key)
                    response?.code == 404 -> context.getString(R.string.claude_error_unknown_model)
                    response?.code == 429 -> context.getString(R.string.claude_error_rate_limit)
                    response != null -> context.getString(R.string.claude_error_answered, response.code, detail ?: response.message)
                    t != null -> context.getString(R.string.claude_error_no_connection, t.message ?: t::class.java.simpleName)
                    else -> context.getString(R.string.claude_error_connection_closed)
                }
                trySend(InterpretationChunk.Error(message, t))
                close()
            }

            override fun onClosed(eventSource: EventSource) {
                trySend(InterpretationChunk.Complete)
                close()
            }
        }
        val source = EventSources.createFactory(client).newEventSource(httpRequest, listener)
        awaitClose { source.cancel() }
    }

    private companion object {
        val JSON_MEDIA = "application/json".toMediaType()
    }
}

/** The models offered in Settings. Any other model id can be typed in. */
object ClaudeModels {
    const val DEFAULT = "claude-sonnet-5-5"

    /** Model id to the name shown for it. */
    val offered: List<Pair<String, String>> = listOf(
        "claude-sonnet-5-5" to "Sonnet 5.5",
        "claude-opus-5-5" to "Opus 5.5",
        "claude-haiku-4-5-20251001" to "Haiku 4.5",
    )
}

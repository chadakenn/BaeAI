package com.pockettavern.app.data.remote.imagegen

import com.pockettavern.app.domain.model.Result
import com.pockettavern.app.domain.model.ApiConfiguration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/** Serializes this app's image requests; does not lock other server clients. */
@Singleton
class GpuCoordinator @Inject constructor() {
    private val mutex = Mutex()
    private var imageJobActive = false
    private val client = OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(30, TimeUnit.SECONDS).build()

    suspend fun prepareForImageGeneration(unloadOllama: Boolean = false): Result<Unit> = mutex.withLock {
        if (imageJobActive) return Result.Error(Exception("An image generation job is already running."))
        imageJobActive = true
        Result.Success(Unit)
    }

    /** Only used with explicit consent and an identified dedicated local Ollama model. */
    suspend fun unloadSelectedModel(config: ApiConfiguration, comfyUrl: String): Result<Unit> {
        return try {
            val endpoint = when {
                config.usesChatCompletions && config.chatCompletionSource.equals("custom", true) -> config.chatCompletionBaseUrl
                !config.usesChatCompletions && config.textGenType.equals("ollama", true) -> config.apiServer
                else -> error("Select a local Ollama or custom Ollama chat backend first")
            }.toHttpUrlOrNull() ?: error("Invalid Ollama URL")
            val comfy = comfyUrl.toHttpUrlOrNull() ?: error("Invalid ComfyUI URL")
            require(endpoint.host == comfy.host && endpoint.port == 11434 &&
                endpoint.encodedPath.trimEnd('/') in listOf("", "/v1", "/v1/chat/completions") &&
                endpoint.username.isEmpty() && endpoint.password.isEmpty()) {
                "GPU unloading requires Ollama on port 11434 on the same host as ComfyUI"
            }
            val root = endpoint.newBuilder().encodedPath("/").query(null).fragment(null).build()
            val requested = config.currentModel.trim()
            require(requested.isNotBlank()) { "Select your dedicated Ollama model first" }
            fun canonical(name: String) = if (name.substringAfterLast('/').contains(':')) name else "${name}:latest"
            suspend fun running(): List<String> = withContext(Dispatchers.IO) {
                val req = Request.Builder().url(root.newBuilder().addPathSegments("api/ps").build()).get().build()
                client.newCall(req).execute().use { response ->
                    check(response.isSuccessful) { "Ollama model discovery failed: HTTP ${response.code}" }
                    val models = Json.parseToJsonElement(requireNotNull(response.body).string()).jsonObject["models"]?.jsonArray
                        ?: error("Server did not return Ollama running models")
                    models.mapNotNull { it.jsonObject["name"]?.jsonPrimitive?.contentOrNull }
                }
            }
            val match = running().firstOrNull { canonical(it) == canonical(requested) }
            if (match != null) {
                val body = buildJsonObject { put("model", match); put("prompt", ""); put("keep_alive", 0); put("stream", false) }
                withContext(Dispatchers.IO) {
                    val request = Request.Builder().url(root.newBuilder().addPathSegments("api/generate").build())
                        .post(body.toString().toRequestBody("application/json".toMediaType())).build()
                    client.newCall(request).execute().use { check(it.isSuccessful) { "Ollama unload failed: HTTP ${it.code}" } }
                }
                check(running().none { canonical(it) == canonical(requested) }) {
                    "Selected model remains loaded; close other active chats or disable automatic unload"
                }
            }
            Result.Success(Unit)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.Error(e) }
    }

    suspend fun releaseImageSlot() = mutex.withLock { imageJobActive = false }
}

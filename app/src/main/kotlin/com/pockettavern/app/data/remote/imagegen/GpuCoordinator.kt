package com.pockettavern.app.data.remote.imagegen

import com.pockettavern.app.data.local.SettingsDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Optional coordination for shared RTX 3060 12GB VRAM (Ollama + ComfyUI).
 * Completes chat processing first, unloads the selected Ollama model when needed,
 * and serializes image jobs so they do not overlap. Ollama reloads naturally on next chat.
 */
@Singleton
class GpuCoordinator @Inject constructor(
    private val httpClient: OkHttpClient,
    private val settingsDataStore: SettingsDataStore
) {
    private val mutex = Mutex()
    private var imageJobActive = false

    suspend fun prepareForImageGeneration(unloadOllama: Boolean = true): Result<Unit> = mutex.withLock {
        if (imageJobActive) {
            return Result.Error(Exception("An image generation job is already running. Wait for it to finish."))
        }
        imageJobActive = true
        if (unloadOllama) {
            unloadOllamaModel()
        }
        Result.Success(Unit)
    }

    suspend fun releaseImageSlot() = mutex.withLock {
        imageJobActive = false
    }

    private suspend fun unloadOllamaModel() {
        val config = settingsDataStore.getLlmConfig()
        val base = config.apiServer.trimEnd('/')
        val model = config.currentModel
        if (base.isBlank() || model.isBlank()) return

        // Ollama keep_alive=0 unloads the model. Does not interrupt unrelated work.
        val body = """{"model":"$model","keep_alive":0}""".toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url("$base/api/generate")
            .post(body)
            .build()
        try {
            withContext(Dispatchers.IO) {
                httpClient.newCall(request).execute().close()
            }
        } catch (_: Exception) {
            // Network failure or Ollama unavailable — continue; ComfyUI may still have enough VRAM.
        }
    }
}

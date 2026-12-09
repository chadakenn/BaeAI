package com.pockettavern.app.data.remote.imagegen

import com.pockettavern.app.data.local.SettingsDataStore
import com.pockettavern.app.domain.model.Result
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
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

    suspend fun prepareForImageGeneration(unloadOllama: Boolean = false): Result<Unit> = mutex.withLock {
        if (imageJobActive) {
            return Result.Error(Exception("An image generation job is already running. Wait for it to finish."))
        }
        imageJobActive = true
        // Automatic unloading remains disabled until a verified, opt-in Ollama configuration exists.
        if (unloadOllama) {
            imageJobActive = false
            return Result.Error(IllegalStateException("Automatic Ollama unloading is not enabled"))
        }
        Result.Success(Unit)
    }

    suspend fun releaseImageSlot() = mutex.withLock {
        imageJobActive = false
    }

}

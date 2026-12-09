package com.pockettavern.app.data.repository

import com.pockettavern.app.data.local.ImageJobStore
import com.pockettavern.app.data.local.PendingImageJob
import com.pockettavern.app.data.local.SettingsDataStore
import com.pockettavern.app.data.remote.imagegen.GpuCoordinator
import com.pockettavern.app.data.remote.imagegen.ComfyUiBackend
import com.pockettavern.app.data.remote.imagegen.ImageGenBackend
import com.pockettavern.app.data.remote.imagegen.ZImageTurboSupport
import com.pockettavern.app.domain.model.*
import com.pockettavern.app.util.DebugLogger
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ImageGenRepository @Inject constructor(
    private val backends: Map<ImageGenBackendType, @JvmSuppressWildcards ImageGenBackend>,
    private val settingsDataStore: SettingsDataStore,
    private val gpuCoordinator: GpuCoordinator,
    private val imageJobStore: ImageJobStore
) {
    suspend fun getActiveBackend(): ImageGenBackend? {
        val config = settingsDataStore.getImageGenConfig()
        return backends[config.activeBackendType]
    }

    fun getBackend(type: ImageGenBackendType): ImageGenBackend? = backends[type]

    fun getAvailableBackends(): List<ImageGenBackendType> = backends.keys.toList()

    suspend fun getCapabilities(): ImageGenCapabilities {
        return getActiveBackend()?.capabilities ?: ImageGenCapabilities()
    }

    suspend fun testConnection(): Result<Boolean> {
        val backend = getActiveBackend()
            ?: return Result.Error(Exception("No backend configured"))
        return backend.testConnection()
    }

    suspend fun getSamplers(): Result<List<String>> {
        val backend = getActiveBackend()
            ?: return Result.Error(Exception("No backend configured"))
        return backend.getSamplers()
    }

    suspend fun getSchedulers(): Result<List<String>> {
        val backend = getActiveBackend()
            ?: return Result.Error(Exception("No backend configured"))
        return backend.getSchedulers()
    }

    suspend fun getModels(): Result<List<String>> {
        val backend = getActiveBackend()
            ?: return Result.Error(Exception("No backend configured"))
        return backend.getModels()
    }

    fun generateImageWithProgress(params: ForgeGenerationParams): Flow<GenerationState> = flow {
        val config = settingsDataStore.getImageGenConfig()
        DebugLogger.log("ImageGen: activeBackend=${config.activeBackend}")
        val backend = getActiveBackend()
        if (backend == null) {
            DebugLogger.log("ImageGen: no backend found for ${config.activeBackend}")
            emit(GenerationState.Error("No image generation backend configured"))
            return@flow
        }

        if (params.conditioningReferences.isNotEmpty() && backend.type != ImageGenBackendType.COMFYUI) {
            emit(GenerationState.Error("Character reference conditioning requires ComfyUI"))
            return@flow
        }

        // Optional GPU coordination for shared 12GB VRAM.
        val prep = gpuCoordinator.prepareForImageGeneration(unloadOllama = false)
        if (prep is Result.Error) {
            emit(GenerationState.Error(prep.exception.message ?: "GPU busy"))
            return@flow
        }

        try {
            if (backend.type == ImageGenBackendType.COMFYUI && config.unloadDedicatedOllamaBeforeImage) {
                val unload = gpuCoordinator.unloadSelectedModel(settingsDataStore.getLlmConfig(), config.comfyuiUrl)
                if (unload is Result.Error) {
                    emit(GenerationState.Error(unload.exception.message ?: "Could not release Ollama GPU memory"))
                    return@flow
                }
            }
            val adjusted = params
            DebugLogger.log("ImageGen: dispatching to ${backend.type} (turbo=${ZImageTurboSupport.isTurbo(config.sdModel)})")
            backend.generate(adjusted).collect { state ->
                emit(state)
            }
        } finally {
            withContext(NonCancellable) { gpuCoordinator.releaseImageSlot() }
        }
    }

    suspend fun pendingJobs(): List<PendingImageJob> = withContext(kotlinx.coroutines.Dispatchers.IO) { imageJobStore.load() }

    fun recoverImage(job: PendingImageJob): Flow<GenerationState> = flow {
        val backend = getBackend(ImageGenBackendType.COMFYUI) as? ComfyUiBackend
        if (backend == null) {
            emit(GenerationState.Error("ComfyUI backend unavailable"))
            return@flow
        }
        val prep = gpuCoordinator.prepareForImageGeneration(unloadOllama = false)
        if (prep is Result.Error) {
            emit(GenerationState.Error(prep.exception.message ?: "Image generation busy"))
            return@flow
        }
        try {
            backend.recover(job).collect { emit(it) }
        } finally {
            withContext(NonCancellable) { gpuCoordinator.releaseImageSlot() }
        }
    }

    suspend fun interrupt(): Result<Unit> {
        val backend = getActiveBackend()
            ?: return Result.Error(Exception("No backend configured"))
        return backend.interrupt()
    }

    suspend fun setModel(model: String): Result<Unit> {
        val backend = getActiveBackend()
            ?: return Result.Error(Exception("No backend configured"))
        return backend.setModel(model)
    }
}

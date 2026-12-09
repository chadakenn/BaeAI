package com.pockettavern.app.data.repository

import com.pockettavern.app.data.local.ImageJobStore
import com.pockettavern.app.data.local.PendingImageJob
import com.pockettavern.app.data.local.SettingsDataStore
import com.pockettavern.app.data.remote.imagegen.GpuCoordinator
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
    private val turboSupport: ZImageTurboSupport,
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

    /**
     * Applies turbo-friendly sampling defaults when the selected checkpoint looks like Z-Image Turbo.
     * Existing SDXL models keep their configured steps/CFG.
     */
    suspend fun applyModelDefaults(params: ForgeGenerationParams): ForgeGenerationParams {
        val config = settingsDataStore.getImageGenConfig()
        val info = turboSupport.classify(config.sdModel)
        return if (info.isTurbo) {
            params.copy(
                steps = info.recommendedSteps,
                cfgScale = info.recommendedCfg
            )
        } else params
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

        // Optional GPU coordination for shared 12GB VRAM.
        val prep = gpuCoordinator.prepareForImageGeneration(unloadOllama = false)
        if (prep is Result.Error) {
            emit(GenerationState.Error(prep.exception.message ?: "GPU busy"))
            return@flow
        }

        try {
            val adjusted = params
            DebugLogger.log("ImageGen: dispatching to ${backend.type} (turbo=${turboSupport.classify(config.sdModel).isTurbo})")
            backend.generate(adjusted).collect { state ->
                // Persist prompt IDs when the backend surfaces them (future extension).
                // Current recovery relies on ImageJobStore entries created by callers that have the ID.
                emit(state)
            }
        } finally {
            withContext(NonCancellable) { gpuCoordinator.releaseImageSlot() }
        }
    }

    fun pendingJobs(): List<PendingImageJob> = imageJobStore.load()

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

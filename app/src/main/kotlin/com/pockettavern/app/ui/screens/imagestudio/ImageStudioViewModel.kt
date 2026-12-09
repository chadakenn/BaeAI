package com.pockettavern.app.ui.screens.imagestudio

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pockettavern.app.data.repository.ImageGenRepository
import com.pockettavern.app.domain.model.ForgeGenerationParams
import com.pockettavern.app.domain.model.GenerationState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject

data class ImageStudioUiState(
    val prompt: String = "",
    val negativePrompt: String = "blurry, low quality, distorted, deformed, bad anatomy",
    val useBaeIdentity: Boolean = false,
    val useSceneMemory: Boolean = false,
    val useAvatarReference: Boolean = false,
    val saveToGallery: Boolean = false,
    val width: Int = 512,
    val height: Int = 768,
    val steps: Int = 20,
    val cfg: Float = 7f,
    val sampler: String = "Euler",
    val seed: Int = -1,
    val isGenerating: Boolean = false,
    val progress: Float = 0f,
    val generatedImageBase64: String? = null,
    val errorMessage: String? = null,
    val statusMessage: String? = null
)

@HiltViewModel
class ImageStudioViewModel @Inject constructor(
    private val imageGenRepository: ImageGenRepository,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(ImageStudioUiState())
    val uiState: StateFlow<ImageStudioUiState> = _uiState.asStateFlow()

    private val baeIdentityPrompt =
        "adult woman, black hair with purple highlights, hazel-green eyes, tattoos, curvy figure, gothic/alternative styling, realistic skin, attractive adult appearance"

    fun updatePrompt(value: String) = _uiState.update { it.copy(prompt = value, errorMessage = null) }
    fun updateNegative(value: String) = _uiState.update { it.copy(negativePrompt = value) }
    fun setUseBaeIdentity(value: Boolean) = _uiState.update { it.copy(useBaeIdentity = value) }
    fun setUseSceneMemory(value: Boolean) = _uiState.update { it.copy(useSceneMemory = value) }
    fun setUseAvatarReference(value: Boolean) = _uiState.update { it.copy(useAvatarReference = value) }
    fun setSaveToGallery(value: Boolean) = _uiState.update { it.copy(saveToGallery = value) }
    fun setWidth(value: Int) = _uiState.update { it.copy(width = value.coerceIn(256, 2048)) }
    fun setHeight(value: Int) = _uiState.update { it.copy(height = value.coerceIn(256, 2048)) }
    fun setSteps(value: Int) = _uiState.update { it.copy(steps = value.coerceIn(1, 150)) }
    fun setCfg(value: Float) = _uiState.update { it.copy(cfg = value.coerceIn(1f, 30f)) }
    fun setSampler(value: String) = _uiState.update { it.copy(sampler = value) }
    fun setSeed(value: Int) = _uiState.update { it.copy(seed = value) }

    fun generate() {
        val state = _uiState.value
        if (state.prompt.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Enter a prompt first") }
            return
        }
        if (state.isGenerating) return

        viewModelScope.launch {
            _uiState.update { it.copy(isGenerating = true, errorMessage = null, statusMessage = null, progress = 0f) }

            val finalPrompt = buildPrompt(state)
            val params = ForgeGenerationParams(
                prompt = finalPrompt,
                negativePrompt = state.negativePrompt,
                width = state.width,
                height = state.height,
                steps = state.steps,
                cfgScale = state.cfg,
                sampler = state.sampler,
                seed = state.seed,
                sourceImageBase64 = if (state.useAvatarReference) loadAvatarReference() else null,
                denoisingStrength = if (state.useAvatarReference) 0.55f else 0.5f
            )

            if (state.useAvatarReference && params.sourceImageBase64 == null) {
                _uiState.update {
                    it.copy(
                        isGenerating = false,
                        errorMessage = "Avatar reference is not available. Disable the toggle or set a character avatar."
                    )
                }
                return@launch
            }

            imageGenRepository.generateImageWithProgress(params).collect { genState ->
                when (genState) {
                    is GenerationState.Starting -> _uiState.update { it.copy(statusMessage = "Starting…") }
                    is GenerationState.InProgress -> _uiState.update {
                        it.copy(progress = genState.progress, statusMessage = "Generating…")
                    }
                    is GenerationState.Complete -> {
                        val b64 = genState.imageBase64
                        _uiState.update {
                            it.copy(
                                isGenerating = false,
                                generatedImageBase64 = b64,
                                progress = 1f,
                                statusMessage = "Done"
                            )
                        }
                        if (state.saveToGallery) {
                            saveToGallery(b64)
                        }
                    }
                    is GenerationState.Error -> _uiState.update {
                        it.copy(isGenerating = false, errorMessage = genState.message)
                    }
                    else -> {}
                }
            }
        }
    }

    fun regenerate() {
        generate()
    }

    private fun buildPrompt(state: ImageStudioUiState): String {
        val parts = mutableListOf<String>()
        if (state.useBaeIdentity) {
            parts.add(baeIdentityPrompt)
        }
        parts.add(state.prompt.trim())
        if (state.useSceneMemory) {
            // Scene memory is owned by the chat scene painter today.
            // When enabled we append a stable cue so the user prompt still dominates.
            parts.add("consistent with current scene memory")
        }
        return parts.joinToString(", ")
    }

    private fun loadAvatarReference(): String? {
        // Placeholder: avatar reference is selected per-character in chat.
        // Return null so the UI fails closed (matches existing reference-mode tests).
        return null
    }

    private fun saveToGallery(base64: String) {
        try {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            val dir = File(context.filesDir, "image_studio_gallery").apply { mkdirs() }
            val file = File(dir, "studio_${System.currentTimeMillis()}.png")
            FileOutputStream(file).use { it.write(bytes) }
            _uiState.update { it.copy(statusMessage = "Saved to gallery") }
        } catch (e: Exception) {
            _uiState.update { it.copy(errorMessage = "Saved image but gallery write failed: ${e.message}") }
        }
    }

    fun clearError() = _uiState.update { it.copy(errorMessage = null) }
}

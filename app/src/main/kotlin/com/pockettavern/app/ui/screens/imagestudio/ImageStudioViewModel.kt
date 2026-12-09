package com.pockettavern.app.ui.screens.imagestudio

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pockettavern.app.data.repository.ImageGenRepository
import com.pockettavern.app.data.repository.IdentityRepository
import com.pockettavern.app.domain.model.IdentityProfile
import com.pockettavern.app.data.local.PendingImageJob
import com.pockettavern.app.domain.model.ForgeGenerationParams
import com.pockettavern.app.domain.model.GenerationState
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject

data class ImageStudioUiState(
    val prompt: String = "",
    val negativePrompt: String = "blurry, low quality, distorted, deformed, bad anatomy",
    val useBaeIdentity: Boolean = false,
    val profiles: List<IdentityProfile> = emptyList(),
    val selectedProfileId: String? = null,
    val savedImages: List<String> = emptyList(),
    val pendingJobs: List<PendingImageJob> = emptyList(),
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
    private val identityRepository: IdentityRepository,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(ImageStudioUiState())
    val uiState: StateFlow<ImageStudioUiState> = _uiState.asStateFlow()

    init { refreshGallery(); refreshPendingJobs(); refreshProfiles() }

    private val baeIdentityPrompt =
        "adult woman, black hair with purple highlights, hazel-green eyes, tattoos, curvy figure, gothic/alternative styling, realistic skin, attractive adult appearance"

    fun refreshProfiles() {
        viewModelScope.launch {
            try {
                val profiles = withContext(Dispatchers.IO) { identityRepository.listProfiles() }
                _uiState.update { old -> old.copy(profiles = profiles, selectedProfileId = old.selectedProfileId?.takeIf { id -> profiles.any { it.characterId == id } }) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { _uiState.update { it.copy(errorMessage = e.message ?: "Cannot load profiles") } }
        }
    }

    fun selectProfile(id: String?) {
        if (!_uiState.value.isGenerating) _uiState.update { it.copy(selectedProfileId = id) }
    }

    fun updatePrompt(value: String) = _uiState.update { it.copy(prompt = value, errorMessage = null) }
    fun updateNegative(value: String) = _uiState.update { it.copy(negativePrompt = value) }
    fun setUseBaeIdentity(value: Boolean) = _uiState.update { it.copy(useBaeIdentity = value) }
    fun setSaveToGallery(value: Boolean) = _uiState.update { it.copy(saveToGallery = value) }
    fun setWidth(value: Int) = _uiState.update { it.copy(width = value) }
    fun setHeight(value: Int) = _uiState.update { it.copy(height = value) }
    fun setSteps(value: Int) = _uiState.update { it.copy(steps = value) }
    fun setCfg(value: Float) = _uiState.update { it.copy(cfg = value) }
    fun setSampler(value: String) = _uiState.update { it.copy(sampler = value) }
    fun setSeed(value: Int) = _uiState.update { it.copy(seed = value) }

    fun generate() {
        val state = _uiState.value
        if (state.prompt.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Enter a prompt first") }
            return
        }
        if (state.isGenerating) return

        if (state.width !in 256..1536 || state.height !in 256..1536 || state.width % 8 != 0 || state.height % 8 != 0 || state.steps !in 1..100 || !state.cfg.isFinite() || state.cfg !in 1f..30f || state.seed < -1 || state.sampler.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Use dimensions 256–1536 in multiples of 8, steps 1–100, CFG 1–30, a sampler and seed -1 or greater.") }
            return
        }
        _uiState.update { it.copy(isGenerating = true, errorMessage = null, statusMessage = null, progress = 0f) }
        viewModelScope.launch {
            try {

            val profile = state.selectedProfileId?.let { id -> withContext(Dispatchers.IO) { requireNotNull(identityRepository.getProfile(id)) { "Reference profile no longer exists" } } }
            val references = profile?.let { withContext(Dispatchers.IO) { identityRepository.conditioningReferences(it.characterId) } }.orEmpty()
            val finalPrompt = listOfNotNull(profile?.appearance?.takeIf { it.isNotBlank() }, buildPrompt(state)).joinToString(", ")
            val params = ForgeGenerationParams(
                prompt = finalPrompt,
                negativePrompt = state.negativePrompt,
                width = state.width,
                height = state.height,
                steps = state.steps,
                cfgScale = state.cfg,
                sampler = state.sampler,
                seed = state.seed,
                conditioningReferences = references
            )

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
                        it.copy(errorMessage = genState.message, statusMessage = null)
                    }
                    else -> {}
                }
            }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Generation failed", statusMessage = null) }
            } finally {
                _uiState.update { it.copy(isGenerating = false) }
                refreshPendingJobs()
            }
        }
    }

    fun regenerate() {
        generate()
    }

    fun refreshPendingJobs() {
        viewModelScope.launch {
            try {
                val jobs = imageGenRepository.pendingJobs().sortedByDescending { it.submittedAt }
                _uiState.update { it.copy(pendingJobs = jobs) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = "Cannot read pending jobs: ${e.message}") }
            }
        }
    }

    fun recoverJob(job: PendingImageJob) {
        if (_uiState.value.isGenerating || job !in _uiState.value.pendingJobs) return
        _uiState.update { it.copy(isGenerating = true, errorMessage = null, statusMessage = "Recovering existing job…", progress = 0f) }
        viewModelScope.launch {
            try {
                imageGenRepository.recoverImage(job).collect { result ->
                    when (result) {
                        is GenerationState.Complete -> {
                            _uiState.update { it.copy(generatedImageBase64 = result.imageBase64, progress = 1f, statusMessage = "Recovered original image") }
                            // Save recovered results locally even when ordinary auto-save is off.
                            // A recovery never inserts the image into a conversation.
                            saveToGallery(result.imageBase64, requireSuccess = true)
                        }
                        is GenerationState.Error -> _uiState.update { it.copy(errorMessage = result.message, statusMessage = null) }
                        else -> {}
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                _uiState.update { it.copy(errorMessage = e.message ?: "Recovery failed", statusMessage = null) }
            } finally {
                _uiState.update { it.copy(isGenerating = false) }
                refreshPendingJobs()
            }
        }
    }

    private fun buildPrompt(state: ImageStudioUiState): String {
        val parts = mutableListOf<String>()
        if (state.useBaeIdentity) {
            parts.add(baeIdentityPrompt)
        }
        parts.add(state.prompt.trim())
        return parts.joinToString(", ")
    }

    private fun galleryDir(): File = File(context.filesDir, "image_studio_gallery").apply { mkdirs() }

    fun refreshGallery() {
        viewModelScope.launch {
            val images = withContext(Dispatchers.IO) {
                galleryDir().listFiles()?.filter { it.isFile && it.extension == "png" }
                    ?.sortedByDescending { it.lastModified() }?.map { it.absolutePath }.orEmpty()
            }
            _uiState.update { it.copy(savedImages = images) }
        }
    }

    fun saveCurrentImage() {
        val image = _uiState.value.generatedImageBase64 ?: return
        viewModelScope.launch { saveToGallery(image) }
    }

    private suspend fun saveToGallery(base64: String, requireSuccess: Boolean = false) {
        try {
            withContext(Dispatchers.IO) {
                val bytes = Base64.decode(base64, Base64.DEFAULT)
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    ?: error("Invalid image")
                val file = File(galleryDir(), "studio_${java.util.UUID.randomUUID()}.png")
                try {
                    FileOutputStream(file).use {
                        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }
                } catch (e: Exception) {
                    file.delete()
                    throw e
                } finally {
                    bitmap.recycle()
                }
            }
            _uiState.update { it.copy(statusMessage = "Saved to private Studio gallery") }
            refreshGallery()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _uiState.update { it.copy(errorMessage = "Gallery write failed: ${e.message}") }
            if (requireSuccess) throw e
        }
    }

    fun deleteSavedImage(path: String) {
        if (path !in _uiState.value.savedImages) return
        viewModelScope.launch {
            val deleted = withContext(Dispatchers.IO) {
                val file = File(path)
                file.parentFile == galleryDir() && file.delete()
            }
            if (!deleted) _uiState.update { it.copy(errorMessage = "Could not delete saved image") }
            refreshGallery()
        }
    }

    fun clearError() = _uiState.update { it.copy(errorMessage = null) }
}

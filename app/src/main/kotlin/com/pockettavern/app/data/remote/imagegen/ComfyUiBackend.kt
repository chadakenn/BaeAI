package com.pockettavern.app.data.remote.imagegen

import android.util.Base64
import com.pockettavern.app.data.local.SettingsDataStore
import com.pockettavern.app.data.local.ImageJobStore
import com.pockettavern.app.data.local.PendingImageJob
import com.pockettavern.app.domain.model.ForgeGenerationParams
import com.pockettavern.app.domain.model.GenerationState
import com.pockettavern.app.domain.model.ImageGenBackendType
import com.pockettavern.app.domain.model.ImageGenCapabilities
import com.pockettavern.app.domain.model.Result
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class ComfyUiBackend(
    private val httpClient: OkHttpClient,
    private val settingsDataStore: SettingsDataStore,
    private val imageJobStore: ImageJobStore
) : ImageGenBackend {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override val type = ImageGenBackendType.COMFYUI

    override val capabilities = ImageGenCapabilities(
        supportsSamplers = true,
        supportsModels = true,
        supportsImg2Img = true,
        supportsSteps = true,
        supportsCfgScale = true,
        supportsSeed = true,
        supportsNegativePrompt = true,
        supportsResolutionPresets = true,
        supportsProgress = true,
        requiresUrl = true
    )

    private suspend fun getBaseUrl(): String {
        val config = settingsDataStore.getImageGenConfig()
        return config.comfyuiUrl.trim().trimEnd('/')
    }

    override suspend fun testConnection(): Result<Boolean> {
        return try {
            val baseUrl = getBaseUrl()
            if (baseUrl.isBlank()) return Result.Error(Exception("No ComfyUI URL configured"))
            val request = Request.Builder().url("$baseUrl/system_stats").get().build()
            withContext(Dispatchers.IO) {
                httpClient.newCall(request).execute().use { response ->
                    if (response.isSuccessful) Result.Success(true)
                    else Result.Error(Exception("HTTP ${response.code}"))
                }
            }
        } catch (e: Exception) {
            Result.Error(Exception("Connection failed: ${e.message}", e))
        }
    }

    override suspend fun getSamplers(): Result<List<String>> {
        return try {
            val baseUrl = getBaseUrl()
            val request = Request.Builder().url("$baseUrl/object_info/KSampler").get().build()
            val body = withContext(Dispatchers.IO) {
                httpClient.newCall(request).execute().use { it.body?.string() }
            } ?: return Result.Success(emptyList())

            val root = json.parseToJsonElement(body).jsonObject
            val samplerNames = root["KSampler"]?.jsonObject
                ?.get("input")?.jsonObject
                ?.get("required")?.jsonObject
                ?.get("sampler_name")?.jsonArray
                ?.firstOrNull()?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?: emptyList()
            Result.Success(samplerNames)
        } catch (e: Exception) {
            Result.Success(listOf("euler", "euler_ancestral", "dpmpp_2m", "dpmpp_sde", "ddim", "uni_pc"))
        }
    }

    override suspend fun getSchedulers(): Result<List<String>> {
        return try {
            val baseUrl = getBaseUrl()
            val request = Request.Builder().url("$baseUrl/object_info/KSampler").get().build()
            val body = withContext(Dispatchers.IO) {
                httpClient.newCall(request).execute().use { it.body?.string() }
            } ?: return Result.Success(emptyList())

            val root = json.parseToJsonElement(body).jsonObject
            val schedulerNames = root["KSampler"]?.jsonObject
                ?.get("input")?.jsonObject
                ?.get("required")?.jsonObject
                ?.get("scheduler")?.jsonArray
                ?.firstOrNull()?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?: emptyList()
            Result.Success(schedulerNames)
        } catch (e: Exception) {
            Result.Success(listOf("normal", "karras", "exponential", "sgm_uniform"))
        }
    }

    // Retry only safe reads, never resubmit a prompt after an ambiguous POST failure.
    private suspend fun readWithRetry(request: Request): ByteArray {
        var lastError: IOException? = null
        repeat(5) { attempt ->
            try {
                return withContext(Dispatchers.IO) {
                    httpClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            if (response.code == 408 || response.code == 429 || response.code in 500..599) {
                                throw IOException("HTTP ${response.code}")
                            }
                            error("HTTP ${response.code} for ${request.url.encodedPath}")
                        }
                        response.body?.bytes() ?: throw IOException("Empty response")
                    }
                }
            } catch (e: IOException) {
                lastError = e
                if (attempt < 4) delay(1000L shl attempt)
            }
        }
        throw lastError ?: IOException("Request failed")
    }

    override suspend fun getModels(): Result<List<String>> {
        return try {
            val baseUrl = getBaseUrl()
            val request = Request.Builder().url("$baseUrl/object_info/CheckpointLoaderSimple").get().build()
            val root = json.parseToJsonElement(readWithRetry(request).decodeToString()).jsonObject
            val models = root["CheckpointLoaderSimple"]?.jsonObject
                ?.get("input")?.jsonObject
                ?.get("required")?.jsonObject
                ?.get("ckpt_name")?.jsonArray
                ?.firstOrNull()?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                ?: error("ComfyUI did not return a checkpoint list")
            val turboModels = try {
                ZImageTurboSupport.availableModels(fetchObjectInfo(baseUrl))
            } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
            Result.Success(models + turboModels)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Error(Exception("Could not fetch ComfyUI checkpoints: ${e.message}", e))
        }
    }

    private suspend fun fetchObjectInfo(baseUrl: String): JsonObject {
        val request = Request.Builder().url("$baseUrl/object_info").get().build()
        return json.parseToJsonElement(readWithRetry(request).decodeToString()).jsonObject
    }

    // Upload only when the user explicitly enables reference-based generation.
    // The standard ComfyUI input directory retains uploaded files on the selected server.
    private suspend fun uploadReference(baseUrl: String, base64: String, compact: Boolean = false): String {
        require(base64.length <= 12 * 1024 * 1024) { "Reference image is too large" }
        val bytes = Base64.decode(base64, Base64.DEFAULT)
        require(bytes.size in 8..(8 * 1024 * 1024)) { "Invalid reference size" }
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096 &&
            bounds.outMimeType == "image/png") { "Reference must be a PNG up to 4096 pixels per side" }
        // IP-Adapter uses image features, not the full-resolution source latent.
        // Preserve the original local file and the existing img2img PNG path.
        val uploadBytes = if (compact) withContext(Dispatchers.Default) {
            val original = requireNotNull(android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            var scaled = original
            try {
                val longest = maxOf(original.width, original.height)
                if (longest > 1024) {
                    val ratio = 1024.0 / longest
                    scaled = android.graphics.Bitmap.createScaledBitmap(original,
                        (original.width * ratio).toInt().coerceAtLeast(1),
                        (original.height * ratio).toInt().coerceAtLeast(1), true)
                }
                java.io.ByteArrayOutputStream().use { out ->
                    check(scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out))
                    out.toByteArray()
                }
            } finally {
                if (scaled !== original) scaled.recycle()
                original.recycle()
            }
        } else bytes
        val requiredNodes = if (compact) listOf("LoadImage") else listOf("LoadImage", "ImageScale", "VAEEncode")
        for (node in requiredNodes) {
            val request = Request.Builder().url("$baseUrl/object_info/$node").get().build()
            val info = json.parseToJsonElement(readWithRetry(request).decodeToString()).jsonObject
            require(info.containsKey(node)) { "ComfyUI is missing required reference node: $node" }
        }
        val extension = if (compact) "jpg" else "png"
        val mediaType = if (compact) "image/jpeg" else "image/png"
        val name = "bae_reference_${UUID.randomUUID()}.$extension"
        val multipart = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("image", name, uploadBytes.toRequestBody(mediaType.toMediaType()))
            .addFormDataPart("type", "input")
            .addFormDataPart("overwrite", "true")
            .build()
        val request = Request.Builder().url("$baseUrl/upload/image").post(multipart).build()
        val uploadClient = httpClient.newBuilder()
            .apply { interceptors().removeAll { it is okhttp3.logging.HttpLoggingInterceptor } }
            .retryOnConnectionFailure(false)
            .writeTimeout(120, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(180, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        // Retry the same bytes to the same unique input filename only.
        // Never retry the /prompt POST.
        var lastError: IOException? = null
        repeat(3) { attempt ->
            try {
                val body = withContext(Dispatchers.IO) {
                    uploadClient.newCall(request).execute().use { response ->
                        if (response.code == 408 || response.code == 429 || response.code in 500..599) {
                            throw IOException("Reference upload failed: HTTP ${response.code}")
                        }
                        check(response.isSuccessful) { "Reference upload failed: HTTP ${response.code}" }
                        response.body?.string() ?: throw IOException("Missing reference upload response")
                    }
                }
                val uploaded = json.parseToJsonElement(body).jsonObject
                val filename = uploaded["name"]?.jsonPrimitive?.contentOrNull
                    ?: error("Reference upload returned no filename")
                val folder = uploaded["subfolder"]?.jsonPrimitive?.contentOrNull.orEmpty()
                require(filename == name && folder.isEmpty()) { "Unexpected reference upload path" }
                return filename
            } catch (e: IOException) {
                lastError = e
                if (attempt < 2) delay(1000L shl attempt)
            }
        }
        throw IOException("Reference upload failed after three attempts (${uploadBytes.size} bytes): ${lastError?.message}", lastError)
    }

    override fun generate(params: ForgeGenerationParams): Flow<GenerationState> = flow {
        emit(GenerationState.Starting)
        var promptId: String? = null
        var stage = "Submitting image request"
        try {
            val baseUrl = getBaseUrl()
            require(baseUrl.isNotBlank()) { "No ComfyUI URL configured" }
            val config = settingsDataStore.getImageGenConfig()
            require(config.sdModel.isNotBlank()) {
                "Select a ComfyUI checkpoint in Image Generation settings first"
            }
            val seed = if (params.seed == -1) (0..Int.MAX_VALUE).random().toLong() else params.seed.toLong()
            val isTurbo = ZImageTurboSupport.isTurbo(config.sdModel)
            require(params.conditioningReferences.size <= 3) { "Up to three active reference images are supported" }
            require(params.conditioningReferences.isEmpty() || (!isTurbo && params.sourceImageBase64 == null)) { "IP-Adapter requires a compatible SDXL checkpoint in text-to-image mode" }
            val identityInfo = if (params.conditioningReferences.isNotEmpty()) fetchObjectInfo(baseUrl).also {
                IdentityEngine.validate(it, params.conditioningReferences.map { ref -> ref.kind })
            } else null
            require(!isTurbo || params.sourceImageBase64 == null) {
                "Reference image generation is not yet supported by the Z-Image Turbo workflow"
            }
            val reference = params.sourceImageBase64?.let {
                stage = "Preparing reference image"
                uploadReference(baseUrl, it)
            }
            stage = "Submitting image request"
            val workflow = if (isTurbo) {
                ZImageTurboSupport.buildWorkflow(fetchObjectInfo(baseUrl), config.sdModel, params.prompt, params.width, params.height, seed)
            } else buildDefaultWorkflow(
                prompt = params.prompt,
                negativePrompt = params.negativePrompt,
                width = params.width,
                height = params.height,
                steps = params.steps,
                cfgScale = params.cfgScale,
                sampler = params.sampler.lowercase().replace(" ", "_"),
                checkpoint = config.sdModel,
                seed = seed,
                reference = reference,
                denoise = params.denoisingStrength.coerceIn(0.05f, 0.95f)
            )
            var graph = json.parseToJsonElement(workflow).jsonObject
            if (identityInfo != null) {
                stage = "Uploading selected character references"
                val references = params.conditioningReferences.map {
                    IdentityEngine.Reference(uploadReference(baseUrl, it.imageBase64, compact = true), it.kind, it.strength)
                }
                graph = IdentityEngine.apply(identityInfo, graph, references)
            }
            stage = "Submitting image request"
            val payload = buildJsonObject { put("prompt", graph) }
            val request = Request.Builder()
                .url("$baseUrl/prompt")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            val responseBody = withContext(Dispatchers.IO) {
                httpClient.newBuilder().retryOnConnectionFailure(false).build()
                    .newCall(request).execute().use { response ->
                        val body = response.body?.string().orEmpty()
                        check(response.isSuccessful) { "HTTP ${response.code}: ${body.take(500)}" }
                        body
                    }
            }
            val jobId = json.parseToJsonElement(responseBody).jsonObject["prompt_id"]
                ?.jsonPrimitive?.contentOrNull ?: error("No prompt_id returned")
            promptId = jobId
            val pending = PendingImageJob(promptId = jobId, baseUrl = baseUrl)
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { imageJobStore.save(pending) }
            stage = "Recovering generation result"
            deliverJob(pending) { emit(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val job = promptId?.let { " (job $it)" }.orEmpty()
            emit(GenerationState.Error("$stage$job: ${e.message ?: "Generation failed"}"))
        }
    }

    private class TerminalImageJobException(message: String) : IOException(message)

    private suspend fun deliverJob(job: PendingImageJob, deliver: suspend (GenerationState) -> Unit) {
        val image = try {
            awaitImage(job.baseUrl, job.promptId)
        } catch (e: TerminalImageJobException) {
            withContext(Dispatchers.IO) { imageJobStore.remove(job.promptId, job.baseUrl) }
            throw e
        }
        deliver(GenerationState.Complete(imageBase64 = image))
        withContext(Dispatchers.IO) { imageJobStore.remove(job.promptId, job.baseUrl) }
    }

    /** Explicit recovery returns an image to the requesting screen, never to an arbitrary chat. */
    fun recover(job: PendingImageJob): Flow<GenerationState> = flow {
        emit(GenerationState.Starting)
        try {
            require(job.baseUrl == getBaseUrl()) { "Restore the original ComfyUI server URL first" }
            require(withContext(Dispatchers.IO) { imageJobStore.load().any { it.promptId == job.promptId && it.baseUrl == job.baseUrl } }) {
                "This image job is no longer pending"
            }
            deliverJob(job) { emit(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emit(GenerationState.Error("Recovery failed for ${job.promptId}: ${e.message}"))
        }
    }

    private suspend fun awaitImage(baseUrl: String, jobId: String): String {
            val startedAt = android.os.SystemClock.elapsedRealtime()
            while (android.os.SystemClock.elapsedRealtime() - startedAt < 600_000L) {
                delay(1500)
                val historyReq = Request.Builder().url("$baseUrl/history/$jobId").get().build()
                val history = try {
                    json.parseToJsonElement(readWithRetry(historyReq).decodeToString()).jsonObject
                } catch (e: IOException) {
                    // The server can continue rendering while the phone loses its connection.
                    // Keep polling the same job rather than submitting a duplicate.
                    continue
                }
                val job = history[jobId]?.jsonObject ?: continue
                val status = job["status"]?.jsonObject
                val statusName = status?.get("status_str")?.jsonPrimitive?.contentOrNull
                if (statusName == "error") {
                    throw TerminalImageJobException("ComfyUI execution failed: ${status?.get("messages").toString().take(500)}")
                }
                val images = job["outputs"]?.jsonObject?.get("9")?.jsonObject?.get("images")?.jsonArray
                val firstImage = images?.firstOrNull()?.jsonObject
                if (firstImage == null) {
                    if (status?.get("completed")?.jsonPrimitive?.booleanOrNull == true) {
                        throw TerminalImageJobException("ComfyUI completed without an image")
                    }
                    continue
                }
                val filename = firstImage["filename"]?.jsonPrimitive?.contentOrNull
                    ?: error("ComfyUI output filename missing")
                val subfolder = firstImage["subfolder"]?.jsonPrimitive?.contentOrNull ?: ""
                val imageType = firstImage["type"]?.jsonPrimitive?.contentOrNull ?: "output"
                val imageUrl = "$baseUrl/view".toHttpUrl().newBuilder()
                    .addQueryParameter("filename", filename)
                    .addQueryParameter("subfolder", subfolder)
                    .addQueryParameter("type", imageType)
                    .build()
                val bytes = readWithRetry(Request.Builder().url(imageUrl).get().build())
                check(bytes.isNotEmpty()) { "Empty image response" }
                return Base64.encodeToString(bytes, Base64.NO_WRAP)
            }
            error("Timed out waiting for ComfyUI; the job may still finish on the server")
    }

    override suspend fun interrupt(): Result<Unit> {
        return try {
            val baseUrl = getBaseUrl()
            val request = Request.Builder()
                .url("$baseUrl/interrupt")
                .post("".toRequestBody("application/json".toMediaType()))
                .build()
            withContext(Dispatchers.IO) {
                httpClient.newCall(request).execute().close()
            }
            Result.Success(Unit)
        } catch (e: Exception) {
            Result.Error(Exception("Failed to interrupt: ${e.message}", e))
        }
    }

    private fun buildDefaultWorkflow(
        prompt: String,
        negativePrompt: String,
        width: Int,
        height: Int,
        steps: Int,
        cfgScale: Float,
        sampler: String,
        checkpoint: String,
        seed: Long,
        reference: String? = null,
        denoise: Float = 0.55f
    ): String {
        // Minimal ComfyUI workflow: CheckpointLoader → KSampler → VAEDecode → SaveImage
        val escapedPrompt = JsonPrimitive(prompt).toString()
        val escapedNeg = JsonPrimitive(negativePrompt).toString()
        val escapedCheckpoint = JsonPrimitive(checkpoint).toString()
        val escapedSampler = JsonPrimitive(sampler).toString()
        val latentNodes = if (reference == null) """
            "5": {
                "class_type": "EmptyLatentImage",
                "inputs": {"width": $width, "height": $height, "batch_size": 1}
            }
        """.trimIndent() else """
            "10": {
                "class_type": "LoadImage",
                "inputs": {"image": ${JsonPrimitive(reference)}}
            },
            "11": {
                "class_type": "ImageScale",
                "inputs": {"image": ["10", 0], "upscale_method": "lanczos",
                    "width": $width, "height": $height, "crop": "center"}
            },
            "5": {
                "class_type": "VAEEncode",
                "inputs": {"pixels": ["11", 0], "vae": ["4", 2]}
            }
        """.trimIndent()
        val effectiveDenoise = if (reference == null) 1f else denoise
        return """
        {
            "3": {
                "class_type": "KSampler",
                "inputs": {
                    "seed": $seed,
                    "steps": $steps,
                    "cfg": $cfgScale,
                    "sampler_name": $escapedSampler,
                    "scheduler": "normal",
                    "denoise": $effectiveDenoise,
                    "model": ["4", 0],
                    "positive": ["6", 0],
                    "negative": ["7", 0],
                    "latent_image": ["5", 0]
                }
            },
            "4": {
                "class_type": "CheckpointLoaderSimple",
                "inputs": {
                    "ckpt_name": $escapedCheckpoint
                }
            },
            $latentNodes,
            "6": {
                "class_type": "CLIPTextEncode",
                "inputs": {
                    "text": $escapedPrompt,
                    "clip": ["4", 1]
                }
            },
            "7": {
                "class_type": "CLIPTextEncode",
                "inputs": {
                    "text": $escapedNeg,
                    "clip": ["4", 1]
                }
            },
            "8": {
                "class_type": "VAEDecode",
                "inputs": {
                    "samples": ["3", 0],
                    "vae": ["4", 2]
                }
            },
            "9": {
                "class_type": "SaveImage",
                "inputs": {
                    "filename_prefix": "BaeAI",
                    "images": ["8", 0]
                }
            }
        }
        """.trimIndent()
    }
}

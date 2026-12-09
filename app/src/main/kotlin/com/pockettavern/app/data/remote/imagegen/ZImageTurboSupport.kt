package com.pockettavern.app.data.remote.imagegen

import com.pockettavern.app.data.local.SettingsDataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

data class TurboModelInfo(
    val name: String,
    val isTurbo: Boolean,
    val recommendedSteps: Int = 8,
    val recommendedCfg: Float = 1.0f,
    val recommendedSampler: String = "euler"
)

data class ComfyDiscovery(
    val checkpoints: List<String> = emptyList(),
    val textEncoders: List<String> = emptyList(),
    val vaes: List<String> = emptyList(),
    val hasTurboNodes: Boolean = false,
    val missing: List<String> = emptyList()
)

@Singleton
class ZImageTurboSupport @Inject constructor(
    private val httpClient: OkHttpClient,
    private val settingsDataStore: SettingsDataStore
) {
    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun baseUrl(): String =
        settingsDataStore.getImageGenConfig().comfyuiUrl.trim().trimEnd('/')

    suspend fun discover(): ComfyDiscovery {
        val url = baseUrl()
        if (url.isBlank()) return ComfyDiscovery(missing = listOf("ComfyUI URL not configured"))

        val checkpoints = fetchList(url, "CheckpointLoaderSimple", "ckpt_name")
        val encoders = fetchList(url, "CLIPLoader", "clip_name")
        val vaes = fetchList(url, "VAELoader", "vae_name")

        val turboNodes = listOf("ZImageTurbo", "FluxGuidance", "ModelSamplingFlux")
        val present = turboNodes.filter { nodeExists(url, it) }
        val missing = turboNodes.filter { it !in present }

        return ComfyDiscovery(
            checkpoints = checkpoints,
            textEncoders = encoders,
            vaes = vaes,
            hasTurboNodes = present.isNotEmpty(),
            missing = missing
        )
    }

    fun classify(name: String): TurboModelInfo {
        val lower = name.lowercase()
        val turbo = lower.contains("zimage") || lower.contains("z-image") || lower.contains("z_image")
        return TurboModelInfo(
            name = name,
            isTurbo = turbo,
            recommendedSteps = if (turbo) 8 else 20,
            recommendedCfg = if (turbo) 1.0f else 7f,
            recommendedSampler = if (turbo) "euler" else "euler"
        )
    }

    fun buildTurboWorkflow(
        prompt: String,
        negative: String,
        width: Int,
        height: Int,
        steps: Int,
        cfg: Float,
        sampler: String,
        checkpoint: String,
        seed: Long
    ): String {
        val p = kotlinx.serialization.json.JsonPrimitive(prompt).toString()
        val n = kotlinx.serialization.json.JsonPrimitive(negative).toString()
        val c = kotlinx.serialization.json.JsonPrimitive(checkpoint).toString()
        val s = kotlinx.serialization.json.JsonPrimitive(sampler).toString()
        // Turbo-friendly defaults: low steps, low cfg. Falls back to standard nodes if specialized ones are absent.
        return """
        {
            "4": {"class_type": "CheckpointLoaderSimple", "inputs": {"ckpt_name": $c}},
            "5": {"class_type": "EmptyLatentImage", "inputs": {"width": $width, "height": $height, "batch_size": 1}},
            "6": {"class_type": "CLIPTextEncode", "inputs": {"text": $p, "clip": ["4", 1]}},
            "7": {"class_type": "CLIPTextEncode", "inputs": {"text": $n, "clip": ["4", 1]}},
            "3": {
                "class_type": "KSampler",
                "inputs": {
                    "seed": $seed,
                    "steps": $steps,
                    "cfg": $cfg,
                    "sampler_name": $s,
                    "scheduler": "normal",
                    "denoise": 1.0,
                    "model": ["4", 0],
                    "positive": ["6", 0],
                    "negative": ["7", 0],
                    "latent_image": ["5", 0]
                }
            },
            "8": {"class_type": "VAEDecode", "inputs": {"samples": ["3", 0], "vae": ["4", 2]}},
            "9": {"class_type": "SaveImage", "inputs": {"filename_prefix": "BaeAI_Turbo", "images": ["8", 0]}}
        }
        """.trimIndent()
    }

    private suspend fun fetchList(base: String, node: String, field: String): List<String> = try {
        val req = Request.Builder().url("$base/object_info/$node").get().build()
        val body = withContext(Dispatchers.IO) { httpClient.newCall(req).execute().use { it.body?.string() } } ?: ""
        json.parseToJsonElement(body).jsonObject[node]?.jsonObject
            ?.get("input")?.jsonObject
            ?.get("required")?.jsonObject
            ?.get(field)?.jsonArray
            ?.firstOrNull()?.jsonArray
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }
            ?: emptyList()
    } catch (_: Exception) {
        emptyList()
    }

    private suspend fun nodeExists(base: String, node: String): Boolean = try {
        val req = Request.Builder().url("$base/object_info/$node").get().build()
        val body = withContext(Dispatchers.IO) { httpClient.newCall(req).execute().use { it.body?.string() } } ?: ""
        json.parseToJsonElement(body).jsonObject.containsKey(node)
    } catch (_: Exception) {
        false
    }
}

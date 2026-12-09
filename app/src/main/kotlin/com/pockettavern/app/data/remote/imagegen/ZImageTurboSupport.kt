package com.pockettavern.app.data.remote.imagegen

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Split-weight Z-Image Turbo workflow based on the official ComfyUI template. */
object ZImageTurboSupport {
    const val PREFIX = "Z-Image Turbo: "
    private val requiredNodes = listOf(
        "UNETLoader", "CLIPLoader", "VAELoader", "CLIPTextEncode",
        "ConditioningZeroOut", "ModelSamplingAuraFlow", "EmptySD3LatentImage",
        "KSampler", "VAEDecode", "SaveImage"
    )

    fun isTurbo(name: String): Boolean = name.startsWith(PREFIX)

    private fun options(info: JsonObject, node: String, field: String): List<String> =
        info[node]?.jsonObject?.get("input")?.jsonObject?.get("required")?.jsonObject
            ?.get(field)?.jsonArray?.firstOrNull()?.jsonArray
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()

    private fun isTurboWeight(name: String): Boolean =
        name.lowercase().replace("-", "_").replace(" ", "_").contains("z_image_turbo")

    fun availableModels(info: JsonObject): List<String> {
        if (requiredNodes.any { !info.containsKey(it) }) return emptyList()
        if ("lumina2" !in options(info, "CLIPLoader", "type")) return emptyList()
        if (encoder(info) == null || vae(info) == null) return emptyList()
        return options(info, "UNETLoader", "unet_name").filter(::isTurboWeight).map { PREFIX + it }
    }

    private fun encoder(info: JsonObject): String? =
        options(info, "CLIPLoader", "clip_name").firstOrNull { it.substringAfterLast('/') == "qwen_3_4b.safetensors" }

    private fun vae(info: JsonObject): String? =
        options(info, "VAELoader", "vae_name").firstOrNull { it.substringAfterLast('/') == "ae.safetensors" }

    fun buildWorkflow(info: JsonObject, selected: String, prompt: String, width: Int, height: Int, seed: Long): String {
        require(selected in availableModels(info)) {
            "Z-Image Turbo needs the official split diffusion model, qwen_3_4b.safetensors, ae.safetensors and all template nodes. Fetch models again after installing them."
        }
        require(width % 16 == 0 && height % 16 == 0) { "Z-Image Turbo dimensions must be multiples of 16" }
        val unet = JsonPrimitive(selected.removePrefix(PREFIX))
        val clip = JsonPrimitive(requireNotNull(encoder(info)))
        val vae = JsonPrimitive(requireNotNull(vae(info)))
        val p = JsonPrimitive(prompt)
        return """
        {
          "28":{"class_type":"UNETLoader","inputs":{"unet_name":$unet,"weight_dtype":"default"}},
          "30":{"class_type":"CLIPLoader","inputs":{"clip_name":$clip,"type":"lumina2","device":"default"}},
          "29":{"class_type":"VAELoader","inputs":{"vae_name":$vae}},
          "27":{"class_type":"CLIPTextEncode","inputs":{"text":$p,"clip":["30",0]}},
          "33":{"class_type":"ConditioningZeroOut","inputs":{"conditioning":["27",0]}},
          "11":{"class_type":"ModelSamplingAuraFlow","inputs":{"model":["28",0],"shift":3}},
          "13":{"class_type":"EmptySD3LatentImage","inputs":{"width":$width,"height":$height,"batch_size":1}},
          "3":{"class_type":"KSampler","inputs":{"seed":$seed,"steps":8,"cfg":1.0,"sampler_name":"res_multistep","scheduler":"simple","denoise":1.0,"model":["11",0],"positive":["27",0],"negative":["33",0],"latent_image":["13",0]}},
          "8":{"class_type":"VAEDecode","inputs":{"samples":["3",0],"vae":["29",0]}},
          "9":{"class_type":"SaveImage","inputs":{"filename_prefix":"BaeAI_Turbo","images":["8",0]}}
        }
        """.trimIndent()
    }
}

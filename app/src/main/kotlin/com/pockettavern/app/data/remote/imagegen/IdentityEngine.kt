package com.pockettavern.app.data.remote.imagegen

import com.pockettavern.app.domain.model.ReferenceKind
import kotlinx.serialization.json.*

/** Explicit IP-Adapter Plus graph; no silent img2img fallback. */
object IdentityEngine {
    data class Reference(val filename: String, val kind: ReferenceKind, val strength: Float)
    private fun options(info: JsonObject, node: String, field: String): List<String> =
        info[node]?.jsonObject?.get("input")?.jsonObject?.get("required")?.jsonObject
            ?.get(field)?.jsonArray?.firstOrNull()?.jsonArray
            ?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()

    fun validate(info: JsonObject, kinds: List<ReferenceKind>) {
        val nodes = listOf("IPAdapterModelLoader", "CLIPVisionLoader", "IPAdapterAdvanced", "LoadImage")
        require(nodes.all { info.containsKey(it) }) {
            "Install ComfyUI_IPAdapter_plus and restart ComfyUI. Missing: " + nodes.filterNot { info.containsKey(it) }.joinToString()
        }
        clipModel(info)
        kinds.distinct().forEach { adapterModel(info, it) }
        require("linear" in options(info, "IPAdapterAdvanced", "weight_type") &&
            "concat" in options(info, "IPAdapterAdvanced", "combine_embeds") &&
            "V only" in options(info, "IPAdapterAdvanced", "embeds_scaling")) {
            "Unsupported IPAdapterAdvanced node version"
        }
    }

    private fun clipModel(info: JsonObject): String =
        options(info, "CLIPVisionLoader", "clip_name").firstOrNull {
            it.substringAfterLast('/') == "CLIP-ViT-H-14-laion2B-s32B-b79K.safetensors"
        } ?: error("Missing CLIP-ViT-H-14-laion2B-s32B-b79K.safetensors in clip_vision")

    private fun adapterModel(info: JsonObject, kind: ReferenceKind): String {
        val filename = if (kind == ReferenceKind.FACE) "ip-adapter-plus-face_sdxl_vit-h.safetensors"
            else "ip-adapter-plus_sdxl_vit-h.safetensors"
        return options(info, "IPAdapterModelLoader", "ipadapter_file")
            .firstOrNull { it.substringAfterLast('/') == filename }
            ?: error("Missing $filename in models/ipadapter")
    }

    fun apply(info: JsonObject, graph: JsonObject, references: List<Reference>): JsonObject {
        require(references.size in 1..3) { "Select one to three reference photos" }
        require(references.all { it.strength.isFinite() && it.strength in 0.05f..1f })
        validate(info, references.map { it.kind })
        val nodes = graph.toMutableMap()
        fun link(id: String, index: Int = 0) = JsonArray(listOf(JsonPrimitive(id), JsonPrimitive(index)))
        fun node(id: String, type: String, inputs: JsonObject) {
            require(id !in nodes)
            nodes[id] = buildJsonObject { put("class_type", type); put("inputs", inputs) }
        }
        node("100", "CLIPVisionLoader", buildJsonObject { put("clip_name", clipModel(info)) })
        var model = link("4")
        references.forEachIndexed { index, reference ->
            val loader = (101 + index * 3).toString()
            val image = (102 + index * 3).toString()
            val apply = (103 + index * 3).toString()
            node(loader, "IPAdapterModelLoader", buildJsonObject { put("ipadapter_file", adapterModel(info, reference.kind)) })
            node(image, "LoadImage", buildJsonObject { put("image", reference.filename) })
            node(apply, "IPAdapterAdvanced", buildJsonObject {
                put("model", model); put("ipadapter", link(loader)); put("image", link(image))
                put("clip_vision", link("100")); put("weight", reference.strength)
                put("weight_type", "linear"); put("combine_embeds", "concat")
                put("start_at", 0.0); put("end_at", 1.0); put("embeds_scaling", "V only")
            })
            model = link(apply)
        }
        val sampler = requireNotNull(nodes["3"]).jsonObject
        val inputs = requireNotNull(sampler["inputs"]).jsonObject.toMutableMap()
        inputs["model"] = model
        nodes["3"] = JsonObject(sampler.toMutableMap().apply { put("inputs", JsonObject(inputs)) })
        return JsonObject(nodes)
    }
}

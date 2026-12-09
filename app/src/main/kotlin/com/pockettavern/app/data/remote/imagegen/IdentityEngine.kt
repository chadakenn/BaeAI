package com.pockettavern.app.data.remote.imagegen

import com.pockettavern.app.data.local.SettingsDataStore
import com.pockettavern.app.domain.model.IdentityCapabilities
import com.pockettavern.app.domain.model.IdentityProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class IdentityEngine @Inject constructor(
    private val httpClient: OkHttpClient,
    private val settingsDataStore: SettingsDataStore
) {
    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun getBaseUrl(): String {
        return settingsDataStore.getImageGenConfig().comfyuiUrl.trim().trimEnd('/')
    }

    suspend fun discoverCapabilities(): IdentityCapabilities {
        val baseUrl = getBaseUrl()
        if (baseUrl.isBlank()) {
            return IdentityCapabilities(missingNodes = listOf("ComfyUI URL not configured"))
        }

        val required = mapOf(
            "IPAdapterApply" to "supportsIpAdapter",
            "IPAdapterAdvanced" to "supportsIpAdapter",
            "InstantIDModelLoader" to "supportsInstantId",
            "InstantIDApply" to "supportsInstantId",
            "PuLIDApply" to "supportsPulid"
        )

        val present = mutableSetOf<String>()
        val missing = mutableListOf<String>()

        for ((node, _) in required) {
            val exists = try {
                val request = Request.Builder().url("$baseUrl/object_info/$node").get().build()
                val body = withContext(Dispatchers.IO) {
                    httpClient.newCall(request).execute().use { it.body?.string() }
                } ?: ""
                json.parseToJsonElement(body).jsonObject.containsKey(node)
            } catch (_: Exception) {
                false
            }
            if (exists) present.add(node) else missing.add(node)
        }

        return IdentityCapabilities(
            supportsIpAdapter = present.any { it.startsWith("IPAdapter") },
            supportsInstantId = present.any { it.contains("InstantID") },
            supportsPulid = present.any { it.contains("PuLID") },
            missingNodes = missing,
            missingModels = emptyList() // model files are checked server-side; report via UI if needed
        )
    }

    fun validateProfile(profile: IdentityProfile, caps: IdentityCapabilities): String? {
        if (profile.references.isEmpty()) return "Identity profile has no reference images"
        if (!caps.hasAnyIdentityConditioning) {
            return "No identity-conditioning nodes detected. Install IP-Adapter, InstantID or PuLID custom nodes and their models, then retry. Missing: ${caps.missingNodes.joinToString()}"
        }
        return null
    }
}

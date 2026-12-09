package com.pockettavern.app.data.repository

import android.content.Context
import com.pockettavern.app.domain.model.CharacterReference
import com.pockettavern.app.domain.model.IdentityProfile
import com.pockettavern.app.domain.model.ReferenceKind
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class IdentityRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    private val root = File(context.filesDir, "identity_profiles").apply { mkdirs() }

    fun listProfiles(): List<IdentityProfile> {
        return root.listFiles { f -> f.extension == "json" }?.mapNotNull { file ->
            runCatching { json.decodeFromString<IdentityProfile>(file.readText()) }.getOrNull()
        } ?: emptyList()
    }

    fun getProfile(characterId: String): IdentityProfile? {
        val file = File(root, "$characterId.json")
        if (!file.exists()) return null
        return runCatching { json.decodeFromString<IdentityProfile>(file.readText()) }.getOrNull()
    }

    fun saveProfile(profile: IdentityProfile) {
        val file = File(root, "${profile.characterId}.json")
        file.writeText(json.encodeToString(profile))
    }

    fun deleteProfile(characterId: String) {
        File(root, "$characterId.json").delete()
    }

    /**
     * Stores a reference image privately under app files and returns the local path.
     * Images are never written into the Git repository.
     */
    fun storeReferenceImage(characterId: String, kind: ReferenceKind, bytes: ByteArray): CharacterReference {
        val dir = File(root, "refs/$characterId").apply { mkdirs() }
        val id = UUID.randomUUID().toString()
        val file = File(dir, "$id.png")
        file.writeBytes(bytes)
        return CharacterReference(
            id = id,
            kind = kind,
            localPath = file.absolutePath,
            strength = when (kind) {
                ReferenceKind.FACE -> 0.75f
                ReferenceKind.FULL_BODY -> 0.55f
                ReferenceKind.FEATURE -> 0.65f
            }
        )
    }
}

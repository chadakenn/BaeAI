package com.pockettavern.app.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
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
    private val root = File(context.noBackupFilesDir, "identity_profiles").apply { mkdirs() }

    private fun safeId(value: String): String {
        require(value.matches(Regex("[a-zA-Z0-9_-]{1,80}"))) { "Invalid profile or reference ID" }
        return value
    }
    private fun profileFile(id: String) = AtomicFile(File(root, "${safeId(id)}.json"))
    private fun refsDir(id: String) = File(root, "refs/${safeId(id)}")
    private fun referenceFile(profileId: String, referenceId: String) =
        File(refsDir(profileId), "${safeId(referenceId)}.png")

    @Synchronized
    fun listProfiles(): List<IdentityProfile> =
        root.listFiles { f -> f.extension == "json" }?.mapNotNull {
            getProfile(it.nameWithoutExtension)
        }?.sortedByDescending { it.updatedAt }.orEmpty()

    @Synchronized
    fun getProfile(characterId: String): IdentityProfile? {
        return try {
            val profile = json.decodeFromString<IdentityProfile>(profileFile(characterId).readFully().decodeToString())
            require(profile.characterId == characterId)
            profile.copy(references = profile.references.map {
                it.copy(localPath = referenceFile(characterId, it.id).absolutePath)
            })
        } catch (_: java.io.FileNotFoundException) { null }
    }

    @Synchronized
    fun saveProfile(profile: IdentityProfile) {
        require(profile.displayName.isNotBlank() && profile.displayName.length <= 100)
        require(profile.appearance.length <= 4000 && profile.references.size <= 8)
        require(profile.references.map { it.id }.distinct().size == profile.references.size)
        val cleaned = profile.copy(updatedAt = System.currentTimeMillis(), references = profile.references.map {
            require(it.strength.isFinite() && it.strength in 0f..1f)
            val file = referenceFile(profile.characterId, it.id)
            require(file.isFile) { "Reference image missing" }
            it.copy(localPath = file.absolutePath)
        })
        val file = profileFile(profile.characterId)
        val out = file.startWrite()
        try {
            out.write(json.encodeToString(cleaned).encodeToByteArray())
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    @Synchronized
    fun createProfile(name: String): IdentityProfile {
        val profile = IdentityProfile(characterId = UUID.randomUUID().toString(), displayName = name.trim())
        saveProfile(profile)
        return profile
    }

    @Synchronized
    fun deleteProfile(characterId: String) {
        profileFile(characterId).delete()
        check(!refsDir(characterId).exists() || refsDir(characterId).deleteRecursively()) { "Reference cleanup failed" }
    }

    @Synchronized
    fun removeReference(characterId: String, referenceId: String) {
        val profile = requireNotNull(getProfile(characterId))
        saveProfile(profile.copy(references = profile.references.filterNot { it.id == referenceId }))
        val file = referenceFile(characterId, referenceId)
        check(!file.exists() || file.delete()) { "Reference cleanup failed" }
    }

    /** Import a bounded image, strip metadata via PNG re-encoding and keep it out of backups. */
    @Synchronized
    fun storeReferenceImage(characterId: String, kind: ReferenceKind, bytes: ByteArray): CharacterReference {
        val profile = requireNotNull(getProfile(characterId)) { "Choose a profile first" }
        require(profile.references.size < 8) { "A profile supports up to eight references" }
        require(bytes.size in 1..(8 * 1024 * 1024)) { "Reference must be under 8 MB" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096 &&
            bounds.outMimeType in listOf("image/png", "image/jpeg", "image/webp")) {
            "Choose a PNG, JPEG or WebP image up to 4096 pixels per side"
        }
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        val id = UUID.randomUUID().toString()
        val file = referenceFile(characterId, id)
        try {
            file.parentFile?.mkdirs()
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            require(file.length() <= 8 * 1024 * 1024) { "Re-encoded reference exceeds 8 MB" }
            val ref = CharacterReference(id = id, kind = kind, localPath = file.absolutePath,
                strength = when (kind) {
                    ReferenceKind.FACE -> 0.75f
                    ReferenceKind.FULL_BODY -> 0.55f
                    ReferenceKind.FEATURE -> 0.65f
                })
            saveProfile(profile.copy(references = profile.references + ref))
            return ref
        } catch (e: Exception) {
            file.delete()
            throw e
        } finally { bitmap.recycle() }
    }
    @Synchronized
    fun conditioningReferences(id: String): List<com.pockettavern.app.domain.model.ImageConditioningReference> {
        val profile = requireNotNull(getProfile(id)) { "Reference profile not found" }
        require(profile.references.isNotEmpty()) { "Import reference photos first" }
        return profile.references.take(3).map {
            val file = referenceFile(id, it.id)
            require(file.length() in 1L..(8L * 1024 * 1024)) { "Invalid reference file" }
            com.pockettavern.app.domain.model.ImageConditioningReference(
                android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP), it.kind, it.strength.coerceIn(0.05f, 1f))
        }
    }
}

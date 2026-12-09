package com.pockettavern.app.data.local

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class PendingImageJob(
    val promptId: String,
    val baseUrl: String,
    val submittedAt: Long = System.currentTimeMillis(),
    val chatId: String? = null
)

@Singleton
class ImageJobStore @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val file = File(context.filesDir, "pending_image_jobs.json")

    fun save(job: PendingImageJob) {
        val current = load().filter { it.promptId != job.promptId }.toMutableList()
        current.add(job)
        file.writeText(json.encodeToString(current))
    }

    fun load(): List<PendingImageJob> {
        if (!file.exists()) return emptyList()
        return runCatching { json.decodeFromString<List<PendingImageJob>>(file.readText()) }.getOrDefault(emptyList())
    }

    fun remove(promptId: String) {
        val remaining = load().filter { it.promptId != promptId }
        file.writeText(json.encodeToString(remaining))
    }

    fun clear() {
        file.delete()
    }
}

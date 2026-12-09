package com.pockettavern.app.data.local

import android.content.Context
import android.util.AtomicFile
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
    private val file = AtomicFile(File(context.filesDir, "pending_image_jobs.json"))

    private fun write(jobs: List<PendingImageJob>) {
        val out = file.startWrite()
        try {
            out.write(json.encodeToString(jobs).encodeToByteArray())
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    @Synchronized
    fun save(job: PendingImageJob) {
        val current = load().filter { it.promptId != job.promptId || it.baseUrl != job.baseUrl }.toMutableList()
        current.add(job)
        write(current)
    }

    @Synchronized
    fun load(): List<PendingImageJob> {
        return try {
            json.decodeFromString<List<PendingImageJob>>(file.readFully().decodeToString())
        } catch (_: java.io.FileNotFoundException) { emptyList() }
    }

    @Synchronized
    fun remove(promptId: String, baseUrl: String) {
        write(load().filter { it.promptId != promptId || it.baseUrl != baseUrl })
    }

    @Synchronized
    fun clear() {
        file.delete()
    }
}

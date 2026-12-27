package com.medyastudyosu.app.engine

import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap

object JobExecutionSupport {

    fun parseOptionalPositiveDouble(raw: String): Double? {
        val normalized = raw.trim().replace(',', '.')
        if (normalized.isEmpty()) return null
        val value = normalized.toDoubleOrNull() ?: return null
        return if (value.isFinite() && value > 0.0) value else null
    }

    fun parseOptionalNonNegativeDouble(raw: String): Double? {
        val normalized = raw.trim().replace(',', '.')
        if (normalized.isEmpty()) return null
        val value = normalized.toDoubleOrNull() ?: return null
        return if (value.isFinite() && value >= 0.0) value else null
    }

    fun isCancellation(throwable: Throwable): Boolean = throwable is CancellationException

    fun mapErrorToUserMessage(throwable: Throwable, defaultCategoryLabel: String = "İşlem"): String = when (throwable) {
        is CancellationException -> "İşlem iptal edildi."
        is InvalidPasswordException -> "PDF parolası hatalı veya eksik."
        is FileNotFoundException -> "Dosya bulunamadı."
        is SecurityException -> "Dosyaya erişim izni yok."
        is OutOfMemoryError -> "Bellek yetersiz; daha küçük dosya veya çözünürlük deneyin."
        is IllegalArgumentException, is IllegalStateException ->
            throwable.message?.takeIf { it.isNotBlank() } ?: "$defaultCategoryLabel hatası"
        else -> throwable.message?.takeIf { it.isNotBlank() } ?: "$defaultCategoryLabel hatası"
    }

    fun cleanupPartialFile(file: File?) {
        if (file == null) return
        try {
            if (file.exists()) file.delete()
        } catch (_: Exception) {
        }
    }
}

class JobCancellationRegistry {
    private val activeJobs = ConcurrentHashMap<String, Job>()

    fun register(jobId: String, job: Job) {
        activeJobs[jobId] = job
    }

    fun unregister(jobId: String) {
        activeJobs.remove(jobId)
    }

    fun cancel(jobId: String, partialFile: File? = null): Boolean {
        val job = activeJobs.remove(jobId)
        val cancelled = job != null && job.isActive
        job?.cancel(CancellationException("Kullanıcı tarafından iptal edildi."))
        JobExecutionSupport.cleanupPartialFile(partialFile)
        return cancelled
    }

    fun cancelAll(): Int {
        var count = 0
        val entries = activeJobs.entries.toList()
        activeJobs.clear()
        for ((_, job) in entries) {
            if (job.isActive) {
                job.cancel(CancellationException("Tüm işlemler iptal edildi."))
                count++
            }
        }
        return count
    }

    fun activeCount(): Int = activeJobs.values.count { it.isActive }
}

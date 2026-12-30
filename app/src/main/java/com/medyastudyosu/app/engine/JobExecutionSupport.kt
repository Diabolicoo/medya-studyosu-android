package com.medyastudyosu.app.engine

import android.os.Handler
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeoutException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object JobExecutionSupport {

    const val DEFAULT_TRANSFORMER_TIMEOUT_MS: Long = 5L * 60L * 1000L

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

    fun isCancellation(throwable: Throwable): Boolean =
        throwable is CancellationException && throwable !is TimeoutCancellationException

    fun mapErrorToUserMessage(throwable: Throwable, defaultCategoryLabel: String = "İşlem"): String = when (throwable) {
        is TimeoutCancellationException -> "İşlem zaman aşımına uğradı."
        is TimeoutException ->
            throwable.message?.takeIf { it.isNotBlank() } ?: "İşlem zaman aşımına uğradı."
        is CancellationException -> "İşlem iptal edildi."
        is InvalidPasswordException -> "PDF parolası hatalı veya eksik."
        is FileNotFoundException -> "Dosya bulunamadı."
        is SecurityException -> "Dosyaya erişim izni yok."
        is OutOfMemoryError -> "Bellek yetersiz; daha küçük dosya veya çözünürlük deneyin."
        is IllegalArgumentException, is IllegalStateException ->
            throwable.message?.takeIf { it.isNotBlank() } ?: "$defaultCategoryLabel hatası"
        else -> throwable.message?.takeIf { it.isNotBlank() } ?: "$defaultCategoryLabel hatası"
    }

    @OptIn(UnstableApi::class)
    suspend fun runTransformer(
        outFile: File,
        timeoutMs: Long = DEFAULT_TRANSFORMER_TIMEOUT_MS,
        onProgress: (Float) -> Unit,
        buildTransform: (Transformer.Listener) -> Pair<Transformer, EditedMediaItem>,
    ): File {
        try {
            return withTimeout(timeoutMs) {
                suspendCancellableCoroutine { cont ->
                    val mainHandler = Handler(Looper.getMainLooper())
                    var transformerRef: Transformer? = null
                    val progressHolder = ProgressHolder()
                    val pollRunnable = object : Runnable {
                        override fun run() {
                            if (!cont.isActive) return
                            val tr = transformerRef ?: return
                            if (tr.getProgress(progressHolder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                                onProgress((progressHolder.progress / 100f).coerceIn(0f, 0.99f))
                            }
                            mainHandler.postDelayed(this, 220L)
                        }
                    }
                    val listener = object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            mainHandler.removeCallbacks(pollRunnable)
                            onProgress(1f)
                            if (cont.isActive) cont.resume(outFile)
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException,
                        ) {
                            mainHandler.removeCallbacks(pollRunnable)
                            cleanupPartialFile(outFile)
                            if (cont.isActive) cont.resumeWithException(exportException)
                        }
                    }
                    cont.invokeOnCancellation {
                        mainHandler.post {
                            mainHandler.removeCallbacks(pollRunnable)
                            try { transformerRef?.cancel() } catch (_: Exception) {}
                            cleanupPartialFile(outFile)
                        }
                    }
                    mainHandler.post {
                        if (!cont.isActive) {
                            cleanupPartialFile(outFile)
                            return@post
                        }
                        try {
                            val (tr, editedItem) = buildTransform(listener)
                            transformerRef = tr
                            tr.start(editedItem, outFile.absolutePath)
                            mainHandler.postDelayed(pollRunnable, 220L)
                        } catch (t: Throwable) {
                            mainHandler.removeCallbacks(pollRunnable)
                            cleanupPartialFile(outFile)
                            if (cont.isActive) cont.resumeWithException(t)
                        }
                    }
                }
            }
        } catch (te: TimeoutCancellationException) {
            cleanupPartialFile(outFile)
            throw TimeoutException("Dönüştürme zaman aşımına uğradı (${timeoutMs / 1000} sn).").apply { initCause(te) }
        }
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

package com.medyastudyosu.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.medyastudyosu.app.engine.AudioEngine
import com.medyastudyosu.app.engine.AudioOptions
import com.medyastudyosu.app.engine.ImageEngine
import com.medyastudyosu.app.engine.ImageOptions
import com.medyastudyosu.app.engine.JobCancellationRegistry
import com.medyastudyosu.app.engine.JobExecutionSupport
import com.medyastudyosu.app.engine.OfficeEngine
import com.medyastudyosu.app.engine.PdfLatexEngine
import com.medyastudyosu.app.engine.PdfOverlay
import com.medyastudyosu.app.engine.PdfPageMeta
import com.medyastudyosu.app.engine.PdfSpan
import com.medyastudyosu.app.engine.PickedFile
import com.medyastudyosu.app.engine.SavedOutput
import com.medyastudyosu.app.engine.StorageHelper
import com.medyastudyosu.app.engine.VideoEngine
import com.medyastudyosu.app.engine.VideoOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

enum class StudioTab(val label: String) {
    IMAGE("Resim"),
    VIDEO("Video"),
    AUDIO("Ses"),
    DOC("Office"),
    PDF_LATEX("PDF/TeX"),
}

enum class JobStatus { RUNNING, COMPLETED, FAILED, CANCELLED }

data class StudioJob(
    val id: String = UUID.randomUUID().toString().take(8),
    val title: String,
    val targetLabel: String,
    val category: String,
    val originalSize: Long,
    val originalLocalFile: File? = null,
    val status: JobStatus = JobStatus.RUNNING,
    val progress: Float = 0f,
    val output: SavedOutput? = null,
    val error: String? = null,
) {
    val savingsPercent: Int?
        get() {
            val outSz = output?.size ?: return null
            if (originalSize <= 0) return null
            return ((1.0 - outSz.toDouble() / originalSize.toDouble()) * 100.0).toInt()
        }
}

class StudioViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx get() = getApplication<Application>()
    internal val cancellationRegistry = JobCancellationRegistry()

    var activeTab by mutableStateOf(StudioTab.IMAGE)
    val pendingFiles = mutableStateListOf<PickedFile>()
    val jobs = mutableStateListOf<StudioJob>()
    var statusMessage by mutableStateOf<String?>(null)

    // Image options
    var imgFormat by mutableStateOf("webp")
    var imgQuality by mutableFloatStateOf(80f)
    var imgScale by mutableIntStateOf(100)
    var imgCrop by mutableStateOf("original")
    var imgRotate by mutableIntStateOf(0)
    var imgTargetKb by mutableStateOf("")
    var imgWatermark by mutableStateOf("")

    // Video options
    var vidFormat by mutableStateOf("mp4_h264")
    var vidMaxHeight by mutableIntStateOf(720)
    var vidTargetMb by mutableStateOf("")
    var vidStartSec by mutableStateOf("")
    var vidEndSec by mutableStateOf("")
    var vidMute by mutableStateOf(false)
    var vidGifFps by mutableIntStateOf(10)

    // Audio options
    var audFormat by mutableStateOf("mp3")
    var audBitrate by mutableIntStateOf(128)
    var audMono by mutableStateOf(false)
    var audStartSec by mutableStateOf("")
    var audEndSec by mutableStateOf("")

    // Doc / Office options
    var docTarget by mutableStateOf("pdf") // pdf | docx | doc | rtf | odt | xlsx | xls | ods | csv | pptx | odp | md | html | txt | tex | pdf_compress | pdf_merge | pdf_split | pdf_protect | pdf_unlock | pdf_stamp
    var docRange by mutableStateOf("")
    var docPassword by mutableStateOf("")
    var docWatermark by mutableStateOf("")
    var docAddNumbers by mutableStateOf(true)
    var docPdfQuality by mutableFloatStateOf(70f)

    // PDF & LaTeX Studio
    var pdfLatexSubMode by mutableStateOf("pdf") // pdf | tex
    var activePdfFile by mutableStateOf<File?>(null)
    var activePdfName by mutableStateOf("")
    var pdfPagesMeta = mutableStateListOf<PdfPageMeta>()
    var activePdfPageIndex by mutableIntStateOf(0)
    var activePdfBitmap by mutableStateOf<Bitmap?>(null)
    var pdfTool by mutableStateOf("text") // text | latex | new_text | whiteout | highlight | signature
    val spanEdits = mutableStateMapOf<String, Pair<PdfSpan, String>>()
    val overlays = mutableStateListOf<PdfOverlay>()
    val deletedPages = mutableStateListOf<Int>()
    val pageRotations = mutableStateMapOf<Int, Int>()
    var texSource by mutableStateOf(PdfLatexEngine.sampleTurkishTemplate)
    var latexFormulaDraft by mutableStateOf("\\int_{0}^{\\infty} e^{-x^2} dx = \\frac{\\sqrt{\\pi}}{2}")
    var latexPreviewBmp by mutableStateOf<Bitmap?>(null)

    fun addPickedUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val added = uris.mapNotNull { uri ->
                try { StorageHelper.getFileInfo(ctx, uri) } catch (_: Exception) { null }
            }
            withContext(Dispatchers.Main) {
                pendingFiles.addAll(added)
                statusMessage = "${added.size} dosya eklendi."
            }
        }
    }

    fun removePending(index: Int) {
        if (index in pendingFiles.indices) pendingFiles.removeAt(index)
    }

    fun clearPending() {
        pendingFiles.clear()
    }

    fun startBatch() {
        val batch = pendingFiles.toList()
        if (batch.isEmpty()) return
        pendingFiles.clear()

        when (activeTab) {
            StudioTab.IMAGE -> runImageBatch(batch)
            StudioTab.VIDEO -> runVideoBatch(batch)
            StudioTab.AUDIO -> runAudioBatch(batch)
            StudioTab.DOC -> runDocBatch(batch)
            StudioTab.PDF_LATEX -> {}
        }
    }

    fun cancelJob(jobId: String) {
        cancellationRegistry.cancel(jobId)
        updateJob(jobId) {
            if (it.status == JobStatus.RUNNING) {
                it.copy(status = JobStatus.CANCELLED, error = "İşlem iptal edildi.")
            } else {
                it
            }
        }
    }

    override fun onCleared() {
        cancellationRegistry.cancelAll()
        super.onCleared()
    }

    private fun launchRegisteredJob(jobId: String, block: suspend () -> Unit) {
        val worker = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                block()
            } finally {
                withContext(NonCancellable) {
                    cancellationRegistry.unregister(jobId)
                }
            }
        }
        cancellationRegistry.register(jobId, worker)
        worker.start()
    }

    private suspend fun markCancelledOrFailed(jobId: String, ex: Throwable, categoryLabel: String) {
        val status = if (JobExecutionSupport.isCancellation(ex)) JobStatus.CANCELLED else JobStatus.FAILED
        withContext(NonCancellable + Dispatchers.Main) {
            updateJob(jobId) {
                it.copy(status = status, error = JobExecutionSupport.mapErrorToUserMessage(ex, categoryLabel))
            }
        }
    }

    private fun updateJob(id: String, transform: (StudioJob) -> StudioJob) {
        val idx = jobs.indexOfFirst { it.id == id }
        if (idx >= 0) jobs[idx] = transform(jobs[idx])
    }

    private fun runImageBatch(batch: List<PickedFile>) {
        val opts = ImageOptions(
            format = imgFormat,
            quality = imgQuality.toInt(),
            scalePercent = imgScale,
            cropAspect = imgCrop,
            rotateDeg = imgRotate,
            targetKb = imgTargetKb.toIntOrNull(),
            watermarkText = imgWatermark.trim(),
        )
        if ((imgFormat == "pdf" || imgFormat == "pptx") && batch.size > 1) {
            val totalSz = batch.sumOf { it.size }
            val job = StudioJob(
                title = if (imgFormat == "pdf") "Görsellerden PDF (${batch.size})" else "Görsellerden PPTX (${batch.size})",
                targetLabel = imgFormat.uppercase(Locale.ROOT),
                category = "image",
                originalSize = totalSz,
            )
            jobs.add(0, job)
            launchRegisteredJob(job.id) {
                val staged = mutableListOf<File>()
                var outFile: File? = null
                var completed = false
                try {
                    batch.forEach { staged += StorageHelper.stageInput(ctx, it) }
                    val out = if (imgFormat == "pdf") {
                        ImageEngine.imagesToPdf(ctx, staged, opts)
                    } else {
                        val slides = staged.mapIndexed { i, f ->
                            val bmp = ImageEngine.decodeOriented(f, opts)
                            val baos = java.io.ByteArrayOutputStream()
                            try {
                                bmp.compress(Bitmap.CompressFormat.PNG, 92, baos)
                            } finally {
                                bmp.recycle()
                            }
                            com.medyastudyosu.app.engine.SlideModel("Slayt ${i + 1}", emptyList(), imagePngBytes = baos.toByteArray())
                        }
                        val dst = StorageHelper.newTempOutputFile(ctx, "gorseller_sunum", "pptx")
                        outFile = dst
                        OfficeEngine.writePptx(com.medyastudyosu.app.engine.DeckModel("Görsellerden Sunum", slides), dst)
                        dst
                    }
                    outFile = out
                    val saved = StorageHelper.publishToDownloads(ctx, out)
                    completed = true
                    withContext(Dispatchers.Main) { updateJob(job.id) { it.copy(status = JobStatus.COMPLETED, progress = 1f, output = saved) } }
                } catch (ce: CancellationException) {
                    markCancelledOrFailed(job.id, ce, "Görsel")
                    throw ce
                } catch (ex: Exception) {
                    markCancelledOrFailed(job.id, ex, "Görsel")
                } finally {
                    withContext(NonCancellable) {
                        staged.forEach(JobExecutionSupport::cleanupPartialFile)
                        if (!completed) JobExecutionSupport.cleanupPartialFile(outFile)
                    }
                }
            }
            return
        }

        batch.forEach { pf ->
            val job = StudioJob(
                title = pf.name,
                targetLabel = opts.format.uppercase(Locale.ROOT),
                category = "image",
                originalSize = pf.size,
            )
            jobs.add(0, job)
            launchRegisteredJob(job.id) {
                var staged: File? = null
                var outFile: File? = null
                var completed = false
                try {
                    staged = StorageHelper.stageInput(ctx, pf)
                    withContext(Dispatchers.Main) { updateJob(job.id) { it.copy(originalLocalFile = staged, progress = 0.25f) } }
                    val out = ImageEngine.processSingle(ctx, staged, pf.extension, opts)
                    outFile = out
                    val saved = StorageHelper.publishToDownloads(ctx, out)
                    completed = true
                    withContext(Dispatchers.Main) { updateJob(job.id) { it.copy(status = JobStatus.COMPLETED, progress = 1f, output = saved) } }
                } catch (ce: CancellationException) {
                    markCancelledOrFailed(job.id, ce, "Görsel")
                    throw ce
                } catch (ex: Exception) {
                    markCancelledOrFailed(job.id, ex, "Görsel")
                } finally {
                    withContext(NonCancellable) {
                        if (!completed) {
                            JobExecutionSupport.cleanupPartialFile(outFile)
                            JobExecutionSupport.cleanupPartialFile(staged)
                        }
                    }
                }
            }
        }
    }

    private fun runVideoBatch(batch: List<PickedFile>) {
        val opts = VideoOptions(
            format = vidFormat,
            maxHeight = vidMaxHeight,
            targetMb = JobExecutionSupport.parseOptionalPositiveDouble(vidTargetMb),
            startSec = JobExecutionSupport.parseOptionalNonNegativeDouble(vidStartSec),
            endSec = JobExecutionSupport.parseOptionalPositiveDouble(vidEndSec),
            mute = vidMute,
            gifFps = vidGifFps,
        )
        batch.forEach { pf ->
            val job = StudioJob(
                title = pf.name,
                targetLabel = opts.format.uppercase(Locale.ROOT),
                category = "video",
                originalSize = pf.size,
            )
            jobs.add(0, job)
            launchRegisteredJob(job.id) {
                var staged: File? = null
                var outFile: File? = null
                var completed = false
                try {
                    staged = StorageHelper.stageInput(ctx, pf)
                    val out = VideoEngine.process(ctx, staged, opts) { p ->
                        viewModelScope.launch(Dispatchers.Main) {
                            updateJob(job.id) { if (it.status == JobStatus.RUNNING) it.copy(progress = p) else it }
                        }
                    }
                    outFile = out
                    val saved = StorageHelper.publishToDownloads(ctx, out)
                    completed = true
                    withContext(Dispatchers.Main) { updateJob(job.id) { it.copy(status = JobStatus.COMPLETED, progress = 1f, output = saved) } }
                } catch (ce: CancellationException) {
                    markCancelledOrFailed(job.id, ce, "Video")
                    throw ce
                } catch (ex: Exception) {
                    markCancelledOrFailed(job.id, ex, "Video")
                } finally {
                    withContext(NonCancellable) {
                        JobExecutionSupport.cleanupPartialFile(staged)
                        if (!completed) JobExecutionSupport.cleanupPartialFile(outFile)
                    }
                }
            }
        }
    }

    private fun runAudioBatch(batch: List<PickedFile>) {
        val opts = AudioOptions(
            format = audFormat,
            bitrateKbps = audBitrate,
            mono = audMono,
            startSec = JobExecutionSupport.parseOptionalNonNegativeDouble(audStartSec),
            endSec = JobExecutionSupport.parseOptionalPositiveDouble(audEndSec),
        )
        batch.forEach { pf ->
            val job = StudioJob(
                title = pf.name,
                targetLabel = opts.format.uppercase(Locale.ROOT),
                category = "audio",
                originalSize = pf.size,
            )
            jobs.add(0, job)
            launchRegisteredJob(job.id) {
                var staged: File? = null
                var outFile: File? = null
                var completed = false
                try {
                    staged = StorageHelper.stageInput(ctx, pf)
                    val out = AudioEngine.process(ctx, staged, opts) { p ->
                        viewModelScope.launch(Dispatchers.Main) {
                            updateJob(job.id) { if (it.status == JobStatus.RUNNING) it.copy(progress = p) else it }
                        }
                    }
                    outFile = out
                    val saved = StorageHelper.publishToDownloads(ctx, out)
                    completed = true
                    withContext(Dispatchers.Main) { updateJob(job.id) { it.copy(status = JobStatus.COMPLETED, progress = 1f, output = saved) } }
                } catch (ce: CancellationException) {
                    markCancelledOrFailed(job.id, ce, "Ses")
                    throw ce
                } catch (ex: Exception) {
                    markCancelledOrFailed(job.id, ex, "Ses")
                } finally {
                    withContext(NonCancellable) {
                        JobExecutionSupport.cleanupPartialFile(staged)
                        if (!completed) JobExecutionSupport.cleanupPartialFile(outFile)
                    }
                }
            }
        }
    }

    private fun runDocBatch(batch: List<PickedFile>) {
        val fontProv = PdfLatexEngine.assetFontProvider(ctx)
        val op = docTarget.lowercase(Locale.ROOT)

        if (op == "pdf_merge") {
            val job = StudioJob(
                title = "PDF Birleştir (${batch.size} dosya)",
                targetLabel = "PDF",
                category = "doc",
                originalSize = batch.sumOf { it.size },
            )
            jobs.add(0, job)
            launchRegisteredJob(job.id) {
                val stagedFiles = mutableListOf<File>()
                val tempMergedInputs = mutableListOf<File>()
                var outFile: File? = null
                var completed = false
                try {
                    val pdfFiles = batch.map { pf ->
                        val staged = StorageHelper.stageInput(ctx, pf)
                        stagedFiles += staged
                        when {
                            pf.extension == "pdf" -> staged
                            pf.extension in setOf("jpg", "jpeg", "png", "webp", "bmp") -> {
                                val converted = ImageEngine.processSingle(ctx, staged, pf.extension, ImageOptions(format = "pdf"))
                                tempMergedInputs += converted
                                converted
                            }
                            else -> {
                                val tmpPdf = StorageHelper.newTempOutputFile(ctx, pf.name.substringBeforeLast('.'), "pdf")
                                val converted = OfficeEngine.convert(staged, tmpPdf, "pdf", fontProv)
                                tempMergedInputs += converted
                                converted
                            }
                        }
                    }
                    val dst = StorageHelper.newTempOutputFile(ctx, "birlestirilmis", "pdf")
                    outFile = dst
                    PdfLatexEngine.mergePdfs(pdfFiles, dst)
                    val saved = StorageHelper.publishToDownloads(ctx, dst)
                    completed = true
                    withContext(Dispatchers.Main) { updateJob(job.id) { it.copy(status = JobStatus.COMPLETED, progress = 1f, output = saved) } }
                } catch (ce: CancellationException) {
                    markCancelledOrFailed(job.id, ce, "Birleştirme")
                    throw ce
                } catch (ex: Exception) {
                    markCancelledOrFailed(job.id, ex, "Birleştirme")
                } finally {
                    withContext(NonCancellable) {
                        stagedFiles.forEach(JobExecutionSupport::cleanupPartialFile)
                        tempMergedInputs.forEach(JobExecutionSupport::cleanupPartialFile)
                        if (!completed) JobExecutionSupport.cleanupPartialFile(outFile)
                    }
                }
            }
            return
        }

        batch.forEach { pf ->
            val job = StudioJob(
                title = pf.name,
                targetLabel = op.removePrefix("pdf_").uppercase(Locale.ROOT),
                category = "doc",
                originalSize = pf.size,
            )
            jobs.add(0, job)
            launchRegisteredJob(job.id) {
                var staged: File? = null
                var tempPdf: File? = null
                var pagesDir: File? = null
                var outFile: File? = null
                var completed = false
                try {
                    staged = StorageHelper.stageInput(ctx, pf)
                    val stem = pf.name.substringBeforeLast('.')
                    val out = when (op) {
                        "pdf_compress" -> {
                            val dst = StorageHelper.newTempOutputFile(ctx, "${stem}_sikistirilmis", "pdf").also { outFile = it }
                            PdfLatexEngine.compressPdf(staged, dst, docPdfQuality.toInt())
                        }
                        "pdf_split" -> {
                            val dst = StorageHelper.newTempOutputFile(ctx, "${stem}_ayrilmis", "pdf").also { outFile = it }
                            PdfLatexEngine.splitPdf(staged, dst, docRange)
                        }
                        "pdf_protect" -> {
                            require(docPassword.isNotEmpty()) { "Lütfen şifre girin." }
                            val dst = StorageHelper.newTempOutputFile(ctx, "${stem}_sifreli", "pdf").also { outFile = it }
                            PdfLatexEngine.protectPdf(staged, dst, docPassword)
                        }
                        "pdf_unlock" -> {
                            val dst = StorageHelper.newTempOutputFile(ctx, "${stem}_sifresiz", "pdf").also { outFile = it }
                            PdfLatexEngine.unlockPdf(staged, dst, docPassword)
                        }
                        "pdf_stamp" -> {
                            val dst = StorageHelper.newTempOutputFile(ctx, "${stem}_damgali", "pdf").also { outFile = it }
                            PdfLatexEngine.stampPdf(staged, dst, docAddNumbers, docWatermark, fontProv)
                        }
                        "png", "jpg" -> {
                            val pdfFile = if (pf.extension == "pdf") staged else {
                                OfficeEngine.convert(staged, StorageHelper.newTempOutputFile(ctx, stem, "pdf"), "pdf", fontProv).also { tempPdf = it }
                            }
                            val imgs = PdfLatexEngine.renderAllPagesToPngBytes(pdfFile, 1280)
                            if (imgs.size == 1) {
                                val f = StorageHelper.newTempOutputFile(ctx, stem, op).also { outFile = it }
                                f.writeBytes(imgs.first())
                                f
                            } else {
                                val dir = File(ctx.cacheDir, "pages_${job.id}").apply { mkdirs() }
                                pagesDir = dir
                                val imgFiles = imgs.mapIndexed { i, b -> File(dir, "sayfa_${i + 1}.png").apply { writeBytes(b) } }
                                StorageHelper.createZip(ctx, imgFiles, "${stem}_sayfalar").also { outFile = it }
                            }
                        }
                        else -> {
                            val dst = StorageHelper.newTempOutputFile(ctx, stem, op).also { outFile = it }
                            OfficeEngine.convert(
                                src = staged,
                                dst = dst,
                                targetFormat = op,
                                fontProvider = fontProv,
                                pdfPageRenderer = { f -> PdfLatexEngine.renderAllPagesToPngBytes(f, 1280) },
                            )
                        }
                    }
                    outFile = out
                    val saved = StorageHelper.publishToDownloads(ctx, out)
                    completed = true
                    withContext(Dispatchers.Main) { updateJob(job.id) { it.copy(status = JobStatus.COMPLETED, progress = 1f, output = saved) } }
                } catch (ce: CancellationException) {
                    markCancelledOrFailed(job.id, ce, "Belge")
                    throw ce
                } catch (ex: Exception) {
                    markCancelledOrFailed(job.id, ex, "Belge")
                } finally {
                    withContext(NonCancellable) {
                        JobExecutionSupport.cleanupPartialFile(staged)
                        JobExecutionSupport.cleanupPartialFile(tempPdf)
                        if (!completed) JobExecutionSupport.cleanupPartialFile(outFile)
                        try { pagesDir?.deleteRecursively() } catch (_: Exception) {}
                    }
                }
            }
        }
    }

    fun zipAllCompleted() {
        val doneFiles = jobs.filter { it.status == JobStatus.COMPLETED }.mapNotNull { it.output?.localFile }
        if (doneFiles.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val zip = StorageHelper.createZip(ctx, doneFiles)
                val saved = StorageHelper.publishToDownloads(ctx, zip)
                withContext(Dispatchers.Main) {
                    statusMessage = "ZIP kaydedildi: ${saved.displayPath}"
                    StorageHelper.shareFile(ctx, saved.localFile, "application/zip")
                }
            } catch (ex: Exception) {
                withContext(Dispatchers.Main) { statusMessage = "ZIP hatası: ${ex.message}" }
            }
        }
    }

    // -----------------------------------------------------------------------
    // PDF & LaTeX Interactive Studio Actions
    // -----------------------------------------------------------------------
    fun openPdfForEditing(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            var staged: File? = null
            try {
                val pf = StorageHelper.getFileInfo(ctx, uri)
                staged = StorageHelper.stageInput(ctx, pf)
                val meta = PdfLatexEngine.inspectPdf(staged)
                val bmp = PdfLatexEngine.renderPageBitmap(staged, 0, 1080)
                val openedFile = staged
                staged = null
                withContext(Dispatchers.Main) {
                    activePdfFile = openedFile
                    activePdfName = pf.name
                    pdfPagesMeta.clear()
                    pdfPagesMeta.addAll(meta)
                    activePdfPageIndex = 0
                    activePdfBitmap = bmp
                    spanEdits.clear()
                    overlays.clear()
                    deletedPages.clear()
                    pageRotations.clear()
                    pdfLatexSubMode = "pdf"
                    statusMessage = "${pf.name} (${meta.size} sayfa) açıldı."
                }
            } catch (ex: Exception) {
                JobExecutionSupport.cleanupPartialFile(staged)
                withContext(Dispatchers.Main) { statusMessage = "PDF açılamadı: ${ex.message}" }
            }
        }
    }

    fun selectPdfPage(index: Int) {
        val file = activePdfFile ?: return
        val clamped = index.coerceIn(0, (pdfPagesMeta.size - 1).coerceAtLeast(0))
        activePdfPageIndex = clamped
        viewModelScope.launch(Dispatchers.IO) {
            val bmp = PdfLatexEngine.renderPageBitmap(file, clamped, 1080)
            withContext(Dispatchers.Main) { activePdfBitmap = bmp }
        }
    }

    fun rotateActivePage() {
        val cur = pageRotations[activePdfPageIndex] ?: 0
        pageRotations[activePdfPageIndex] = (cur + 90) % 360
        statusMessage = "Sayfa ${activePdfPageIndex + 1} döndürüldü (${pageRotations[activePdfPageIndex]}°)."
    }

    fun toggleDeleteActivePage() {
        if (activePdfPageIndex in deletedPages) deletedPages.remove(activePdfPageIndex)
        else deletedPages.add(activePdfPageIndex)
    }

    fun refreshLatexPreview(expr: String = latexFormulaDraft) {
        latexFormulaDraft = expr
        viewModelScope.launch(Dispatchers.Default) {
            val bmp = PdfLatexEngine.renderLatexBitmap(expr, textSizePx = 64f, colorInt = Color.BLACK)
            withContext(Dispatchers.Main) { latexPreviewBmp = bmp }
        }
    }

    fun addLatexOverlayToCurrentPage(expr: String, maskBg: Boolean) {
        val bmp = PdfLatexEngine.renderLatexBitmap(expr, textSizePx = 76f, colorInt = Color.BLACK)
        if (bmp == null) {
            statusMessage = "LaTeX formülü geçersiz."
            return
        }
        val meta = pdfPagesMeta.getOrNull(activePdfPageIndex)
        val wPt = (meta?.widthPt ?: 595f) * 0.42f
        val hPt = wPt * (bmp.height.toFloat() / bmp.width.coerceAtLeast(1))
        overlays += PdfOverlay(
            id = "lx_${System.currentTimeMillis()}",
            pageIndex = activePdfPageIndex,
            type = "latex",
            xPt = 72f,
            yTopPt = 120f,
            wPt = wPt,
            hPt = hPt,
            content = expr,
            maskBackground = maskBg,
            bitmap = bmp,
        )
        statusMessage = "LaTeX denklemi eklendi. Sürükleyip konumlandırabilirsiniz."
    }

    fun addTextOverlay(text: String) {
        overlays += PdfOverlay(
            id = "tx_${System.currentTimeMillis()}",
            pageIndex = activePdfPageIndex,
            type = "text",
            xPt = 72f,
            yTopPt = 160f,
            wPt = 220f,
            hPt = 32f,
            content = text,
            maskBackground = false,
            fontSizePt = 13f,
        )
    }

    fun addBoxOverlay(type: String) {
        overlays += PdfOverlay(
            id = "${type}_${System.currentTimeMillis()}",
            pageIndex = activePdfPageIndex,
            type = type,
            xPt = 72f,
            yTopPt = 200f,
            wPt = 180f,
            hPt = if (type == "highlight") 18f else 28f,
        )
    }

    fun addSignatureOverlay(bmp: Bitmap) {
        overlays += PdfOverlay(
            id = "sig_${System.currentTimeMillis()}",
            pageIndex = activePdfPageIndex,
            type = "signature",
            xPt = 120f,
            yTopPt = 400f,
            wPt = 160f,
            hPt = 64f,
            bitmap = bmp,
        )
    }

    fun exportEditedPdf() {
        val src = activePdfFile ?: return
        val stem = activePdfName.substringBeforeLast('.').ifEmpty { "duzenlenmis" }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val dst = StorageHelper.newTempOutputFile(ctx, "${stem}_duzenlenmis", "pdf")
                PdfLatexEngine.applyEdits(
                    src = src,
                    dst = dst,
                    spanEdits = spanEdits.toMap(),
                    overlays = overlays.toList(),
                    deletedPages = deletedPages.toSet(),
                    rotations = pageRotations.toMap(),
                    fontProvider = PdfLatexEngine.assetFontProvider(ctx),
                )
                val saved = StorageHelper.publishToDownloads(ctx, dst)
                withContext(Dispatchers.Main) {
                    jobs.add(0, StudioJob(title = activePdfName, targetLabel = "PDF", category = "pdf", originalSize = src.length(), status = JobStatus.COMPLETED, progress = 1f, output = saved))
                    statusMessage = "Kaydedildi: ${saved.displayPath}"
                    StorageHelper.openFile(ctx, saved.localFile, "application/pdf")
                }
            } catch (ex: Exception) {
                withContext(Dispatchers.Main) { statusMessage = "Kaydetme hatası: ${ex.message}" }
            }
        }
    }

    fun compileTexToPdf() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val dst = StorageHelper.newTempOutputFile(ctx, "latex_belge", "pdf")
                PdfLatexEngine.compileTexToPdf(texSource, dst, PdfLatexEngine.assetFontProvider(ctx))
                val saved = StorageHelper.publishToDownloads(ctx, dst)
                val meta = PdfLatexEngine.inspectPdf(dst)
                val bmp = PdfLatexEngine.renderPageBitmap(dst, 0, 1080)
                withContext(Dispatchers.Main) {
                    activePdfFile = dst
                    activePdfName = saved.fileName
                    pdfPagesMeta.clear(); pdfPagesMeta.addAll(meta)
                    activePdfPageIndex = 0
                    activePdfBitmap = bmp
                    jobs.add(0, StudioJob(title = "LaTeX (.tex)", targetLabel = "PDF", category = "pdf", originalSize = texSource.length.toLong(), status = JobStatus.COMPLETED, progress = 1f, output = saved))
                    statusMessage = "PDF derlendi: ${saved.displayPath}"
                }
            } catch (ex: Exception) {
                withContext(Dispatchers.Main) { statusMessage = "Derleme hatası: ${ex.message}" }
            }
        }
    }

    fun convertActivePdfToTex() {
        val src = activePdfFile ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val outTex = StorageHelper.newTempOutputFile(ctx, "pdf_kaynak", "tex")
                OfficeEngine.convert(src, outTex, "tex", PdfLatexEngine.assetFontProvider(ctx))
                val txt = outTex.readText(Charsets.UTF_8)
                withContext(Dispatchers.Main) {
                    texSource = txt
                    pdfLatexSubMode = "tex"
                    statusMessage = "PDF → LaTeX (.tex) kaynağına dönüştürüldü."
                }
            } catch (ex: Exception) {
                withContext(Dispatchers.Main) { statusMessage = "Dönüştürme hatası: ${ex.message}" }
            }
        }
    }
}

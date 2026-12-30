package com.medyastudyosu.app

import android.net.Uri
import com.medyastudyosu.app.engine.AudioEngine
import com.medyastudyosu.app.engine.ImageEngine
import com.medyastudyosu.app.engine.JobCancellationRegistry
import com.medyastudyosu.app.engine.JobExecutionSupport
import com.medyastudyosu.app.engine.PdfLatexEngine
import com.medyastudyosu.app.engine.SavedOutput
import com.medyastudyosu.app.engine.StorageHelper
import com.medyastudyosu.app.engine.VideoEngine
import com.medyastudyosu.app.engine.VideoOptions
import com.medyastudyosu.app.engine.VideoProbe
import com.medyastudyosu.app.ui.StudioJob
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.TimeoutException
import java.util.zip.ZipFile

class MediaParametersAndLocaleUnitTest {

    private fun withLocale(locale: Locale, block: () -> Unit) {
        val prev = Locale.getDefault()
        try {
            Locale.setDefault(locale)
            block()
        } finally {
            Locale.setDefault(prev)
        }
    }

    // -----------------------------------------------------------------------
    // Parameter validation & limits
    // -----------------------------------------------------------------------
    @Test
    fun videoTranscodePlan_validatesMimeTrimBitrateHeightAndRotation() {
        val probe = VideoProbe(durationMs = 10_000L, width = 1920, height = 1080, hasAudio = true)

        val h265Plan = VideoEngine.buildTranscodePlan(
            probe,
            VideoOptions(format = "MP4_H265", maxHeight = 720, targetMb = 2.0, startSec = 2.0, endSec = 6.0, mute = false, rotateDeg = -90),
        )
        assertEquals("video/hevc", h265Plan.targetMime)
        assertEquals(2000L, h265Plan.startMs)
        assertEquals(6000L, h265Plan.endMs)
        assertEquals(4.0, h265Plan.effectiveDurationSec, 0.001)
        assertEquals(720, h265Plan.targetMaxHeight)
        assertEquals(270, h265Plan.rotationDeg)
        val expectedWithAudio = ((2.0 * 8_388_608.0 * 0.94 / 4.0) - 128_000).toInt()
        assertEquals(expectedWithAudio, h265Plan.targetVideoBitrateBps)

        // Muted video does not subtract 128 kbps audio budget
        val mutedPlan = VideoEngine.buildTranscodePlan(
            probe,
            VideoOptions(format = "mp4_h264", maxHeight = 1080, targetMb = 2.0, startSec = 2.0, endSec = 6.0, mute = true),
        )
        assertEquals("video/avc", mutedPlan.targetMime)
        assertNull("Should not upscale/add effect when src height <= maxHeight", mutedPlan.targetMaxHeight)
        val expectedMuted = (2.0 * 8_388_608.0 * 0.94 / 4.0).toInt()
        assertEquals(expectedMuted, mutedPlan.targetVideoBitrateBps)

        // Silent video ignores audio bitrate deduction even when mute=false
        val silentProbe = probe.copy(hasAudio = false)
        val silentPlan = VideoEngine.buildTranscodePlan(
            silentProbe,
            VideoOptions(format = "mp4_h264", targetMb = 2.0, startSec = 2.0, endSec = 6.0, mute = false),
        )
        assertEquals(expectedMuted, silentPlan.targetVideoBitrateBps)

        // Extremely small targetMb clamps at 150_000 bps floor; invalid endSec <= startSec is ignored
        val floorPlan = VideoEngine.buildTranscodePlan(
            probe,
            VideoOptions(format = "mp4_h264", targetMb = 0.01, startSec = 5.0, endSec = 3.0, rotateDeg = 450),
        )
        assertEquals(5000L, floorPlan.startMs)
        assertNull(floorPlan.endMs)
        assertEquals(5.0, floorPlan.effectiveDurationSec, 0.001)
        assertEquals(150_000, floorPlan.targetVideoBitrateBps)
        assertEquals(90, floorPlan.rotationDeg)
    }

    @Test
    fun videoGifPlan_clampsFpsFrameCapAndDimensions() {
        val lowFps = VideoEngine.buildGifPlan(
            totalDurationMs = 60_000L,
            srcWidth = 1280,
            srcHeight = 720,
            opts = VideoOptions(format = "gif", maxHeight = 480, gifFps = 1),
        )
        assertEquals(5, lowFps.fps)
        assertEquals(200L, lowFps.stepMs)
        assertEquals(360, lowFps.outWidth)
        assertEquals(203, lowFps.outHeight)
        assertEquals(20, lowFps.delayCs)
        assertEquals(10_000L, lowFps.endMs)
        assertEquals(51, lowFps.frameCount)

        val capped = VideoEngine.buildGifPlan(
            totalDurationMs = 30_000L,
            srcWidth = 800,
            srcHeight = 600,
            opts = VideoOptions(format = "gif", maxHeight = 1080, startSec = 0.0, endSec = 25.0, gifFps = 99),
        )
        assertEquals(15, capped.fps)
        assertEquals(440, capped.outWidth)
        assertEquals(330, capped.outHeight)
        assertEquals(150, capped.frameCount)
        assertTrue(capped.delayCs >= 4)
    }

    @Test
    fun imageHelpers_validateQualityScaleSamplingCropRotationAndQuantize() {
        assertEquals(5, ImageEngine.clampQuality(-20))
        assertEquals(85, ImageEngine.clampQuality(85))
        assertEquals(100, ImageEngine.clampQuality(150))

        assertEquals(10, ImageEngine.clampScalePercent(1))
        assertEquals(50, ImageEngine.clampScalePercent(50))
        assertEquals(100, ImageEngine.clampScalePercent(250))

        assertEquals(1, ImageEngine.computeInSampleSize(1920, 1080, 3600))
        assertEquals(2, ImageEngine.computeInSampleSize(4000, 3000, 3600))
        assertEquals(4, ImageEngine.computeInSampleSize(8000, 6000, 3600))

        assertEquals(0, ImageEngine.computeTotalRotationDeg(90, 270))
        assertEquals(270, ImageEngine.computeTotalRotationDeg(0, -90))
        assertEquals(90, ImageEngine.computeTotalRotationDeg(270, 180))

        assertNull(ImageEngine.computeCropRect(1600, 900, "original"))
        val sq = ImageEngine.computeCropRect(1600, 900, "1:1")
        assertNotNull(sq)
        assertEquals(ImageEngine.CropRect(350, 0, 900, 900), sq)

        val portrait = ImageEngine.computeCropRect(1000, 1000, "9:16")
        assertNotNull(portrait)
        assertEquals(563, portrait!!.width)
        assertEquals(1000, portrait.height)

        assertEquals(ImageEngine.CropRect(100, 0, 800, 1000), ImageEngine.computeCropRect(1000, 1000, "4:5"))
        assertEquals(ImageEngine.CropRect(0, 125, 1000, 750), ImageEngine.computeCropRect(1000, 1000, "4:3"))
        assertEquals(ImageEngine.CropRect(0, 218, 1000, 563), ImageEngine.computeCropRect(1000, 1000, "16:9"))

        assertEquals(800 to 600, ImageEngine.computeScaledDimensions(1600, 1200, 50))
        assertEquals(1600 to 1200, ImageEngine.computeScaledDimensions(1600, 1200, 150))
        assertEquals(1 to 1, ImageEngine.computeScaledDimensions(2, 2, 10))

        assertEquals(3, ImageEngine.computePngQuantizeLevels(1))
        assertEquals(8, ImageEngine.computePngQuantizeLevels(90))
    }

    @Test
    fun audioHelpers_validateBitratesFormatDownmixAndWavHeader() {
        val dir = Files.createTempDirectory("ms_audio_unit").toFile()
        try {
            assertEquals(64, AudioEngine.clampMp3BitrateKbps(16))
            assertEquals(192, AudioEngine.clampMp3BitrateKbps(192))
            assertEquals(320, AudioEngine.clampMp3BitrateKbps(999))

            assertEquals(32_000, AudioEngine.clampAacBitrateBps(8))
            assertEquals(128_000, AudioEngine.clampAacBitrateBps(128))
            assertEquals(320_000, AudioEngine.clampAacBitrateBps(512))

            assertEquals("m4a", AudioEngine.resolveAudioFormat("AAC"))
            assertEquals("m4a", AudioEngine.resolveAudioFormat(".M4A"))
            assertEquals("wav", AudioEngine.resolveAudioFormat("WAV"))
            assertEquals("mp3", AudioEngine.resolveAudioFormat("unknown"))

            // Stereo PCM16LE: (1000, 3000) -> 2000, (-2000, 2000) -> 0
            val stereo = ByteArray(8)
            val sBuf = ByteBuffer.wrap(stereo).order(ByteOrder.LITTLE_ENDIAN)
            sBuf.putShort(1000).putShort(3000).putShort(-2000).putShort(2000)
            val mono = AudioEngine.downmixToMono(stereo, 2)
            assertEquals(4, mono.size)
            val mBuf = ByteBuffer.wrap(mono).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(2000.toShort(), mBuf.short)
            assertEquals(0.toShort(), mBuf.short)

            val wavFile = File(dir, "sample.wav")
            AudioEngine.writeWavBytes(mono, 44100, 1, wavFile)
            val bytes = wavFile.readBytes()
            assertEquals(44 + mono.size, bytes.size)
            assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
            assertEquals("fmt ", String(bytes, 12, 4, Charsets.US_ASCII))
            assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))
            val h = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(1.toShort(), h.getShort(20)) // PCM format
            assertEquals(1.toShort(), h.getShort(22)) // mono
            assertEquals(44100, h.getInt(24))
            assertEquals(mono.size, h.getInt(40))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun pdfParsePageRanges_handlesValidReversedOutOfBoundsAndBlank() {
        assertEquals(listOf(0, 1, 2, 3, 4), PdfLatexEngine.parsePageRanges("", 5))
        assertEquals(listOf(0, 1, 2, 4), PdfLatexEngine.parsePageRanges("1-3, 5", 5))
        assertEquals(listOf(1, 2, 3), PdfLatexEngine.parsePageRanges("4-2", 5))
        assertEquals(listOf(0, 1, 2), PdfLatexEngine.parsePageRanges("0-3", 5))
        assertEquals(listOf(3, 4), PdfLatexEngine.parsePageRanges("4-99", 5))
        assertEquals(listOf(0, 1, 2), PdfLatexEngine.parsePageRanges("abc, 99", 3))
    }

    // -----------------------------------------------------------------------
    // File naming, extensions, MIME types & collisions
    // -----------------------------------------------------------------------
    @Test
    fun storageHelper_sanitizesNamesResolvesCollisionsAndDeduplicatesZipEntries() {
        val dir = Files.createTempDirectory("ms_storage_unit").toFile()
        try {
            assertEquals("a_b_c_d_e_f_g_h_", StorageHelper.sanitizeFileName("a\\b/c:d*e?f\"g<h|"))
            assertEquals("dosya", StorageHelper.sanitizeFileName("   "))
            assertEquals("Türkçe İıŞğÖüÇ", StorageHelper.sanitizeFileName("Türkçe İıŞğÖüÇ"))
            assertEquals(80, StorageHelper.sanitizeFileName("x".repeat(120)).length)
            assertEquals("rapor.pdf", StorageHelper.sanitizeFileName("rapor.PDF", keepExt = true))

            val out1 = StorageHelper.newTempOutputFileInDir(dir, "rapor", ".PDF")
            assertEquals("rapor_studyo.pdf", out1.name)
            out1.writeText("first")

            val out2 = StorageHelper.newTempOutputFileInDir(dir, "rapor", "pdf")
            assertEquals("rapor_studyo_2.pdf", out2.name)
            out2.writeText("second")

            val out3 = StorageHelper.newTempOutputFileInDir(dir, "rapor", "pdf")
            assertEquals("rapor_studyo_3.pdf", out3.name)

            // ZIP deduplication across separate folders with identical filename
            val subA = File(dir, "a").apply { mkdirs() }
            val subB = File(dir, "b").apply { mkdirs() }
            val f1 = File(subA, "not.txt").apply { writeText("content-1") }
            val f2 = File(subB, "not.txt").apply { writeText("content-2") }
            val zipOut = File(dir, "paket.zip")
            StorageHelper.createZipToFile(listOf(f1, f2), zipOut)

            ZipFile(zipOut).use { zf ->
                val names = zf.entries().toList().map { it.name }
                assertEquals(listOf("not.txt", "not_2.txt"), names)
                assertEquals("content-1", zf.getInputStream(zf.getEntry("not.txt")).bufferedReader().readText())
                assertEquals("content-2", zf.getInputStream(zf.getEntry("not_2.txt")).bufferedReader().readText())
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun storageHelper_mimeForExt_coversAllSupportedFamilies() {
        assertEquals("image/jpeg", StorageHelper.mimeForExt("JPG"))
        assertEquals("image/jpeg", StorageHelper.mimeForExt(".jpeg"))
        assertEquals("image/png", StorageHelper.mimeForExt("png"))
        assertEquals("image/webp", StorageHelper.mimeForExt("webp"))
        assertEquals("image/gif", StorageHelper.mimeForExt("GIF"))
        assertEquals("image/x-icon", StorageHelper.mimeForExt("ICO"))
        assertEquals("video/mp4", StorageHelper.mimeForExt("mp4"))
        assertEquals("video/x-matroska", StorageHelper.mimeForExt("mkv"))
        assertEquals("video/webm", StorageHelper.mimeForExt("webm"))
        assertEquals("audio/mpeg", StorageHelper.mimeForExt("mp3"))
        assertEquals("audio/mp4", StorageHelper.mimeForExt("m4a"))
        assertEquals("audio/wav", StorageHelper.mimeForExt("wav"))
        assertEquals("application/pdf", StorageHelper.mimeForExt("pdf"))
        assertEquals("application/vnd.openxmlformats-officedocument.wordprocessingml.document", StorageHelper.mimeForExt("docx"))
        assertEquals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", StorageHelper.mimeForExt("xlsx"))
        assertEquals("application/vnd.openxmlformats-officedocument.presentationml.presentation", StorageHelper.mimeForExt("pptx"))
        assertEquals("text/csv", StorageHelper.mimeForExt("csv"))
        assertEquals("application/json", StorageHelper.mimeForExt("json"))
        assertEquals("application/zip", StorageHelper.mimeForExt("ZIP"))
        assertEquals("application/octet-stream", StorageHelper.mimeForExt("xyz"))
    }

    // -----------------------------------------------------------------------
    // Locale safety under tr-TR (Turkish dotted/dotless I & decimal dot)
    // -----------------------------------------------------------------------
    @Test
    fun localeSafety_trTR_preservesMachineReadableStringsAndMatching() {
        val tr = Locale.forLanguageTag("tr-TR")
        withLocale(tr) {
            assertEquals("image/x-icon", StorageHelper.mimeForExt("ICO"))
            assertEquals("image/gif", StorageHelper.mimeForExt("GIF"))
            assertEquals("application/zip", StorageHelper.mimeForExt("ZIP"))
            assertEquals("jpg", ImageEngine.resolveOutputFormat("ORIGINAL", ".JPEG"))
            assertEquals("ico", ImageEngine.resolveOutputFormat("ICO", "png"))
            assertEquals("m4a", AudioEngine.resolveAudioFormat("AAC"))
            assertEquals("video/hevc", VideoEngine.buildTranscodePlan(VideoProbe(3000L, 640, 360, true), VideoOptions(format = "MP4_H265")).targetMime)

            assertEquals("512 B", StorageHelper.formatBytes(512))
            assertEquals("1.5 KB", StorageHelper.formatBytes(1536))
            assertEquals("2.25 MB", StorageHelper.formatBytes((2.25 * 1024 * 1024).toLong()))
            assertEquals("1.50 GB", StorageHelper.formatBytes((1.5 * 1024 * 1024 * 1024).toLong()))

            assertEquals(1.5, JobExecutionSupport.parseOptionalPositiveDouble("1,5")!!, 0.0001)
            assertEquals(1.5, JobExecutionSupport.parseOptionalPositiveDouble("1.5")!!, 0.0001)
            assertEquals(0.0, JobExecutionSupport.parseOptionalNonNegativeDouble("0,0")!!, 0.0001)
            assertNull(JobExecutionSupport.parseOptionalPositiveDouble("0"))
            assertNull(JobExecutionSupport.parseOptionalPositiveDouble("-2.5"))
            assertNull(JobExecutionSupport.parseOptionalPositiveDouble("NaN"))
            assertNull(JobExecutionSupport.parseOptionalNonNegativeDouble("-0.1"))
            assertNull(JobExecutionSupport.parseOptionalPositiveDouble("   "))
        }

        withLocale(Locale.US) {
            assertEquals(2.75, JobExecutionSupport.parseOptionalPositiveDouble("2,75")!!, 0.0001)
            assertEquals(2.75, JobExecutionSupport.parseOptionalPositiveDouble("2.75")!!, 0.0001)
        }
    }

    // -----------------------------------------------------------------------
    // Error mapping, cancellation & StudioJob savingsPercent
    // -----------------------------------------------------------------------
    @Test
    fun errorMapping_returnsClearTurkishMessages() {
        val cancel = CancellationException("cancelled")
        assertTrue(JobExecutionSupport.isCancellation(cancel))
        assertFalse(JobExecutionSupport.isCancellation(IllegalStateException("boom")))
        assertEquals("İşlem iptal edildi.", JobExecutionSupport.mapErrorToUserMessage(cancel, "Video"))
        val realInvalidPwd: InvalidPasswordException = run {
            val dir = Files.createTempDirectory("ms_invpwd").toFile()
            try {
                val plain = File(dir, "plain.pdf")
                val enc = File(dir, "enc.pdf")
                val dec = File(dir, "dec.pdf")
                PDDocument().use { doc ->
                    doc.addPage(PDPage())
                    doc.save(plain)
                }
                PdfLatexEngine.protectPdf(plain, enc, "secret")
                var caught: InvalidPasswordException? = null
                try {
                    PdfLatexEngine.unlockPdf(enc, dec, "wrong")
                } catch (ex: InvalidPasswordException) {
                    caught = ex
                }
                checkNotNull(caught) { "Expected InvalidPasswordException for wrong password" }
            } finally {
                dir.deleteRecursively()
            }
        }
        assertEquals("PDF parolası hatalı veya eksik.", JobExecutionSupport.mapErrorToUserMessage(realInvalidPwd, "Belge"))
        assertEquals("Dosya bulunamadı.", JobExecutionSupport.mapErrorToUserMessage(FileNotFoundException("missing"), "Görsel"))
        assertEquals("Dosyaya erişim izni yok.", JobExecutionSupport.mapErrorToUserMessage(SecurityException("denied"), "Ses"))
        assertEquals("Bellek yetersiz; daha küçük dosya veya çözünürlük deneyin.", JobExecutionSupport.mapErrorToUserMessage(OutOfMemoryError("oom"), "Video"))
        assertEquals("Özel doğrulama mesajı", JobExecutionSupport.mapErrorToUserMessage(IllegalArgumentException("Özel doğrulama mesajı"), "Belge"))
        assertEquals("Video hatası", JobExecutionSupport.mapErrorToUserMessage(RuntimeException(""), "Video"))
    }

    @Test
    fun cancellationRegistry_cancelsActiveJobAndDeletesPartialOutput() = runBlocking {
        val dir = Files.createTempDirectory("ms_cancel_unit").toFile()
        val partial = File(dir, "partial_out.mp4").apply { writeText("partial bytes") }
        val registry = JobCancellationRegistry()
        try {
            val worker: Job = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                delay(10_000L)
            }
            registry.register("job-1", worker)
            assertEquals(1, registry.activeCount())
            assertTrue(partial.exists())

            val didCancel = registry.cancel("job-1", partial)
            worker.join()

            assertTrue(didCancel)
            assertTrue(worker.isCancelled)
            assertEquals(0, registry.activeCount())
            assertFalse("Partial output must be deleted on cancel", partial.exists())

            // Cancel all remaining jobs
            val jA = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { delay(10_000L) }
            val jB = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { delay(10_000L) }
            registry.register("a", jA)
            registry.register("b", jB)
            val cancelledCount = registry.cancelAll()
            jA.join()
            jB.join()
            assertEquals(2, cancelledCount)
            assertEquals(0, registry.activeCount())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun studioJob_savingsPercent_handlesEdgeCases() {
        val dummyFile = File("out.webp")
        val noOutput = StudioJob(title = "t", targetLabel = "WEBP", category = "image", originalSize = 1000L)
        assertNull(noOutput.savingsPercent)

        val zeroOrig = StudioJob(
            title = "t",
            targetLabel = "WEBP",
            category = "image",
            originalSize = 0L,
            output = SavedOutput("out.webp", "image/webp", 500L, dummyFile, Uri.EMPTY, "Downloads/out.webp"),
        )
        assertNull(zeroOrig.savingsPercent)

        val saved = StudioJob(
            title = "t",
            targetLabel = "WEBP",
            category = "image",
            originalSize = 1000L,
            output = SavedOutput("out.webp", "image/webp", 250L, dummyFile, Uri.EMPTY, "Downloads/out.webp"),
        )
        assertEquals(75, saved.savingsPercent)
    }

    // -----------------------------------------------------------------------
    // Phase B: Stale cache cleanup, Downloads error propagation & preview cap
    // -----------------------------------------------------------------------
    @Test
    fun storageHelper_cleanupStaleCache_deletesOnlyInputsAndOutputsOlderThan24h() {
        val cacheDir = Files.createTempDirectory("ms_stale_cache").toFile()
        try {
            val nowMs = 1_750_000_000_000L
            val dayMs = StorageHelper.STALE_CACHE_MAX_AGE_MS
            val inputs = File(cacheDir, "inputs").apply { mkdirs() }
            val outputs = File(cacheDir, "outputs").apply { mkdirs() }
            val other = File(cacheDir, "other").apply { mkdirs() }

            val oldInput = File(inputs, "old.mp4").apply {
                writeText("old-in")
                setLastModified(nowMs - dayMs - 1_000L)
            }
            val boundaryInput = File(inputs, "boundary.mp4").apply {
                writeText("edge-in")
                setLastModified(nowMs - dayMs)
            }
            val freshInput = File(inputs, "fresh.mp4").apply {
                writeText("new-in")
                setLastModified(nowMs - 60_000L)
            }
            val oldOutputDir = File(outputs, "pages_old").apply { mkdirs() }
            File(oldOutputDir, "page_1.png").writeText("old-page")
            oldOutputDir.setLastModified(nowMs - dayMs - 5_000L)
            val freshOutput = File(outputs, "fresh.pdf").apply {
                writeText("new-out")
                setLastModified(nowMs - 5_000L)
            }
            val oldOther = File(other, "keep.dat").apply {
                writeText("keep")
                setLastModified(nowMs - dayMs - 10_000L)
            }

            val deletedCount = StorageHelper.cleanupStaleCache(cacheDir, maxAgeMs = dayMs, nowMs = nowMs)

            assertEquals(2, deletedCount)
            assertFalse(oldInput.exists())
            assertFalse(oldOutputDir.exists())
            assertTrue(boundaryInput.exists())
            assertTrue(freshInput.exists())
            assertTrue(freshOutput.exists())
            assertTrue(oldOther.exists())
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun storageHelper_publishHelpers_deleteGhostRowOnFailureAndPropagateIOException() {
        val dir = Files.createTempDirectory("ms_publish_unit").toFile()
        try {
            val localFile = File(dir, "sample.webp").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }

            // 1. Null insert throws IOException and does not delete
            val deleted = mutableListOf<String>()
            val insertNullErr = runCatching {
                StorageHelper.publishViaMediaStoreOps<String>(
                    localFile = localFile,
                    insertRow = { null },
                    openOut = { ByteArrayOutputStream() },
                    markReady = {},
                    deleteRow = { deleted.add(it) },
                )
            }.exceptionOrNull()
            assertTrue(insertNullErr is IOException)
            assertTrue(deleted.isEmpty())

            // 2. Null OutputStream deletes inserted ghost row and throws IOException
            deleted.clear()
            val nullStreamErr = runCatching {
                StorageHelper.publishViaMediaStoreOps(
                    localFile = localFile,
                    insertRow = { "row://1" },
                    openOut = { null },
                    markReady = {},
                    deleteRow = { deleted.add(it) },
                )
            }.exceptionOrNull()
            assertTrue(nullStreamErr is IOException)
            assertEquals(listOf("row://1"), deleted)

            // 3. Stream write failure deletes ghost row and surfaces message
            deleted.clear()
            val writeErr = runCatching {
                StorageHelper.publishViaMediaStoreOps(
                    localFile = localFile,
                    insertRow = { "row://2" },
                    openOut = {
                        object : ByteArrayOutputStream() {
                            override fun write(b: ByteArray, off: Int, len: Int) {
                                throw IOException("Disk dolu")
                            }
                        }
                    },
                    markReady = {},
                    deleteRow = { deleted.add(it) },
                )
            }.exceptionOrNull()
            assertTrue(writeErr is IOException)
            assertEquals(listOf("row://2"), deleted)
            assertEquals("Disk dolu", JobExecutionSupport.mapErrorToUserMessage(writeErr!!, "Görsel"))

            // 4. markReady failure deletes ghost row and throws IOException
            deleted.clear()
            val markErr = runCatching {
                StorageHelper.publishViaMediaStoreOps(
                    localFile = localFile,
                    insertRow = { "row://3" },
                    openOut = { ByteArrayOutputStream() },
                    markReady = { throw IllegalStateException("update failed") },
                    deleteRow = { deleted.add(it) },
                )
            }.exceptionOrNull()
            assertTrue(markErr is IOException)
            assertEquals(listOf("row://3"), deleted)

            // 5. Success copies exact bytes, marks ready, and never deletes
            deleted.clear()
            val written = ByteArrayOutputStream()
            var marked = false
            val okToken = StorageHelper.publishViaMediaStoreOps(
                localFile = localFile,
                insertRow = { "row://ok" },
                openOut = { written },
                markReady = { marked = true },
                deleteRow = { deleted.add(it) },
            )
            assertEquals("row://ok", okToken)
            assertTrue(marked)
            assertTrue(deleted.isEmpty())
            assertTrue(written.toByteArray().contentEquals(byteArrayOf(1, 2, 3, 4)))

            // 6. Legacy copy fails explicitly when source is missing or target parent is not a directory
            val missingErr = runCatching {
                StorageHelper.publishViaLegacyDir(File(dir, "missing.webp"), dir, "missing.webp")
            }.exceptionOrNull()
            assertTrue(missingErr is IOException)

            val notADir = File(dir, "blocker").apply { writeText("x") }
            val mkdirErr = runCatching {
                StorageHelper.publishViaLegacyDir(localFile, notADir, "sample.webp")
            }.exceptionOrNull()
            assertTrue(mkdirErr is IOException)

            val copied = StorageHelper.publishViaLegacyDir(localFile, dir, "sample.webp")
            assertTrue(copied.isFile && copied.readBytes().contentEquals(byteArrayOf(1, 2, 3, 4)))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun beforeAfterPreviewSampling_caps4kAnd12MpPhotosAt1080MaxDim() {
        assertEquals(1, ImageEngine.computeInSampleSize(1080, 720, maxDim = 1080))
        val s12Mp = ImageEngine.computeInSampleSize(4000, 3000, maxDim = 1080)
        assertEquals(4, s12Mp)
        assertTrue(4000 / s12Mp <= 1080 && 3000 / s12Mp <= 1080)
        val s4k = ImageEngine.computeInSampleSize(3840, 2160, maxDim = 1080)
        assertEquals(4, s4k)
        assertTrue(3840 / s4k <= 1080 && 2160 / s4k <= 1080)
    }

    // -----------------------------------------------------------------------
    // Phase C: Timeout vs cancel classification & chunked audio streaming
    // -----------------------------------------------------------------------
    @Test
    fun timeoutVsUserCancel_classificationsAndMessagesAreDistinct() = runBlocking {
        val userCancel = CancellationException("Kullanıcı iptal etti")
        assertTrue(JobExecutionSupport.isCancellation(userCancel))
        assertEquals("İşlem iptal edildi.", JobExecutionSupport.mapErrorToUserMessage(userCancel, "Video"))

        var caughtTimeoutCancel: TimeoutCancellationException? = null
        try {
            withTimeout(1L) { delay(500L) }
        } catch (te: TimeoutCancellationException) {
            caughtTimeoutCancel = te
        }
        assertNotNull(caughtTimeoutCancel)
        assertFalse(JobExecutionSupport.isCancellation(caughtTimeoutCancel!!))
        assertTrue(JobExecutionSupport.mapErrorToUserMessage(caughtTimeoutCancel, "Video").contains("zaman aşımı", ignoreCase = true))

        val timeoutEx = TimeoutException("Dönüştürme zaman aşımına uğradı (300 sn).")
        assertFalse(JobExecutionSupport.isCancellation(timeoutEx))
        assertEquals("Dönüştürme zaman aşımına uğradı (300 sn).", JobExecutionSupport.mapErrorToUserMessage(timeoutEx, "Ses"))
    }

    @Test
    fun audioStreamingHelpers_chunkedDownmixWavAndMp3StreamWithoutFullByteArray() {
        val dir = Files.createTempDirectory("ms_audio_stream").toFile()
        try {
            val sr = 44100
            val frames = 4410 // 0.1s stereo PCM16LE
            val stereo = ByteArray(frames * 4)
            val bb = ByteBuffer.wrap(stereo).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until frames) {
                val l = (kotlin.math.sin(2.0 * Math.PI * 440.0 * i / sr) * 16000).toInt().toShort()
                val r = (kotlin.math.sin(2.0 * Math.PI * 880.0 * i / sr) * 8000).toInt().toShort()
                bb.putShort(l).putShort(r)
            }

            // Stream through deliberately odd 3-byte chunks so frame boundaries split across reads
            val oddChunkStream = object : InputStream() {
                private var pos = 0
                override fun read(): Int = if (pos < stereo.size) stereo[pos++].toInt() and 0xFF else -1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (pos >= stereo.size) return -1
                    val count = minOf(3, len, stereo.size - pos)
                    System.arraycopy(stereo, pos, b, off, count)
                    pos += count
                    return count
                }
            }
            val monoStreamOut = ByteArrayOutputStream()
            val monoWritten = AudioEngine.downmixPcm16Stream(oddChunkStream, monoStreamOut, channels = 2)
            val expectedMono = AudioEngine.downmixToMono(stereo, channels = 2)
            assertEquals(expectedMono.size.toLong(), monoWritten)
            assertTrue(expectedMono.contentEquals(monoStreamOut.toByteArray()))

            // Stream WAV output
            val wavFile = File(dir, "streamed.wav")
            ByteArrayInputStream(expectedMono).use { bis ->
                AudioEngine.writeWavFromPcmStream(bis, expectedMono.size.toLong(), sr, 1, wavFile)
            }
            val wavBytes = wavFile.readBytes()
            assertEquals(44 + expectedMono.size, wavBytes.size)
            assertEquals("RIFF", String(wavBytes, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(wavBytes, 8, 4, Charsets.US_ASCII))

            // Stream MP3 output with odd chunks
            val mp3File = File(dir, "streamed.mp3")
            val oddMonoStream = object : InputStream() {
                private var pos = 0
                override fun read(): Int = if (pos < expectedMono.size) expectedMono[pos++].toInt() and 0xFF else -1
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (pos >= expectedMono.size) return -1
                    val count = minOf(137, len, expectedMono.size - pos)
                    System.arraycopy(expectedMono, pos, b, off, count)
                    pos += count
                    return count
                }
            }
            AudioEngine.encodePcmStreamToMp3File(oddMonoStream, expectedMono.size.toLong(), sr, 1, 128, mp3File)
            assertTrue("Streamed MP3 output empty", mp3File.exists() && mp3File.length() > 400)

            // Cancellation check aborts mid-stream cleanly
            var calls = 0
            val cancelWav = File(dir, "cancel.wav")
            val cancelErr = runCatching {
                ByteArrayInputStream(stereo).use { bis ->
                    AudioEngine.writeWavFromPcmStream(bis, stereo.size.toLong(), sr, 2, cancelWav) {
                        calls++
                        if (calls >= 1) throw CancellationException("stopped")
                    }
                }
            }.exceptionOrNull()
            assertTrue(cancelErr is CancellationException)
        } finally {
            dir.deleteRecursively()
        }
    }
}

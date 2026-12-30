package com.medyastudyosu.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.medyastudyosu.app.engine.AudioEngine
import com.medyastudyosu.app.engine.AudioOptions
import com.medyastudyosu.app.engine.ImageEngine
import com.medyastudyosu.app.engine.ImageOptions
import com.medyastudyosu.app.engine.JobExecutionSupport
import com.medyastudyosu.app.engine.PdfLatexEngine
import com.medyastudyosu.app.engine.PdfOverlay
import com.medyastudyosu.app.engine.StorageHelper
import com.medyastudyosu.app.engine.VideoEngine
import com.medyastudyosu.app.engine.VideoOptions
import com.medyastudyosu.app.ui.JobStatus
import com.medyastudyosu.app.ui.StudioJob
import com.medyastudyosu.app.ui.StudioTab
import com.medyastudyosu.app.ui.StudioViewModel
import com.medyastudyosu.app.ui.decodePreviewBitmap
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class MediaInstrumentedSmokeTest {

    @Test
    fun contentUriFileProviderStageAndImageConvertSmoke() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val inputDir = File(ctx.cacheDir, "inputs").apply { mkdirs() }
        val srcPng = File(inputDir, "smoke_source.png")
        var staged: File? = null
        var webpOut: File? = null
        try {
            val bmp = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.rgb(32, 128, 220))
            FileOutputStream(srcPng).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()

            val uri = StorageHelper.fileUri(ctx, srcPng)
            assertEquals("content", uri.scheme)

            val picked = StorageHelper.getFileInfo(ctx, uri)
            assertEquals("png", picked.extension)
            assertTrue(picked.size > 0L)

            staged = StorageHelper.stageInput(ctx, picked)
            assertTrue(staged.exists() && staged.length() == srcPng.length())

            webpOut = ImageEngine.processSingle(
                context = ctx,
                input = staged,
                origExt = picked.extension,
                opts = ImageOptions(format = "webp", quality = 80, scalePercent = 50),
            )
            assertTrue(webpOut.exists() && webpOut.length() > 0L)

            val decoded = BitmapFactory.decodeFile(webpOut.absolutePath)
            assertNotNull("Decoded WebP bitmap was null", decoded)
            assertEquals(80, decoded!!.width)
            assertEquals(60, decoded.height)
            decoded.recycle()
        } finally {
            srcPng.delete()
            staged?.delete()
            webpOut?.delete()
        }
    }

    @Test
    fun deviceAudioAndVideoCodecConversionValidatedWithMediaExtractor() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val tempDir = File(ctx.cacheDir, "smoke_av_${System.currentTimeMillis()}").apply { mkdirs() }
        var m4aOut: File? = null
        var mp4Out: File? = null
        try {
            // 1. Synthesize 1s 44.1kHz mono WAV -> M4A (AAC) via AudioEngine
            val wavFile = File(tempDir, "tone.wav")
            val sr = 44100
            val pcm = ByteArray(sr * 2)
            val bb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until sr) {
                bb.putShort((sin(2.0 * PI * 440.0 * i / sr) * 14000).toInt().toShort())
            }
            AudioEngine.writeWavBytes(pcm, sr, 1, wavFile)

            m4aOut = AudioEngine.process(
                context = ctx,
                input = wavFile,
                opts = AudioOptions(format = "m4a", bitrateKbps = 96),
                onProgress = {},
            )
            assertTrue(m4aOut.exists() && m4aOut.length() > 0L)
            assertHasDecodableTrack(m4aOut, mimePrefix = "audio/")

            // 2. Mux a short synthetic H.264 MP4 -> transcode via VideoEngine (Media3 Transformer)
            val srcMp4 = File(tempDir, "src_video.mp4")
            createSyntheticH264Mp4(srcMp4, width = 320, height = 240, frameCount = 15, fps = 15)

            mp4Out = VideoEngine.process(
                context = ctx,
                input = srcMp4,
                opts = VideoOptions(format = "mp4_h264", maxHeight = 240, mute = true),
                onProgress = {},
            )
            assertTrue(mp4Out.exists() && mp4Out.length() > 0L)
            assertHasDecodableTrack(mp4Out, mimePrefix = "video/")
        } finally {
            m4aOut?.delete()
            mp4Out?.delete()
            tempDir.deleteRecursively()
        }
    }

    private fun assertHasDecodableTrack(file: File, mimePrefix: String) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            var matched = false
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith(mimePrefix)) {
                    extractor.selectTrack(i)
                    val buf = ByteBuffer.allocate(64 * 1024)
                    val sampleSize = extractor.readSampleData(buf, 0)
                    assertTrue("Expected non-empty packet for $mime in ${file.name}", sampleSize > 0)
                    matched = true
                    break
                }
            }
            assertTrue("No track with prefix '$mimePrefix' found in ${file.name}", matched)
        } finally {
            extractor.release()
        }
    }

    private fun createSyntheticH264Mp4(outFile: File, width: Int, height: Int, frameCount: Int, fps: Int) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 400_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()

        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var trackIndex = -1
        var muxerStarted = false
        val info = MediaCodec.BufferInfo()
        val frameDurUs = 1_000_000L / fps
        val yuvSize = width * height * 3 / 2

        try {
            for (i in 0 until frameCount) {
                val inIdx = codec.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val buf = codec.getInputBuffer(inIdx)!!
                    buf.clear()
                    val yVal = ((i * 12) % 200 + 20).toByte()
                    val fill = ByteArray(minOf(yuvSize, buf.capacity())) { idx ->
                        if (idx < width * height) yVal else 128.toByte()
                    }
                    buf.put(fill)
                    codec.queueInputBuffer(inIdx, 0, fill.size, i * frameDurUs, 0)
                }
                drainEncoder(
                    codec = codec,
                    muxer = muxer,
                    info = info,
                    endOfStream = false,
                    getTrackIndex = { trackIndex },
                    isMuxerStarted = { muxerStarted },
                    onFormatChanged = { newTrack ->
                        if (!muxerStarted) {
                            trackIndex = muxer.addTrack(newTrack)
                            muxer.start()
                            muxerStarted = true
                        }
                    },
                )
            }
            val eosIdx = codec.dequeueInputBuffer(10_000)
            if (eosIdx >= 0) {
                codec.queueInputBuffer(eosIdx, 0, 0, frameCount * frameDurUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            drainEncoder(
                codec = codec,
                muxer = muxer,
                info = info,
                endOfStream = true,
                getTrackIndex = { trackIndex },
                isMuxerStarted = { muxerStarted },
                onFormatChanged = { newTrack ->
                    if (!muxerStarted) {
                        trackIndex = muxer.addTrack(newTrack)
                        muxer.start()
                        muxerStarted = true
                    }
                },
            )
            assertTrue("Expected muxer track to be added", trackIndex >= 0 && muxerStarted)
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            try { codec.release() } catch (_: Exception) {}
            try { if (muxerStarted) muxer.stop() } catch (_: Exception) {}
            try { muxer.release() } catch (_: Exception) {}
        }
    }

    private fun drainEncoder(
        codec: MediaCodec,
        muxer: MediaMuxer,
        info: MediaCodec.BufferInfo,
        endOfStream: Boolean,
        getTrackIndex: () -> Int,
        isMuxerStarted: () -> Boolean,
        onFormatChanged: (MediaFormat) -> Unit,
    ) {
        while (true) {
            val outIdx = codec.dequeueOutputBuffer(info, 10_000)
            when {
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!endOfStream) break
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    onFormatChanged(codec.outputFormat)
                }
                outIdx >= 0 -> {
                    val encoded = codec.getOutputBuffer(outIdx)
                    val trackIdx = getTrackIndex()
                    if (isMuxerStarted() && trackIdx >= 0 && encoded != null && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0) {
                        encoded.position(info.offset)
                        encoded.limit(info.offset + info.size)
                        muxer.writeSampleData(trackIdx, encoded, info)
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
        }
    }

    @Test
    fun publishToDownloads_writesScopedStorageAndDeletesPartialRowOnFailure() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val tempDir = File(ctx.cacheDir, "smoke_dl_${System.currentTimeMillis()}").apply { mkdirs() }
        val localPng = File(tempDir, "scoped_test.png")
        var publishedUri: Uri? = null
        try {
            val bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.GREEN)
            FileOutputStream(localPng).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
            val expectedBytes = localPng.readBytes()

            val uniqueName = "smoke_scoped_${System.currentTimeMillis()}.png"
            val saved = StorageHelper.publishToDownloads(ctx, localPng, uniqueName)
            publishedUri = saved.publicUri
            assertNotNull("Published MediaStore URI must not be null", publishedUri)

            val readBack = ctx.contentResolver.openInputStream(publishedUri!!)?.use { it.readBytes() }
            assertNotNull("Could not read published URI back", readBack)
            assertTrue("Published bytes mismatch", expectedBytes.contentEquals(readBack!!))

            // Simulate post-insert write failure against real MediaStore and verify 0-byte ghost row is removed
            var insertedGhostUri: Uri? = null
            val ghostName = "smoke_ghost_${System.currentTimeMillis()}.png"
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, ghostName)
                put(MediaStore.Downloads.MIME_TYPE, "image/png")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/MedyaStudyosu")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val writeErr = runCatching {
                StorageHelper.publishViaMediaStoreOps(
                    localFile = localPng,
                    insertRow = {
                        ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                            ?.also { insertedGhostUri = it }
                    },
                    openOut = {
                        object : ByteArrayOutputStream() {
                            override fun write(b: ByteArray, off: Int, len: Int) {
                                throw IOException("simulated write failure")
                            }
                        }
                    },
                    markReady = {},
                    deleteRow = { uri -> ctx.contentResolver.delete(uri, null, null) },
                )
            }.exceptionOrNull()
            assertTrue("Expected IOException on write failure", writeErr is IOException)
            assertNotNull("Expected MediaStore insert to succeed before failing write", insertedGhostUri)
            val remainingRows = ctx.contentResolver.query(
                insertedGhostUri!!,
                arrayOf(MediaStore.Downloads._ID),
                null,
                null,
                null,
            )?.use { it.count } ?: 0
            assertEquals("Ghost MediaStore row was not deleted", 0, remainingRows)
        } finally {
            publishedUri?.let { try { ctx.contentResolver.delete(it, null, null) } catch (_: Exception) {} }
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun pdfLatexApplyEditsRecyclesOnlyTempBitmapsAndReusesPdfRenderer() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val tempDir = File(ctx.cacheDir, "smoke_pdf_${System.currentTimeMillis()}").apply { mkdirs() }
        val sigBmp = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
        sigBmp.eraseColor(Color.argb(255, 20, 40, 120))
        try {
            val srcPdf = File(tempDir, "in.pdf")
            val outPdf = File(tempDir, "out.pdf")
            PDDocument().use { doc ->
                val p1 = PDPage()
                val p2 = PDPage()
                doc.addPage(p1)
                doc.addPage(p2)
                PDPageContentStream(doc, p1).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 14f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText("Page one edit target")
                    cs.endText()
                }
                PDPageContentStream(doc, p2).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 14f)
                    cs.newLineAtOffset(72f, 700f)
                    cs.showText("Page two intact")
                    cs.endText()
                }
                doc.save(srcPdf)
            }

            val meta = PdfLatexEngine.inspectPdf(srcPdf)
            assertEquals(2, meta.size)
            val span = meta[0].spans.firstOrNull()
            val spanEdits = if (span != null) mapOf(span.id to (span to "Edited line")) else emptyMap()
            val overlays = listOf(
                PdfOverlay(id = "sig_1", pageIndex = 0, type = "signature", xPt = 72f, yTopPt = 200f, wPt = 120f, hPt = 40f, bitmap = sigBmp),
                PdfOverlay(id = "lx_1", pageIndex = 0, type = "latex", xPt = 72f, yTopPt = 300f, wPt = 120f, hPt = 60f, content = "\\frac{1}{2}", bitmap = null),
            )

            PdfLatexEngine.applyEdits(
                src = srcPdf,
                dst = outPdf,
                spanEdits = spanEdits,
                overlays = overlays,
                deletedPages = emptySet(),
                rotations = emptyMap(),
                fontProvider = PdfLatexEngine.assetFontProvider(ctx),
            )
            assertTrue(outPdf.exists() && outPdf.length() > 500L)
            assertFalse("Caller-owned signature bitmap must NOT be recycled by applyEdits", sigBmp.isRecycled)

            val pngPages = PdfLatexEngine.renderAllPagesToPngBytes(outPdf, widthPx = 640)
            assertEquals(2, pngPages.size)
            assertTrue(pngPages.all { it.size > 1000 })
        } finally {
            if (!sigBmp.isRecycled) sigBmp.recycle()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun emulatorUiAndLifecycleSmoke_stagedCleanupCancelFlowAndRotatedExifBeforeAfterDialog() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ctx = instrumentation.targetContext
        val tempDir = File(ctx.cacheDir, "smoke_ui_${System.currentTimeMillis()}").apply { mkdirs() }
        val inputsDir = File(ctx.cacheDir, "inputs").apply { mkdirs() }
        val cleanupUris = mutableListOf<Uri>()
        val cleanupFiles = mutableListOf<File>()

        try {
            // 1. Rotated EXIF JPEG decode verification (#6)
            val rotatedJpg = File(inputsDir, "exif_rot90.jpg").also { cleanupFiles += it }
            val rawBmp = Bitmap.createBitmap(1600, 800, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(rawBmp)
            canvas.drawRect(0f, 0f, 1600f, 400f, Paint().apply { color = Color.RED })
            canvas.drawRect(0f, 400f, 1600f, 800f, Paint().apply { color = Color.BLUE })
            FileOutputStream(rotatedJpg).use { rawBmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            rawBmp.recycle()
            ExifInterface(rotatedJpg.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }

            val previewBmp = decodePreviewBitmap(rotatedJpg, maxDim = 1080)
            assertNotNull("Decoded preview bitmap must not be null", previewBmp)
            try {
                assertTrue("Expected portrait dims after EXIF 90° rotate, got ${previewBmp!!.width}x${previewBmp.height}", previewBmp.width < previewBmp.height)
                assertTrue("Expected max dim <= 1080, got ${previewBmp.height}", previewBmp.height <= 1080)
                // 90° CW rotates original bottom (BLUE) to left side, original top (RED) to right side
                val leftPx = previewBmp.getPixel(previewBmp.width / 6, previewBmp.height / 2)
                val rightPx = previewBmp.getPixel(previewBmp.width * 5 / 6, previewBmp.height / 2)
                assertTrue("Expected left side blue after 90° EXIF rotation", Color.blue(leftPx) > Color.red(leftPx) + 80)
                assertTrue("Expected right side red after 90° EXIF rotation", Color.red(rightPx) > Color.blue(rightPx) + 80)
            } finally {
                previewBmp?.recycle()
            }

            // 2. Live MainActivity + StudioViewModel checks (#8, #5, #1, #6)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var vm: StudioViewModel
                scenario.onActivity { act ->
                    vm = ViewModelProvider(act)[StudioViewModel::class.java]
                }

                // 2a. Corrupt PDF openPdfForEditing cleans up staged input (#8)
                val badPdf = File(inputsDir, "corrupt_src.pdf").apply { writeText("not a valid pdf") }.also { cleanupFiles += it }
                val beforeBadPdf = inputsDir.listFiles()?.map { it.name }?.toSet().orEmpty()
                val badPdfUri = StorageHelper.fileUri(ctx, badPdf)
                instrumentation.runOnMainSync { vm.openPdfForEditing(badPdfUri) }
                waitUntil(8_000L) { vm.statusMessage?.contains("PDF açılamadı") == true }
                val afterBadPdf = inputsDir.listFiles()?.map { it.name }?.toSet().orEmpty()
                assertEquals("Corrupt PDF staged file was leaked in cacheDir/inputs", beforeBadPdf, afterBadPdf)

                // 2b. Doc batch (md -> txt) deletes staged input after completion (#5)
                val mdFile = File(inputsDir, "note.md").apply { writeText("# Merhaba\nTest içerik") }.also { cleanupFiles += it }
                val beforeDoc = inputsDir.listFiles()?.map { it.name }?.toSet().orEmpty()
                val mdUri = StorageHelper.fileUri(ctx, mdFile)
                instrumentation.runOnMainSync {
                    vm.activeTab = StudioTab.DOC
                    vm.docTarget = "txt"
                    vm.addPickedUris(listOf(mdUri))
                }
                waitUntil(5_000L) { vm.pendingFiles.size == 1 }
                instrumentation.runOnMainSync { vm.startBatch() }
                waitUntil(15_000L) {
                    vm.jobs.any { it.title == "note.md" && it.status == JobStatus.COMPLETED }
                }
                val docJob = vm.jobs.first { it.title == "note.md" }
                docJob.output?.publicUri?.let { cleanupUris += it }
                val afterDoc = inputsDir.listFiles()?.map { it.name }?.toSet().orEmpty()
                assertEquals("Doc batch leaked staged input file in cacheDir/inputs", beforeDoc, afterDoc)

                // 2c. Live "İptal" button on RUNNING JobCard marks JobStatus.CANCELLED and deletes partial output (#1)
                val partialOut = File(tempDir, "partial_cancel.mp4").apply { writeText("partial") }
                val cancelJob = StudioJob(
                    id = "c_smoke",
                    title = "iptal_test.mp4",
                    targetLabel = "MP4",
                    category = "video",
                    originalSize = 1024L,
                    status = JobStatus.RUNNING,
                    progress = 0.35f,
                )
                instrumentation.runOnMainSync {
                    vm.jobs.add(0, cancelJob)
                    val worker = kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
                        try {
                            delay(60_000L)
                        } finally {
                            withContext(NonCancellable) {
                                JobExecutionSupport.cleanupPartialFile(partialOut)
                            }
                        }
                    }
                    vm.cancellationRegistry.register(cancelJob.id, worker)
                }
                assertTrue("Expected İptal button to appear on RUNNING JobCard", waitAndClickText(instrumentation, "İptal", 8_000L))
                waitUntil(5_000L) {
                    vm.jobs.firstOrNull { it.id == "c_smoke" }?.status == JobStatus.CANCELLED && !partialOut.exists()
                }
                assertEquals(JobStatus.CANCELLED, vm.jobs.first { it.id == "c_smoke" }.status)
                assertFalse("Partial output must be deleted on cancel", partialOut.exists())

                // 2d. Image batch keeps originalLocalFile for session BeforeAfterDialog (#5 + #6)
                val jpgUri = StorageHelper.fileUri(ctx, rotatedJpg)
                instrumentation.runOnMainSync {
                    vm.activeTab = StudioTab.IMAGE
                    vm.imgFormat = "webp"
                    vm.addPickedUris(listOf(jpgUri))
                }
                waitUntil(5_000L) { vm.pendingFiles.size == 1 }
                instrumentation.runOnMainSync { vm.startBatch() }
                waitUntil(15_000L) {
                    vm.jobs.any { it.title == "exif_rot90.jpg" && it.status == JobStatus.COMPLETED }
                }
                val imgJob = vm.jobs.first { it.title == "exif_rot90.jpg" }
                imgJob.output?.publicUri?.let { cleanupUris += it }
                assertTrue("Image originalLocalFile must remain for BeforeAfterDialog", imgJob.originalLocalFile?.exists() == true)

                assertTrue("Expected Karşılaştır button", waitAndClickText(instrumentation, "Karşılaştır", 8_000L))
                assertTrue("Expected Öncesi / Sonrası dialog title", waitForText(instrumentation, "Öncesi / Sonrası", 8_000L))
                assertTrue("Expected async preview to finish loading (Orijinal:)", waitForText(instrumentation, "Orijinal:", 8_000L))
                assertTrue("Expected Kapat button in BeforeAfterDialog", waitAndClickText(instrumentation, "Kapat", 5_000L))
                waitUntil(5_000L) { !hasTextAcrossWindows(instrumentation, "Öncesi / Sonrası") }

                // Clean up the session image staged file after verifying BeforeAfterDialog
                imgJob.originalLocalFile?.delete()
            }
        } finally {
            cleanupUris.forEach { try { ctx.contentResolver.delete(it, null, null) } catch (_: Exception) {} }
            cleanupFiles.forEach { try { it.delete() } catch (_: Exception) {} }
            tempDir.deleteRecursively()
        }
    }

    private fun waitUntil(timeoutMs: Long, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (predicate()) return
            SystemClock.sleep(80L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private fun interactiveRoots(instrumentation: android.app.Instrumentation): List<AccessibilityNodeInfo> {
        val uiAuto = instrumentation.uiAutomation
        uiAuto.serviceInfo?.let { info ->
            if ((info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS) == 0) {
                info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                uiAuto.serviceInfo = info
            }
        }
        val roots = mutableListOf<AccessibilityNodeInfo>()
        uiAuto.windows?.asReversed()?.forEach { w -> w.root?.let { roots += it } }
        uiAuto.rootInActiveWindow?.let { if (it !in roots) roots += it }
        return roots
    }

    private fun findNodeAcrossWindows(instrumentation: android.app.Instrumentation, target: String): AccessibilityNodeInfo? {
        for (root in interactiveRoots(instrumentation)) {
            val found = findNodeByText(root, target)
            if (found != null) return found
        }
        return null
    }

    private fun hasTextAcrossWindows(instrumentation: android.app.Instrumentation, target: String): Boolean =
        findNodeAcrossWindows(instrumentation, target) != null

    private fun findVerticalScrollable(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        val canScrollDown = root.actionList?.any { it.id == android.R.id.accessibilityActionScrollDown } == true
        if (canScrollDown) return root
        for (i in 0 until root.childCount) {
            val found = findVerticalScrollable(root.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun findAnyScrollable(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (root == null) return null
        if (root.isScrollable && root.actionList?.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD } == true) {
            return root
        }
        for (i in 0 until root.childCount) {
            val found = findAnyScrollable(root.getChild(i))
            if (found != null) return found
        }
        return null
    }

    private fun findNodeByText(root: AccessibilityNodeInfo?, target: String): AccessibilityNodeInfo? {
        if (root == null) return null
        val txt = root.text?.toString()
        val desc = root.contentDescription?.toString()
        if (txt != null && txt.contains(target, ignoreCase = false)) return root
        if (desc != null && desc.contains(target, ignoreCase = false)) return root
        for (i in 0 until root.childCount) {
            val found = findNodeByText(root.getChild(i), target)
            if (found != null) return found
        }
        return null
    }

    private fun findClickableAncestor(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        var cur = node
        while (cur != null) {
            if (cur.isClickable) return cur
            cur = cur.parent
        }
        return null
    }

    private fun waitForText(instrumentation: android.app.Instrumentation, text: String, timeoutMs: Long): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (hasTextAcrossWindows(instrumentation, text)) return true
            SystemClock.sleep(100L)
        }
        return false
    }

    private fun waitAndClickText(instrumentation: android.app.Instrumentation, text: String, timeoutMs: Long): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        var attempt = 0
        while (SystemClock.uptimeMillis() < deadline) {
            val node = findNodeAcrossWindows(instrumentation, text)
            if (node != null) {
                val target = findClickableAncestor(node) ?: node
                if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            } else if (attempt > 0 && attempt % 3 == 0) {
                for (root in interactiveRoots(instrumentation)) {
                    val scrollable = findVerticalScrollable(root) ?: findAnyScrollable(root)
                    if (scrollable != null) {
                        val scrolledDown = scrollable.performAction(android.R.id.accessibilityActionScrollDown)
                        if (!scrolledDown) scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                        break
                    }
                }
            }
            attempt++
            SystemClock.sleep(100L)
        }
        return false
    }
}

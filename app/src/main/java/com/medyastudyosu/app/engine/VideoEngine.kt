package com.medyastudyosu.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

data class VideoOptions(
    val format: String = "mp4_h264", // mp4_h264 | mp4_h265 | gif | thumb_jpg
    val maxHeight: Int = 0, // 0 = original
    val targetMb: Double? = null,
    val startSec: Double? = null,
    val endSec: Double? = null,
    val mute: Boolean = false,
    val rotateDeg: Int = 0,
    val gifFps: Int = 10,
)

data class VideoProbe(
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val hasAudio: Boolean,
)

object VideoEngine {

    internal data class VideoTranscodePlan(
        val targetMime: String,
        val startMs: Long?,
        val endMs: Long?,
        val effectiveDurationSec: Double,
        val targetVideoBitrateBps: Int?,
        val targetMaxHeight: Int?,
        val rotationDeg: Int,
    )

    internal data class GifEncodePlan(
        val startMs: Long,
        val endMs: Long,
        val fps: Int,
        val stepMs: Long,
        val frameCount: Int,
        val outWidth: Int,
        val outHeight: Int,
        val delayCs: Int,
    )

    internal fun buildTranscodePlan(probeInfo: VideoProbe, opts: VideoOptions): VideoTranscodePlan {
        val fmt = opts.format.trim().lowercase(Locale.ROOT)
        val targetMime = if (fmt == "mp4_h265") MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264
        val startMs = opts.startSec?.takeIf { it.isFinite() && it > 0.0 }?.let { (it * 1000).toLong() }
        val endMs = opts.endSec?.takeIf { it.isFinite() && it > 0.0 }
            ?.takeIf { opts.startSec == null || it > opts.startSec }
            ?.let { (it * 1000).toLong() }

        val effStartMs = startMs ?: 0L
        val effEndMs = endMs ?: probeInfo.durationMs
        val effDurSec = ((effEndMs - effStartMs).coerceAtLeast(1000L)) / 1000.0

        val targetVideoBitrateBps = opts.targetMb
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?.let { mb ->
                val totalBits = mb * 8_388_608.0 * 0.94
                val audioBps = if (opts.mute || !probeInfo.hasAudio) 0 else 128_000
                ((totalBits / effDurSec) - audioBps).toInt().coerceAtLeast(150_000)
            }

        val targetMaxHeight = if (opts.maxHeight > 0 && (probeInfo.height <= 0 || probeInfo.height > opts.maxHeight)) {
            opts.maxHeight
        } else {
            null
        }

        val rotationDeg = ((opts.rotateDeg % 360) + 360) % 360

        return VideoTranscodePlan(
            targetMime = targetMime,
            startMs = startMs,
            endMs = endMs,
            effectiveDurationSec = effDurSec,
            targetVideoBitrateBps = targetVideoBitrateBps,
            targetMaxHeight = targetMaxHeight,
            rotationDeg = rotationDeg,
        )
    }

    internal fun buildGifPlan(
        totalDurationMs: Long,
        srcWidth: Int,
        srcHeight: Int,
        opts: VideoOptions,
    ): GifEncodePlan {
        val safeTotalMs = totalDurationMs.coerceAtLeast(200L)
        val startMs = ((opts.startSec?.takeIf { it.isFinite() } ?: 0.0) * 1000).toLong().coerceIn(0L, safeTotalMs)
        val rawEnd = opts.endSec?.takeIf { it.isFinite() && it > 0.0 }
        val endMs = if (rawEnd != null) {
            (rawEnd * 1000).toLong().coerceIn(minOf(startMs + 200L, safeTotalMs), safeTotalMs)
        } else {
            minOf(safeTotalMs, startMs + 10_000L)
        }
        val fps = opts.gifFps.coerceIn(5, 15)
        val stepMs = 1000L / fps
        val frameCount = (((endMs - startMs) / stepMs).toInt() + 1).coerceIn(1, 150)
        val targetW = if (opts.maxHeight in 1..480) 360 else 440
        val ratio = targetW.toFloat() / srcWidth.coerceAtLeast(1)
        val outH = (srcHeight.coerceAtLeast(1) * ratio).roundToInt().coerceAtLeast(1)
        val delayCs = (100 / fps).coerceAtLeast(4)
        return GifEncodePlan(
            startMs = startMs,
            endMs = endMs,
            fps = fps,
            stepMs = stepMs,
            frameCount = frameCount,
            outWidth = targetW,
            outHeight = outH,
            delayCs = delayCs,
        )
    }

    fun probe(input: File): VideoProbe {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(input.absolutePath)
            val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val w = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val hasAudio = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
            VideoProbe(dur, w, h, hasAudio)
        } catch (_: Exception) {
            VideoProbe(0L, 0, 0, false)
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }
    }

    @OptIn(UnstableApi::class)
    suspend fun process(
        context: Context,
        input: File,
        opts: VideoOptions,
        onProgress: (Float) -> Unit,
    ): File {
        val fmt = opts.format.lowercase(Locale.ROOT)
        if (fmt == "gif") {
            return withContext(Dispatchers.Default) {
                videoToGif(context, input, opts, onProgress)
            }
        }
        if (fmt == "thumb_jpg") {
            return withContext(Dispatchers.Default) {
                extractThumbnail(context, input, opts, onProgress)
            }
        }

        val probeInfo = probe(input)
        val outFile = StorageHelper.newTempOutputFile(context, input.nameWithoutExtension, "mp4")
        val plan = buildTranscodePlan(probeInfo, opts)

        try {
            transcodeMedia3(context, input, outFile, plan, opts, plan.targetMime, onProgress)
        } catch (ce: CancellationException) {
            JobExecutionSupport.cleanupPartialFile(outFile)
            throw ce
        } catch (ex: Exception) {
            if (plan.targetMime == MimeTypes.VIDEO_H265) {
                JobExecutionSupport.cleanupPartialFile(outFile)
                try {
                    transcodeMedia3(context, input, outFile, plan, opts, MimeTypes.VIDEO_H264, onProgress)
                } catch (fallbackEx: Exception) {
                    JobExecutionSupport.cleanupPartialFile(outFile)
                    throw fallbackEx
                }
            } else {
                JobExecutionSupport.cleanupPartialFile(outFile)
                throw ex
            }
        }
        return outFile
    }

    @OptIn(UnstableApi::class)
    private suspend fun transcodeMedia3(
        context: Context,
        input: File,
        outFile: File,
        plan: VideoTranscodePlan,
        opts: VideoOptions,
        videoMime: String,
        onProgress: (Float) -> Unit,
    ) = suspendCancellableCoroutine { cont ->
        val mainHandler = Handler(Looper.getMainLooper())
        mainHandler.post {
            val clipBuilder = MediaItem.ClippingConfiguration.Builder()
            if (plan.startMs != null) {
                clipBuilder.setStartPositionMs(plan.startMs)
            }
            if (plan.endMs != null) {
                clipBuilder.setEndPositionMs(plan.endMs)
            }
            val mediaItem = MediaItem.Builder()
                .setUri(Uri.fromFile(input))
                .setClippingConfiguration(clipBuilder.build())
                .build()

            val videoEffects = mutableListOf<Effect>()
            if (plan.rotationDeg != 0) {
                videoEffects += ScaleAndRotateTransformation.Builder()
                    .setRotationDegrees(plan.rotationDeg.toFloat())
                    .build()
            }
            if (plan.targetMaxHeight != null) {
                videoEffects += Presentation.createForHeight(plan.targetMaxHeight)
            }

            val editedItem = EditedMediaItem.Builder(mediaItem)
                .setRemoveAudio(opts.mute)
                .setEffects(Effects(emptyList(), videoEffects))
                .build()

            val encoderFactoryBuilder = androidx.media3.transformer.DefaultEncoderFactory.Builder(context)
            if (plan.targetVideoBitrateBps != null) {
                encoderFactoryBuilder.setRequestedVideoEncoderSettings(
                    VideoEncoderSettings.Builder().setBitrate(plan.targetVideoBitrateBps).build()
                )
            }

            val progressHolder = ProgressHolder()
            lateinit var transformer: Transformer
            val pollRunnable = object : Runnable {
                override fun run() {
                    if (!cont.isActive) return
                    val state = transformer.getProgress(progressHolder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress((progressHolder.progress / 100f).coerceIn(0f, 0.99f))
                    }
                    mainHandler.postDelayed(this, 220)
                }
            }

            transformer = Transformer.Builder(context)
                .setVideoMimeType(videoMime)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(encoderFactoryBuilder.build())
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        mainHandler.removeCallbacks(pollRunnable)
                        onProgress(1f)
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException,
                    ) {
                        mainHandler.removeCallbacks(pollRunnable)
                        if (cont.isActive) cont.resumeWithException(exportException)
                    }
                })
                .build()

            cont.invokeOnCancellation {
                mainHandler.post {
                    mainHandler.removeCallbacks(pollRunnable)
                    try { transformer.cancel() } catch (_: Exception) {}
                    JobExecutionSupport.cleanupPartialFile(outFile)
                }
            }

            transformer.start(editedItem, outFile.absolutePath)
            mainHandler.postDelayed(pollRunnable, 220)
        }
    }

    private fun videoToGif(
        context: Context,
        input: File,
        opts: VideoOptions,
        onProgress: (Float) -> Unit,
    ): File {
        val outFile = StorageHelper.newTempOutputFile(context, input.nameWithoutExtension, "gif")
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(input.absolutePath)
            val totalMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 3000L
            val initialStartMs = ((opts.startSec ?: 0.0) * 1000).toLong().coerceIn(0L, totalMs)
            val first = mmr.getFrameAtTime(initialStartMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: error("Videodan kare alınamadı.")
            val plan = buildGifPlan(totalMs, first.width, first.height, opts)
            first.recycle()

            val outW = plan.outWidth
            val outH = plan.outHeight
            val encoder = GifEncoder(outW, outH, delayCs = plan.delayCs, loopCount = 0)
            val pixels = IntArray(outW * outH)
            FileOutputStream(outFile).use { fos ->
                encoder.start(fos)
                for (i in 0 until plan.frameCount) {
                    val tUs = (plan.startMs + i * plan.stepMs) * 1000L
                    val raw = mmr.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
                    val scaled = Bitmap.createScaledBitmap(raw, outW, outH, true)
                    scaled.getPixels(pixels, 0, outW, 0, 0, outW, outH)
                    encoder.addFrame(fos, pixels)
                    if (scaled !== raw) scaled.recycle()
                    raw.recycle()
                    onProgress((i + 1f) / plan.frameCount)
                }
                encoder.finish(fos)
            }
            return outFile
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }
    }

    private fun extractThumbnail(
        context: Context,
        input: File,
        opts: VideoOptions,
        onProgress: (Float) -> Unit,
    ): File {
        val outFile = StorageHelper.newTempOutputFile(context, "${input.nameWithoutExtension}_kapak", "jpg")
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(input.absolutePath)
            val durMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val atMs = ((opts.startSec ?: (durMs / 2000.0)) * 1000).toLong().coerceIn(0L, durMs)
            val frame = mmr.getFrameAtTime(atMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: error("Kapak karesi çıkarılamadı.")
            FileOutputStream(outFile).use { frame.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            frame.recycle()
            onProgress(1f)
            return outFile
        } finally {
            try { mmr.release() } catch (_: Exception) {}
        }
    }
}

package com.medyastudyosu.app.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import de.sciss.jump3r.mp3.BitStream
import de.sciss.jump3r.mp3.GainAnalysis
import de.sciss.jump3r.mp3.ID3Tag
import de.sciss.jump3r.mp3.Lame
import de.sciss.jump3r.mp3.MPEGMode
import de.sciss.jump3r.mp3.Presets
import de.sciss.jump3r.mp3.Quantize
import de.sciss.jump3r.mp3.QuantizePVT
import de.sciss.jump3r.mp3.Reservoir
import de.sciss.jump3r.mp3.Takehiro
import de.sciss.jump3r.mp3.VBRTag
import de.sciss.jump3r.mp3.VbrMode
import de.sciss.jump3r.mp3.Version
import de.sciss.jump3r.mpg.Common
import de.sciss.jump3r.mpg.Interface
import de.sciss.jump3r.mpg.MPGLib
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class AudioOptions(
    val format: String = "mp3", // mp3 | m4a | wav
    val bitrateKbps: Int = 128,
    val mono: Boolean = false,
    val startSec: Double? = null,
    val endSec: Double? = null,
)

object AudioEngine {

    internal fun resolveAudioFormat(rawFormat: String): String {
        return when (rawFormat.trim().trimStart('.').lowercase(Locale.ROOT)) {
            "m4a", "aac" -> "m4a"
            "wav" -> "wav"
            else -> "mp3"
        }
    }

    internal fun clampMp3BitrateKbps(bitrateKbps: Int): Int = bitrateKbps.coerceIn(64, 320)

    internal fun clampAacBitrateBps(bitrateKbps: Int): Int = bitrateKbps.coerceIn(32, 320) * 1000

    suspend fun process(
        context: Context,
        input: File,
        opts: AudioOptions,
        onProgress: (Float) -> Unit,
    ): File {
        return when (resolveAudioFormat(opts.format)) {
            "m4a" -> encodeM4a(context, input, opts, onProgress)
            "wav" -> withContext(Dispatchers.Default) { encodeWav(context, input, opts, onProgress) }
            else -> withContext(Dispatchers.Default) { encodeMp3(context, input, opts, onProgress) }
        }
    }

    @OptIn(UnstableApi::class)
    private suspend fun encodeM4a(
        context: Context,
        input: File,
        opts: AudioOptions,
        onProgress: (Float) -> Unit,
    ): File = suspendCancellableCoroutine { cont ->
        val outFile = StorageHelper.newTempOutputFile(context, input.nameWithoutExtension, "m4a")
        val mainHandler = Handler(Looper.getMainLooper())
        mainHandler.post {
            val clip = MediaItem.ClippingConfiguration.Builder().apply {
                if (opts.startSec != null && opts.startSec > 0) setStartPositionMs((opts.startSec * 1000).toLong())
                if (opts.endSec != null && opts.endSec > 0) setEndPositionMs((opts.endSec * 1000).toLong())
            }.build()
            val item = MediaItem.Builder().setUri(Uri.fromFile(input)).setClippingConfiguration(clip).build()
            val edited = EditedMediaItem.Builder(item).setRemoveVideo(true).build()
            val encFactory = DefaultEncoderFactory.Builder(context)
                .setRequestedAudioEncoderSettings(
                    AudioEncoderSettings.Builder().setBitrate(clampAacBitrateBps(opts.bitrateKbps)).build()
                ).build()
            val holder = ProgressHolder()
            lateinit var tr: Transformer
            val poll = object : Runnable {
                override fun run() {
                    if (!cont.isActive) return
                    if (tr.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress((holder.progress / 100f).coerceIn(0f, 0.99f))
                    }
                    mainHandler.postDelayed(this, 220)
                }
            }
            tr = Transformer.Builder(context)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(encFactory)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        mainHandler.removeCallbacks(poll)
                        onProgress(1f)
                        if (cont.isActive) cont.resume(outFile)
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        mainHandler.removeCallbacks(poll)
                        JobExecutionSupport.cleanupPartialFile(outFile)
                        if (cont.isActive) cont.resumeWithException(exportException)
                    }
                }).build()

            cont.invokeOnCancellation {
                mainHandler.post {
                    mainHandler.removeCallbacks(poll)
                    try { tr.cancel() } catch (_: Exception) {}
                    JobExecutionSupport.cleanupPartialFile(outFile)
                }
            }
            tr.start(edited, outFile.absolutePath)
            mainHandler.postDelayed(poll, 220)
        }
    }

    private fun decodeToPcm16(input: File, opts: AudioOptions, onProgress: (Float) -> Unit): Triple<ByteArray, Int, Int> {
        val extractor = MediaExtractor()
        extractor.setDataSource(input.absolutePath)
        var trackIndex = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) {
                trackIndex = i
                format = f
                break
            }
        }
        if (trackIndex < 0 || format == null) {
            extractor.release()
            error("Dosyada ses kanalı bulunamadı.")
        }
        extractor.selectTrack(trackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val totalUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        val startUs = ((opts.startSec ?: 0.0) * 1_000_000).toLong().coerceAtLeast(0L)
        val endUs = if (opts.endSec != null && opts.endSec > 0) (opts.endSec * 1_000_000).toLong() else totalUs
        if (startUs > 0) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

        var sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 44100
        var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val pcmOut = ByteArrayOutputStream()
        val info = MediaCodec.BufferInfo()
        var eosIn = false
        var eosOut = false

        try {
            while (!eosOut) {
                if (!eosIn) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val buf = codec.getInputBuffer(inIdx)!!
                        val read = extractor.readSampleData(buf, 0)
                        val pts = extractor.sampleTime
                        if (read < 0 || (endUs > 0 && pts > endUs)) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            eosIn = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, read, pts, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)!!
                        val chunk = ByteArray(info.size)
                        outBuf.position(info.offset)
                        outBuf.get(chunk)
                        if (info.presentationTimeUs >= startUs) {
                            pcmOut.write(chunk)
                        }
                        if (endUs > startUs) {
                            val pct = ((info.presentationTimeUs - startUs).toFloat() / (endUs - startUs)).coerceIn(0f, 0.7f)
                            onProgress(pct)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) eosOut = true
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val of = codec.outputFormat
                        if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                }
            }
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            try { codec.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
        }

        var pcm = pcmOut.toByteArray()
        if (opts.mono && channels > 1) {
            pcm = downmixToMono(pcm, channels)
            channels = 1
        }
        return Triple(pcm, sampleRate, channels)
    }

    internal fun downmixToMono(pcm: ByteArray, channels: Int): ByteArray {
        val frames = pcm.size / (2 * channels)
        val out = ByteArray(frames * 2)
        val inBuf = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            var sum = 0
            for (ch in 0 until channels) sum += inBuf.short.toInt()
            outBuf.putShort((sum / channels).toShort())
        }
        return out
    }

    private fun encodeWav(context: Context, input: File, opts: AudioOptions, onProgress: (Float) -> Unit): File {
        val (pcm, sr, ch) = decodeToPcm16(input, opts, onProgress)
        val outFile = StorageHelper.newTempOutputFile(context, input.nameWithoutExtension, "wav")
        writeWavBytes(pcm, sr, ch, outFile)
        onProgress(1f)
        return outFile
    }

    private fun encodeMp3(context: Context, input: File, opts: AudioOptions, onProgress: (Float) -> Unit): File {
        val (pcm, sr, ch) = decodeToPcm16(input, opts, onProgress)
        val outFile = StorageHelper.newTempOutputFile(context, input.nameWithoutExtension, "mp3")
        encodePcmToMp3File(pcm, sr, ch, opts.bitrateKbps, outFile) { p ->
            onProgress(0.7f + p * 0.3f)
        }
        onProgress(1f)
        return outFile
    }

    /** Pure-JVM / Android-safe MP3 encoder using de.sciss:jump3r.mp3.Lame (no javax.sound dependency). */
    fun encodePcmToMp3File(
        pcm16Le: ByteArray,
        sampleRate: Int,
        channels: Int,
        bitrateKbps: Int,
        outFile: File,
        onProgress: (Float) -> Unit = {},
    ) {
        val safeChannels = channels.coerceIn(1, 2)
        val lame = Lame()
        val ga = GainAnalysis()
        val bs = BitStream()
        val p = Presets()
        val qupvt = QuantizePVT()
        val qu = Quantize()
        val vbr = VBRTag()
        val ver = Version()
        val id3 = ID3Tag()
        val rv = Reservoir()
        val tak = Takehiro()
        val mpg = MPGLib()
        val intf = Interface()
        val common = Common()

        lame.setModules(ga, bs, p, qupvt, qu, vbr, ver, id3, mpg)
        bs.setModules(ga, mpg, ver, vbr)
        id3.setModules(bs, ver)
        p.setModules(lame)
        qu.setModules(bs, rv, qupvt, tak)
        qupvt.setModules(tak, rv, lame.enc.psy)
        rv.setModules(bs)
        tak.setModules(qupvt)
        vbr.setModules(lame, bs, ver)
        mpg.setModules(intf, common)
        intf.setModules(vbr, common)

        val gfp = lame.lame_init()
        gfp.num_channels = safeChannels
        gfp.in_samplerate = sampleRate
        gfp.out_samplerate = sampleRate
        gfp.brate = clampMp3BitrateKbps(bitrateKbps)
        gfp.quality = 5 // balanced quality/speed (MEDIUM)
        gfp.VBR = VbrMode.vbr_off
        gfp.bWriteVbrTag = false
        gfp.write_id3tag_automatic = false
        gfp.mode = if (safeChannels == 1) MPEGMode.MONO else MPEGMode.JOINT_STEREO
        id3.id3tag_init(gfp)

        val initRc = lame.lame_init_params(gfp)
        require(initRc >= 0) { "MP3 kodlayıcı başlatılamadı (kod=$initRc)." }

        val frameSamples = 1152
        val left = IntArray(frameSamples)
        val right = IntArray(frameSamples)
        val mp3Buf = ByteArray((1.25 * frameSamples + 7200).toInt().coerceAtLeast(16384))
        val bytesPerFrame = 2 * safeChannels
        val totalSamples = pcm16Le.size / bytesPerFrame
        val bb = ByteBuffer.wrap(pcm16Le).order(ByteOrder.LITTLE_ENDIAN)

        try {
            FileOutputStream(outFile).use { fos ->
                var processed = 0
                while (processed < totalSamples) {
                    val count = minOf(frameSamples, totalSamples - processed)
                    for (i in 0 until count) {
                        val l = bb.short.toInt() shl 16
                        left[i] = l
                        right[i] = if (safeChannels > 1) (bb.short.toInt() shl 16) else l
                    }
                    val written = lame.lame_encode_buffer_int(gfp, left, right, count, mp3Buf, 0, mp3Buf.size)
                    if (written > 0) fos.write(mp3Buf, 0, written)
                    processed += count
                    onProgress(processed.toFloat() / totalSamples.coerceAtLeast(1))
                }
                val flushed = lame.lame_encode_flush(gfp, mp3Buf, 0, mp3Buf.size)
                if (flushed > 0) fos.write(mp3Buf, 0, flushed)
            }
        } finally {
            lame.lame_close(gfp)
        }
    }

    fun writeWavBytes(pcm16Le: ByteArray, sampleRate: Int, channels: Int, outFile: File) {
        val byteRate = sampleRate * channels * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + pcm16Le.size)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16).putShort(1).putShort(channels.toShort())
        header.putInt(sampleRate).putInt(byteRate)
        header.putShort((channels * 2).toShort()).putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII)).putInt(pcm16Le.size)
        FileOutputStream(outFile).use {
            it.write(header.array())
            it.write(pcm16Le)
        }
    }
}

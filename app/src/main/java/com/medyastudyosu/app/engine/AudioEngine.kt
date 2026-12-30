package com.medyastudyosu.app.engine

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID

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

    private data class DecodedPcmInfo(
        val pcmByteCount: Long,
        val sampleRate: Int,
        val channels: Int,
    )

    @OptIn(UnstableApi::class)
    private suspend fun encodeM4a(
        context: Context,
        input: File,
        opts: AudioOptions,
        onProgress: (Float) -> Unit,
    ): File {
        val outFile = StorageHelper.newTempOutputFile(context, input.nameWithoutExtension, "m4a")
        return JobExecutionSupport.runTransformer(outFile = outFile, onProgress = onProgress) { listener ->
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
            val tr = Transformer.Builder(context)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(encFactory)
                .addListener(listener)
                .build()
            tr to edited
        }
    }

    private suspend fun decodeToPcm16File(
        input: File,
        pcmOutFile: File,
        opts: AudioOptions,
        onProgress: (Float) -> Unit,
    ): DecodedPcmInfo {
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

        val info = MediaCodec.BufferInfo()
        var eosIn = false
        var eosOut = false
        var writtenBytes = 0L
        var rawBuf = ByteArray(16 * 1024)
        var monoBuf = ByteArray(16 * 1024)
        var carryBuf = ByteArray((2 * channels).coerceAtLeast(2))
        var carryLen = 0
        var outChannels = if (opts.mono && channels > 1) 1 else channels

        try {
            BufferedOutputStream(FileOutputStream(pcmOutFile), 32 * 1024).use { bos ->
                while (!eosOut) {
                    currentCoroutineContext().ensureActive()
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
                            if (info.size > 0 && info.presentationTimeUs >= startUs) {
                                if (rawBuf.size < info.size) rawBuf = ByteArray(info.size)
                                outBuf.position(info.offset)
                                outBuf.get(rawBuf, 0, info.size)
                                if (opts.mono && channels > 1) {
                                    val frameBytes = 2 * channels
                                    if (carryBuf.size < frameBytes) {
                                        carryBuf = ByteArray(frameBytes)
                                        carryLen = 0
                                    }
                                    var pos = 0
                                    val totalAvail = carryLen + info.size
                                    val fullFrames = totalAvail / frameBytes
                                    if (monoBuf.size < fullFrames * 2) monoBuf = ByteArray(fullFrames * 2)
                                    var mPos = 0
                                    if (carryLen > 0 && totalAvail >= frameBytes) {
                                        val take = frameBytes - carryLen
                                        System.arraycopy(rawBuf, 0, carryBuf, carryLen, take)
                                        pos = take
                                        carryLen = 0
                                        var sum = 0
                                        for (ch in 0 until channels) {
                                            val lo = carryBuf[ch * 2].toInt() and 0xFF
                                            val hi = carryBuf[ch * 2 + 1].toInt()
                                            sum += ((hi shl 8) or lo).toShort().toInt()
                                        }
                                        val avg = (sum / channels).toShort().toInt()
                                        monoBuf[mPos++] = (avg and 0xFF).toByte()
                                        monoBuf[mPos++] = ((avg ushr 8) and 0xFF).toByte()
                                    }
                                    while (pos + frameBytes <= info.size) {
                                        var sum = 0
                                        for (ch in 0 until channels) {
                                            val bIdx = pos + ch * 2
                                            val lo = rawBuf[bIdx].toInt() and 0xFF
                                            val hi = rawBuf[bIdx + 1].toInt()
                                            sum += ((hi shl 8) or lo).toShort().toInt()
                                        }
                                        val avg = (sum / channels).toShort().toInt()
                                        monoBuf[mPos++] = (avg and 0xFF).toByte()
                                        monoBuf[mPos++] = ((avg ushr 8) and 0xFF).toByte()
                                        pos += frameBytes
                                    }
                                    val rem = info.size - pos
                                    if (rem > 0) {
                                        System.arraycopy(rawBuf, pos, carryBuf, carryLen, rem)
                                        carryLen += rem
                                    }
                                    if (mPos > 0) {
                                        bos.write(monoBuf, 0, mPos)
                                        writtenBytes += mPos
                                    }
                                } else {
                                    bos.write(rawBuf, 0, info.size)
                                    writtenBytes += info.size
                                }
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
                            if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                                outChannels = if (opts.mono && channels > 1) 1 else channels
                            }
                        }
                    }
                }
                bos.flush()
            }
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            try { codec.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
        }

        return DecodedPcmInfo(writtenBytes, sampleRate, outChannels)
    }

    internal fun downmixPcm16Stream(
        input: InputStream,
        output: OutputStream,
        channels: Int,
        checkCancelled: () -> Unit = {},
    ): Long {
        require(channels >= 1) { "Kanal sayısı en az 1 olmalıdır." }
        if (channels == 1) {
            val buf = ByteArray(32 * 1024)
            var total = 0L
            while (true) {
                checkCancelled()
                val read = input.read(buf)
                if (read < 0) break
                if (read > 0) {
                    output.write(buf, 0, read)
                    total += read
                }
            }
            return total
        }
        val frameBytes = 2 * channels
        val inBuf = ByteArray(32 * 1024)
        val carry = ByteArray(frameBytes)
        var carryLen = 0
        val outBuf = ByteArray((32 * 1024 / frameBytes + 2) * 2)
        var totalWritten = 0L
        while (true) {
            checkCancelled()
            val read = input.read(inBuf)
            if (read < 0) break
            if (read == 0) continue
            var pos = 0
            var outPos = 0
            if (carryLen > 0) {
                val need = frameBytes - carryLen
                val take = minOf(need, read)
                System.arraycopy(inBuf, 0, carry, carryLen, take)
                carryLen += take
                pos += take
                if (carryLen == frameBytes) {
                    var sum = 0
                    for (ch in 0 until channels) {
                        val lo = carry[ch * 2].toInt() and 0xFF
                        val hi = carry[ch * 2 + 1].toInt()
                        sum += ((hi shl 8) or lo).toShort().toInt()
                    }
                    val avg = (sum / channels).toShort().toInt()
                    outBuf[outPos++] = (avg and 0xFF).toByte()
                    outBuf[outPos++] = ((avg ushr 8) and 0xFF).toByte()
                    carryLen = 0
                }
            }
            while (pos + frameBytes <= read) {
                var sum = 0
                for (ch in 0 until channels) {
                    val idx = pos + ch * 2
                    val lo = inBuf[idx].toInt() and 0xFF
                    val hi = inBuf[idx + 1].toInt()
                    sum += ((hi shl 8) or lo).toShort().toInt()
                }
                val avg = (sum / channels).toShort().toInt()
                outBuf[outPos++] = (avg and 0xFF).toByte()
                outBuf[outPos++] = ((avg ushr 8) and 0xFF).toByte()
                pos += frameBytes
            }
            val rem = read - pos
            if (rem > 0) {
                System.arraycopy(inBuf, pos, carry, carryLen, rem)
                carryLen += rem
            }
            if (outPos > 0) {
                output.write(outBuf, 0, outPos)
                totalWritten += outPos
            }
        }
        return totalWritten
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

    private suspend fun encodeWav(context: Context, input: File, opts: AudioOptions, onProgress: (Float) -> Unit): File {
        val pcmTemp = File(context.cacheDir, "pcm_${UUID.randomUUID()}.tmp")
        val outFile = StorageHelper.newTempOutputFile(context, input.nameWithoutExtension, "wav")
        val ctx = currentCoroutineContext()
        try {
            val info = decodeToPcm16File(input, pcmTemp, opts, onProgress)
            BufferedInputStream(FileInputStream(pcmTemp), 32 * 1024).use { bis ->
                writeWavFromPcmStream(
                    pcmStream = bis,
                    pcmByteCount = info.pcmByteCount,
                    sampleRate = info.sampleRate,
                    channels = info.channels,
                    outFile = outFile,
                    checkCancelled = { ctx.ensureActive() },
                )
            }
            onProgress(1f)
            return outFile
        } catch (t: Throwable) {
            JobExecutionSupport.cleanupPartialFile(outFile)
            throw t
        } finally {
            withContext(NonCancellable) {
                JobExecutionSupport.cleanupPartialFile(pcmTemp)
            }
        }
    }

    private suspend fun encodeMp3(context: Context, input: File, opts: AudioOptions, onProgress: (Float) -> Unit): File {
        val pcmTemp = File(context.cacheDir, "pcm_${UUID.randomUUID()}.tmp")
        val outFile = StorageHelper.newTempOutputFile(context, input.nameWithoutExtension, "mp3")
        val ctx = currentCoroutineContext()
        try {
            val info = decodeToPcm16File(input, pcmTemp, opts, onProgress)
            BufferedInputStream(FileInputStream(pcmTemp), 32 * 1024).use { bis ->
                encodePcmStreamToMp3File(
                    pcmStream = bis,
                    pcmByteCount = info.pcmByteCount,
                    sampleRate = info.sampleRate,
                    channels = info.channels,
                    bitrateKbps = opts.bitrateKbps,
                    outFile = outFile,
                    checkCancelled = { ctx.ensureActive() },
                ) { p ->
                    onProgress(0.7f + p * 0.3f)
                }
            }
            onProgress(1f)
            return outFile
        } catch (t: Throwable) {
            JobExecutionSupport.cleanupPartialFile(outFile)
            throw t
        } finally {
            withContext(NonCancellable) {
                JobExecutionSupport.cleanupPartialFile(pcmTemp)
            }
        }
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
        ByteArrayInputStream(pcm16Le).use { bis ->
            encodePcmStreamToMp3File(
                pcmStream = bis,
                pcmByteCount = pcm16Le.size.toLong(),
                sampleRate = sampleRate,
                channels = channels,
                bitrateKbps = bitrateKbps,
                outFile = outFile,
                onProgress = onProgress,
            )
        }
    }

    internal fun encodePcmStreamToMp3File(
        pcmStream: InputStream,
        pcmByteCount: Long,
        sampleRate: Int,
        channels: Int,
        bitrateKbps: Int,
        outFile: File,
        checkCancelled: () -> Unit = {},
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
        val chunkBuf = ByteArray(frameSamples * bytesPerFrame)
        val totalSamples = (pcmByteCount / bytesPerFrame).coerceAtLeast(1L)

        try {
            BufferedOutputStream(FileOutputStream(outFile), 32 * 1024).use { bos ->
                var processed = 0L
                while (true) {
                    checkCancelled()
                    var filled = 0
                    while (filled < chunkBuf.size) {
                        val n = pcmStream.read(chunkBuf, filled, chunkBuf.size - filled)
                        if (n < 0) break
                        filled += n
                    }
                    val count = filled / bytesPerFrame
                    if (count <= 0) break
                    var bPos = 0
                    for (i in 0 until count) {
                        val lLo = chunkBuf[bPos].toInt() and 0xFF
                        val lHi = chunkBuf[bPos + 1].toInt()
                        val l = ((lHi shl 8) or lLo).toShort().toInt() shl 16
                        left[i] = l
                        bPos += 2
                        right[i] = if (safeChannels > 1) {
                            val rLo = chunkBuf[bPos].toInt() and 0xFF
                            val rHi = chunkBuf[bPos + 1].toInt()
                            bPos += 2
                            ((rHi shl 8) or rLo).toShort().toInt() shl 16
                        } else {
                            l
                        }
                    }
                    val written = lame.lame_encode_buffer_int(gfp, left, right, count, mp3Buf, 0, mp3Buf.size)
                    if (written > 0) bos.write(mp3Buf, 0, written)
                    processed += count
                    onProgress((processed.toFloat() / totalSamples).coerceIn(0f, 1f))
                    if (filled < chunkBuf.size) break
                }
                val flushed = lame.lame_encode_flush(gfp, mp3Buf, 0, mp3Buf.size)
                if (flushed > 0) bos.write(mp3Buf, 0, flushed)
                bos.flush()
            }
        } finally {
            lame.lame_close(gfp)
        }
    }

    internal fun writeWavFromPcmStream(
        pcmStream: InputStream,
        pcmByteCount: Long,
        sampleRate: Int,
        channels: Int,
        outFile: File,
        checkCancelled: () -> Unit = {},
    ) {
        val dataSize = pcmByteCount.coerceIn(0L, Int.MAX_VALUE.toLong() - 36L).toInt()
        val byteRate = sampleRate * channels * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataSize)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16).putShort(1).putShort(channels.toShort())
        header.putInt(sampleRate).putInt(byteRate)
        header.putShort((channels * 2).toShort()).putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII)).putInt(dataSize)
        val buf = ByteArray(32 * 1024)
        BufferedOutputStream(FileOutputStream(outFile), 32 * 1024).use { bos ->
            bos.write(header.array())
            while (true) {
                checkCancelled()
                val read = pcmStream.read(buf)
                if (read < 0) break
                if (read > 0) bos.write(buf, 0, read)
            }
            bos.flush()
        }
    }

    fun writeWavBytes(pcm16Le: ByteArray, sampleRate: Int, channels: Int, outFile: File) {
        ByteArrayInputStream(pcm16Le).use { bis ->
            writeWavFromPcmStream(bis, pcm16Le.size.toLong(), sampleRate, channels, outFile)
        }
    }
}

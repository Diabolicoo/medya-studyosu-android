package com.medyastudyosu.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.medyastudyosu.app.engine.AudioEngine
import com.medyastudyosu.app.engine.AudioOptions
import com.medyastudyosu.app.engine.ImageEngine
import com.medyastudyosu.app.engine.ImageOptions
import com.medyastudyosu.app.engine.StorageHelper
import com.medyastudyosu.app.engine.VideoEngine
import com.medyastudyosu.app.engine.VideoOptions
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
}

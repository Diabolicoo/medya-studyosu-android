package com.medyastudyosu.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.roundToInt

data class ImageOptions(
    val format: String = "webp", // webp | jpg | png | bmp | ico | pdf | original
    val quality: Int = 80,
    val scalePercent: Int = 100,
    val cropAspect: String = "original", // original | 1:1 | 4:3 | 16:9 | 9:16 | 4:5
    val rotateDeg: Int = 0,
    val targetKb: Int? = null,
    val watermarkText: String = "",
)

object ImageEngine {

    internal data class CropRect(val x: Int, val y: Int, val width: Int, val height: Int)

    internal fun resolveOutputFormat(requestedFormat: String, origExt: String): String {
        val rawFmt = requestedFormat.trim().lowercase(Locale.ROOT)
        val cleanOrig = origExt.trim().trimStart('.').lowercase(Locale.ROOT)
        val fmt = if (rawFmt == "original") cleanOrig.ifEmpty { "jpg" } else rawFmt.trimStart('.')
        return if (fmt == "jpeg") "jpg" else fmt
    }

    internal fun clampQuality(quality: Int): Int = quality.coerceIn(5, 100)

    internal fun clampScalePercent(scalePercent: Int): Int = scalePercent.coerceIn(10, 100)

    internal fun computeInSampleSize(rawW: Int, rawH: Int, maxDim: Int = 3600): Int {
        val safeW = rawW.coerceAtLeast(1)
        val safeH = rawH.coerceAtLeast(1)
        var sample = 1
        while ((safeW / sample) > maxDim || (safeH / sample) > maxDim) {
            sample *= 2
        }
        return sample
    }

    internal fun computeTotalRotationDeg(exifDeg: Int, userRotateDeg: Int): Int =
        ((exifDeg + userRotateDeg) % 360 + 360) % 360

    internal fun computeCropRect(srcW: Int, srcH: Int, cropAspect: String): CropRect? {
        val safeW = srcW.coerceAtLeast(1)
        val safeH = srcH.coerceAtLeast(1)
        val ratio = when (cropAspect.trim().lowercase(Locale.ROOT)) {
            "1:1" -> 1f
            "4:3" -> 4f / 3f
            "16:9" -> 16f / 9f
            "9:16" -> 9f / 16f
            "4:5" -> 4f / 5f
            else -> null
        } ?: return null

        val curRatio = safeW.toFloat() / safeH.toFloat()
        return if (curRatio > ratio) {
            val nw = (safeH * ratio).roundToInt().coerceIn(1, safeW)
            CropRect((safeW - nw) / 2, 0, nw, safeH)
        } else {
            val nh = (safeW / ratio).roundToInt().coerceIn(1, safeH)
            CropRect(0, (safeH - nh) / 2, safeW, nh)
        }
    }

    internal fun computeScaledDimensions(srcW: Int, srcH: Int, scalePercent: Int): Pair<Int, Int> {
        val safeW = srcW.coerceAtLeast(1)
        val safeH = srcH.coerceAtLeast(1)
        val sp = clampScalePercent(scalePercent)
        if (sp >= 100) return safeW to safeH
        val nw = (safeW * sp / 100f).roundToInt().coerceAtLeast(1)
        val nh = (safeH * sp / 100f).roundToInt().coerceAtLeast(1)
        return nw to nh
    }

    internal fun computePngQuantizeLevels(quality: Int): Int = (2 + (quality * 6 / 90)).coerceIn(3, 8)

    fun processSingle(context: Context, input: File, origExt: String, opts: ImageOptions): File {
        val finalFmt = resolveOutputFormat(opts.format, origExt)
        val safeQuality = clampQuality(opts.quality)

        val bitmap = decodeOriented(input, opts)
        val stem = input.nameWithoutExtension
        val outFile = StorageHelper.newTempOutputFile(context, stem, finalFmt)
        try {
            when (finalFmt) {
                "jpg" -> {
                    val bytes = if (opts.targetKb != null && opts.targetKb > 0) {
                        compressToTargetKb(bitmap, Bitmap.CompressFormat.JPEG, opts.targetKb)
                    } else {
                        val baos = ByteArrayOutputStream()
                        flattenWhite(bitmap).compress(Bitmap.CompressFormat.JPEG, safeQuality, baos)
                        baos.toByteArray()
                    }
                    outFile.writeBytes(bytes)
                }

                "webp" -> {
                    @Suppress("DEPRECATION")
                    val webpFmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Bitmap.CompressFormat.WEBP_LOSSY
                    } else {
                        Bitmap.CompressFormat.WEBP
                    }
                    val bytes = if (opts.targetKb != null && opts.targetKb > 0) {
                        compressToTargetKb(bitmap, webpFmt, opts.targetKb)
                    } else {
                        val baos = ByteArrayOutputStream()
                        bitmap.compress(webpFmt, safeQuality, baos)
                        baos.toByteArray()
                    }
                    outFile.writeBytes(bytes)
                }

                "png" -> {
                    val targetBmp = if (opts.quality < 90) quantizeBitmap(bitmap, opts.quality) else bitmap
                    FileOutputStream(outFile).use { out ->
                        targetBmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                    if (targetBmp !== bitmap) targetBmp.recycle()
                }

                "bmp" -> writeBmp24(bitmap, outFile)

                "ico" -> writeIco(bitmap, outFile)

                "pdf" -> {
                    val doc = PdfDocument()
                    val pageInfo = PdfDocument.PageInfo.Builder(bitmap.width, bitmap.height, 1).create()
                    val page = doc.startPage(pageInfo)
                    page.canvas.drawBitmap(bitmap, 0f, 0f, null)
                    doc.finishPage(page)
                    FileOutputStream(outFile).use { doc.writeTo(it) }
                    doc.close()
                }

                else -> {
                    FileOutputStream(outFile).use { out ->
                        bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSY, safeQuality, out)
                    }
                }
            }
            return outFile
        } catch (t: Throwable) {
            JobExecutionSupport.cleanupPartialFile(outFile)
            throw t
        } finally {
            bitmap.recycle()
        }
    }

    fun imagesToPdf(context: Context, inputs: List<File>, opts: ImageOptions): File {
        val outFile = StorageHelper.newTempOutputFile(context, "gorseller", "pdf")
        val doc = PdfDocument()
        try {
            inputs.forEachIndexed { idx, file ->
                val bmp = decodeOriented(file, opts)
                val info = PdfDocument.PageInfo.Builder(bmp.width, bmp.height, idx + 1).create()
                val page = doc.startPage(info)
                page.canvas.drawBitmap(bmp, 0f, 0f, null)
                doc.finishPage(page)
                bmp.recycle()
            }
            FileOutputStream(outFile).use { doc.writeTo(it) }
            return outFile
        } catch (t: Throwable) {
            JobExecutionSupport.cleanupPartialFile(outFile)
            throw t
        } finally {
            doc.close()
        }
    }

    fun decodeOriented(file: File, opts: ImageOptions): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val rawW = bounds.outWidth.coerceAtLeast(1)
        val rawH = bounds.outHeight.coerceAtLeast(1)
        val sample = computeInSampleSize(rawW, rawH, maxDim = 3600)
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bmp = BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
            ?: error("Görsel çözümlenemedi: ${file.name}")

        // Apply EXIF orientation + user rotation
        val exifDeg = try {
            when (ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        } catch (_: Exception) { 0 }

        val totalRot = computeTotalRotationDeg(exifDeg, opts.rotateDeg)
        if (totalRot != 0) {
            val m = Matrix().apply { postRotate(totalRot.toFloat()) }
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (rotated !== bmp) bmp.recycle()
            bmp = rotated
        }

        // Aspect crop
        val cropRect = computeCropRect(bmp.width, bmp.height, opts.cropAspect)
        if (cropRect != null) {
            val cropped = Bitmap.createBitmap(bmp, cropRect.x, cropRect.y, cropRect.width, cropRect.height)
            if (cropped !== bmp) bmp.recycle()
            bmp = cropped
        }

        // Scale
        val sp = clampScalePercent(opts.scalePercent)
        if (sp < 100) {
            val (nw, nh) = computeScaledDimensions(bmp.width, bmp.height, sp)
            val scaled = Bitmap.createScaledBitmap(bmp, nw, nh, true)
            if (scaled !== bmp) bmp.recycle()
            bmp = scaled
        }

        // Optional text watermark
        if (opts.watermarkText.isNotBlank()) {
            val mutable = bmp.copy(Bitmap.Config.ARGB_8888, true)
            if (mutable !== bmp) bmp.recycle()
            val canvas = Canvas(mutable)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(180, 255, 255, 255)
                textSize = (mutable.width.coerceAtMost(mutable.height) * 0.055f).coerceIn(18f, 96f)
                setShadowLayer(4f, 2f, 2f, Color.argb(180, 0, 0, 0))
            }
            val tw = paint.measureText(opts.watermarkText)
            val pad = paint.textSize * 0.6f
            canvas.drawText(opts.watermarkText, (mutable.width - tw - pad).coerceAtLeast(pad), mutable.height - pad, paint)
            bmp = mutable
        }

        return bmp
    }

    private fun flattenWhite(src: Bitmap): Bitmap {
        if (!src.hasAlpha()) return src
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.WHITE)
        c.drawBitmap(src, 0f, 0f, null)
        return out
    }

    private fun compressToTargetKb(bmp: Bitmap, format: Bitmap.CompressFormat, targetKb: Int): ByteArray {
        val targetBytes = targetKb * 1024L
        val src = if (format == Bitmap.CompressFormat.JPEG) flattenWhite(bmp) else bmp
        var lo = 8
        var hi = 98
        var best = ByteArray(0)
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            val baos = ByteArrayOutputStream()
            src.compress(format, mid, baos)
            val bytes = baos.toByteArray()
            if (bytes.size <= targetBytes) {
                best = bytes
                lo = mid + 4
            } else {
                if (best.isEmpty()) best = bytes
                hi = mid - 4
            }
        }
        if (src !== bmp) src.recycle()
        return best
    }

    private fun quantizeBitmap(src: Bitmap, quality: Int): Bitmap {
        val levels = computePngQuantizeLevels(quality)
        val step = 255f / levels
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val a = p and 0xFF000000.toInt()
            val r = (((p ushr 16) and 0xFF) / step).roundToInt().coerceIn(0, levels) * step
            val g = (((p ushr 8) and 0xFF) / step).roundToInt().coerceIn(0, levels) * step
            val b = ((p and 0xFF) / step).roundToInt().coerceIn(0, levels) * step
            pixels[i] = a or (r.toInt() shl 16) or (g.toInt() shl 8) or b.toInt()
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    private fun writeBmp24(bmp: Bitmap, outFile: File) {
        val w = bmp.width
        val h = bmp.height
        val rowBytes = ((w * 3 + 3) / 4) * 4
        val imgSize = rowBytes * h
        val fileSize = 54 + imgSize
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)

        val buf = ByteBuffer.allocate(fileSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put('B'.code.toByte()).put('M'.code.toByte())
        buf.putInt(fileSize).putInt(0).putInt(54)
        buf.putInt(40).putInt(w).putInt(h).putShort(1).putShort(24)
        buf.putInt(0).putInt(imgSize).putInt(2835).putInt(2835).putInt(0).putInt(0)

        val row = ByteArray(rowBytes)
        for (y in h - 1 downTo 0) {
            val off = y * w
            for (x in 0 until w) {
                val p = pixels[off + x]
                row[x * 3] = (p and 0xFF).toByte()
                row[x * 3 + 1] = ((p ushr 8) and 0xFF).toByte()
                row[x * 3 + 2] = ((p ushr 16) and 0xFF).toByte()
            }
            buf.put(row)
        }
        outFile.writeBytes(buf.array())
    }

    private fun writeIco(bmp: Bitmap, outFile: File) {
        val side = 256
        val iconBmp = Bitmap.createScaledBitmap(bmp, side, side, true)
        val baos = ByteArrayOutputStream()
        iconBmp.compress(Bitmap.CompressFormat.PNG, 100, baos)
        val pngData = baos.toByteArray()
        iconBmp.recycle()

        val buf = ByteBuffer.allocate(22 + pngData.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0).putShort(1).putShort(1) // ICONDIR
        buf.put(0).put(0).put(0).put(0) // 256x256, no palette
        buf.putShort(1).putShort(32)
        buf.putInt(pngData.size).putInt(22)
        buf.put(pngData)
        outFile.writeBytes(buf.array())
    }
}

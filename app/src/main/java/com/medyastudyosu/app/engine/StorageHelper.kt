package com.medyastudyosu.app.engine

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class PickedFile(
    val id: String = UUID.randomUUID().toString().take(10),
    val uri: Uri,
    val name: String,
    val size: Long,
    val extension: String,
    val mimeType: String,
)

data class SavedOutput(
    val fileName: String,
    val mimeType: String,
    val size: Long,
    val localFile: File,
    val publicUri: Uri?,
    val displayPath: String,
)

object StorageHelper {

    fun getFileInfo(context: Context, uri: Uri): PickedFile {
        val resolver = context.contentResolver
        var displayName = "dosya"
        var size = 0L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (nIdx >= 0 && !c.isNull(nIdx)) displayName = c.getString(nIdx)
                if (sIdx >= 0 && !c.isNull(sIdx)) size = c.getLong(sIdx)
            }
        }
        val mime = resolver.getType(uri) ?: "application/octet-stream"
        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return PickedFile(
            uri = uri,
            name = displayName,
            size = size,
            extension = ext,
            mimeType = mime,
        )
    }

    fun stageInput(context: Context, picked: PickedFile): File {
        val dir = File(context.cacheDir, "inputs").apply { mkdirs() }
        val safeExt = if (picked.extension.isNotEmpty()) ".${picked.extension}" else ""
        val dest = File(dir, "${picked.id}$safeExt")
        context.contentResolver.openInputStream(picked.uri)?.use { inp ->
            FileOutputStream(dest).use { out -> inp.copyTo(out) }
        } ?: error("Dosya okunamadı: ${picked.name}")
        return dest
    }

    fun newTempOutputFile(context: Context, stem: String, ext: String): File =
        newTempOutputFileInDir(File(context.cacheDir, "outputs"), stem, ext)

    internal fun newTempOutputFileInDir(dir: File, stem: String, ext: String): File {
        dir.mkdirs()
        val cleanExt = ext.trimStart('.').lowercase(Locale.ROOT)
        val cleanStem = sanitizeFileName(stem)
        var candidate = File(dir, "${cleanStem}_studyo.$cleanExt")
        var i = 2
        while (candidate.exists() && i < 9999) {
            candidate = File(dir, "${cleanStem}_studyo_$i.$cleanExt")
            i++
        }
        return candidate
    }

    fun publishToDownloads(context: Context, localFile: File, desiredName: String? = null): SavedOutput {
        val fileName = sanitizeFileName(desiredName ?: localFile.name, keepExt = true)
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = mimeForExt(ext)
        val size = localFile.length()

        var publicUri: Uri? = null
        var displayPath = "İndirilenler/MedyaStudyosu/$fileName"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/MedyaStudyosu")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                try {
                    resolver.openOutputStream(uri)?.use { out ->
                        FileInputStream(localFile).use { inp -> inp.copyTo(out) }
                    }
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    publicUri = uri
                } catch (_: Exception) {
                    try { resolver.delete(uri, null, null) } catch (_: Exception) {}
                }
            }
        } else {
            try {
                @Suppress("DEPRECATION")
                val dl = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "MedyaStudyosu")
                dl.mkdirs()
                val dest = File(dl, fileName)
                localFile.copyTo(dest, overwrite = true)
                publicUri = fileUri(context, localFile)
                displayPath = dest.absolutePath
            } catch (_: Exception) {}
        }

        return SavedOutput(
            fileName = fileName,
            mimeType = mime,
            size = size,
            localFile = localFile,
            publicUri = publicUri,
            displayPath = displayPath,
        )
    }

    fun fileUri(context: Context, file: File): Uri =
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

    fun shareFile(context: Context, file: File, mimeType: String) {
        val uri = fileUri(context, file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Paylaş").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun openFile(context: Context, file: File, mimeType: String) {
        val uri = fileUri(context, file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            shareFile(context, file, mimeType)
        }
    }

    fun createZip(context: Context, files: List<File>, zipStem: String = "MedyaStudyosu_Paket"): File =
        createZipToFile(files, newTempOutputFile(context, zipStem, "zip"))

    internal fun createZipToFile(files: List<File>, zipFile: File): File {
        zipFile.parentFile?.mkdirs()
        val used = HashSet<String>()
        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            zos.setLevel(Deflater.BEST_SPEED)
            for (f in files) {
                if (!f.exists()) continue
                var name = f.name
                var idx = 2
                while (!used.add(name.lowercase(Locale.ROOT))) {
                    val stem = f.nameWithoutExtension
                    val ext = f.extension
                    name = if (ext.isNotEmpty()) "${stem}_$idx.$ext" else "${stem}_$idx"
                    idx++
                }
                zos.putNextEntry(ZipEntry(name))
                FileInputStream(f).use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
        return zipFile
    }

    fun sanitizeFileName(raw: String, keepExt: Boolean = false): String {
        val cleaned = raw.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
        val fallback = if (cleaned.isEmpty()) "dosya" else cleaned
        if (!keepExt) return fallback.take(80)
        val stem = fallback.substringBeforeLast('.', fallback).take(80)
        val ext = fallback.substringAfterLast('.', "")
        return if (ext.isNotEmpty() && fallback.contains('.')) "$stem.${ext.lowercase(Locale.ROOT)}" else stem
    }

    fun mimeForExt(ext: String): String = when (ext.trimStart('.').lowercase(Locale.ROOT)) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        "ico" -> "image/x-icon"
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "mov" -> "video/quicktime"
        "webm" -> "video/webm"
        "mp3" -> "audio/mpeg"
        "m4a", "aac" -> "audio/mp4"
        "wav" -> "audio/wav"
        "ogg" -> "audio/ogg"
        "pdf" -> "application/pdf"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "doc" -> "application/msword"
        "rtf" -> "application/rtf"
        "odt" -> "application/vnd.oasis.opendocument.text"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "xls" -> "application/vnd.ms-excel"
        "ods" -> "application/vnd.oasis.opendocument.spreadsheet"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "ppt" -> "application/vnd.ms-powerpoint"
        "odp" -> "application/vnd.oasis.opendocument.presentation"
        "csv" -> "text/csv"
        "tsv" -> "text/tab-separated-values"
        "json" -> "application/json"
        "xml" -> "application/xml"
        "html", "htm" -> "text/html"
        "md", "txt", "tex" -> "text/plain"
        "zip" -> "application/zip"
        else -> "application/octet-stream"
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.2f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }
}

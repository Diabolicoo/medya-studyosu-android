package com.medyastudyosu.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Matrix
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import androidx.exifinterface.media.ExifInterface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.medyastudyosu.app.engine.ImageEngine
import com.medyastudyosu.app.engine.PdfLatexEngine
import com.medyastudyosu.app.engine.PdfOverlay
import com.medyastudyosu.app.engine.PdfSpan
import com.medyastudyosu.app.engine.StorageHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

@Composable
fun MedyaStudyosuApp(vm: StudioViewModel) {
    val context = LocalContext.current
    var compareJob by remember { mutableStateOf<StudioJob?>(null) }

    val multiPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.addPickedUris(uris)
    }
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.openPdfForEditing(uri)
    }

    Scaffold(
        containerColor = StudioBg,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(StudioSurface)
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text("Medya Stüdyosu", color = StudioText, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text("Çevrimdışı · Yerel Android Motoru", color = StudioMuted, fontSize = 11.sp)
                }
                if (vm.activeTab != StudioTab.PDF_LATEX && vm.jobs.any { it.status == JobStatus.COMPLETED }) {
                    TextButton(onClick = { vm.zipAllCompleted() }) {
                        Icon(Icons.Default.FolderZip, null, tint = StudioAccentLight, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("ZIP", color = StudioAccentLight)
                    }
                }
            }
        },
        bottomBar = {
            NavigationBar(containerColor = StudioSurface) {
                val icons = mapOf(
                    StudioTab.IMAGE to Icons.Default.Image,
                    StudioTab.VIDEO to Icons.Default.Videocam,
                    StudioTab.AUDIO to Icons.Default.MusicNote,
                    StudioTab.DOC to Icons.Default.Description,
                    StudioTab.PDF_LATEX to Icons.Default.Functions,
                )
                StudioTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = vm.activeTab == tab,
                        onClick = { vm.activeTab = tab },
                        icon = { Icon(icons[tab]!!, contentDescription = tab.label) },
                        label = { Text(tab.label, fontSize = 11.sp) },
                    )
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            vm.statusMessage?.let { msg ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(StudioAccent.copy(alpha = 0.2f))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(msg, color = StudioText, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Text("Kapat", color = StudioAccentLight, fontSize = 12.sp, modifier = Modifier.clickable { vm.statusMessage = null })
                }
            }

            if (vm.activeTab == StudioTab.PDF_LATEX) {
                PdfLatexStudioScreen(vm, onPickPdf = { pdfPicker.launch(arrayOf("application/pdf")) })
            } else {
                ConverterWorkspaceScreen(
                    vm = vm,
                    onPickFiles = {
                        val mimes = when (vm.activeTab) {
                            StudioTab.IMAGE -> arrayOf("image/*")
                            StudioTab.VIDEO -> arrayOf("video/*")
                            StudioTab.AUDIO -> arrayOf("audio/*", "video/*")
                            StudioTab.DOC -> arrayOf("*/*")
                            StudioTab.PDF_LATEX -> arrayOf("application/pdf")
                        }
                        multiPicker.launch(mimes)
                    },
                    onCompare = { compareJob = it },
                    onOpen = { job -> job.output?.let { StorageHelper.openFile(context, it.localFile, it.mimeType) } },
                    onShare = { job -> job.output?.let { StorageHelper.shareFile(context, it.localFile, it.mimeType) } },
                    onCancel = { job -> vm.cancelJob(job.id) },
                )
            }
        }
    }

    compareJob?.let { cj ->
        BeforeAfterDialog(cj) { compareJob = null }
    }
}

@Composable
private fun ConverterWorkspaceScreen(
    vm: StudioViewModel,
    onPickFiles: () -> Unit,
    onCompare: (StudioJob) -> Unit,
    onOpen: (StudioJob) -> Unit,
    onShare: (StudioJob) -> Unit,
    onCancel: (StudioJob) -> Unit = {},
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp),
        contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Picker Button Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = StudioCard),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.5.dp, StudioAccent.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                    .clickable { onPickFiles() },
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(Icons.Default.UploadFile, null, tint = StudioAccentLight, modifier = Modifier.size(34.dp))
                    Spacer(Modifier.height(6.dp))
                    Text("Dosya Seç (Çoklu Seçim Destekli)", color = StudioText, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Text("Tüm işlemler internetsiz, doğrudan telefonunuzda yapılır.", color = StudioMuted, fontSize = 12.sp)
                }
            }
        }

        // Settings Card
        item {
            when (vm.activeTab) {
                StudioTab.IMAGE -> ImageSettingsCard(vm)
                StudioTab.VIDEO -> VideoSettingsCard(vm)
                StudioTab.AUDIO -> AudioSettingsCard(vm)
                StudioTab.DOC -> DocOfficeSettingsCard(vm)
                StudioTab.PDF_LATEX -> {}
            }
        }

        // Pending Files
        if (vm.pendingFiles.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Seçilen Dosyalar (${vm.pendingFiles.size})", color = StudioText, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { vm.clearPending() }) { Text("Temizle", color = StudioMuted) }
                        Button(onClick = { vm.startBatch() }) { Text("Tümünü Başlat") }
                    }
                }
            }
            itemsIndexed(vm.pendingFiles) { idx, pf ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(StudioCard, RoundedCornerShape(10.dp))
                        .border(1.dp, StudioBorder, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(pf.name, color = StudioText, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(StorageHelper.formatBytes(pf.size), color = StudioMuted, fontSize = 11.sp)
                    }
                    IconButton(onClick = { vm.removePending(idx) }) {
                        Icon(Icons.Default.Close, null, tint = StudioMuted, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        // Jobs Queue
        if (vm.jobs.isNotEmpty()) {
            item {
                Text("İşlemler & Çıktılar (İndirilenler/MedyaStudyosu)", color = StudioText, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            }
            items(vm.jobs, key = { it.id }) { job ->
                JobCard(job, onCompare, onOpen, onShare, onCancel)
            }
        }
    }
}

@Composable
private fun ChipRow(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        options.forEach { (value, label) ->
            FilterChip(
                selected = selected == value,
                onClick = { onSelect(value) },
                label = { Text(label, fontSize = 12.sp) },
            )
        }
    }
}

@Composable
private fun ImageSettingsCard(vm: StudioViewModel) {
    Card(colors = CardDefaults.cardColors(containerColor = StudioCard), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Resim & Fotoğraf Ayarları", color = StudioText, fontWeight = FontWeight.SemiBold)
            ChipRow(
                listOf("webp" to "WEBP", "jpg" to "JPG", "png" to "PNG", "bmp" to "BMP", "ico" to "ICO", "pdf" to "Tek PDF", "pptx" to "PPTX"),
                vm.imgFormat,
            ) { vm.imgFormat = it }
            Text("Kalite: %${vm.imgQuality.toInt()}", color = StudioMuted, fontSize = 12.sp)
            Slider(value = vm.imgQuality, onValueChange = { vm.imgQuality = it }, valueRange = 10f..100f)
            ChipRow(
                listOf("100" to "%100", "75" to "%75", "50" to "%50", "25" to "%25"),
                vm.imgScale.toString(),
            ) { vm.imgScale = it.toInt() }
            ChipRow(
                listOf("original" to "Orijinal", "1:1" to "1:1", "4:3" to "4:3", "16:9" to "16:9", "9:16" to "9:16"),
                vm.imgCrop,
            ) { vm.imgCrop = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = vm.imgTargetKb,
                    onValueChange = { vm.imgTargetKb = it.filter(Char::isDigit) },
                    label = { Text("Hedef KB") },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                )
                OutlinedTextField(
                    value = vm.imgWatermark,
                    onValueChange = { vm.imgWatermark = it },
                    label = { Text("Filigran metni") },
                    modifier = Modifier.weight(1.4f),
                    singleLine = true,
                )
            }
        }
    }
}

@Composable
private fun VideoSettingsCard(vm: StudioViewModel) {
    Card(colors = CardDefaults.cardColors(containerColor = StudioCard), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Video & GIF Ayarları (Media3)", color = StudioText, fontWeight = FontWeight.SemiBold)
            ChipRow(
                listOf("mp4_h264" to "MP4 H.264", "mp4_h265" to "MP4 HEVC", "gif" to "Hareketli GIF", "thumb_jpg" to "Kapak JPG"),
                vm.vidFormat,
            ) { vm.vidFormat = it }
            ChipRow(
                listOf("0" to "Orijinal", "1080" to "1080p", "720" to "720p", "480" to "480p", "360" to "360p"),
                vm.vidMaxHeight.toString(),
            ) { vm.vidMaxHeight = it.toInt() }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(vm.vidStartSec, { vm.vidStartSec = it }, label = { Text("Başl. (sn)") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(vm.vidEndSec, { vm.vidEndSec = it }, label = { Text("Bitiş (sn)") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(vm.vidTargetMb, { vm.vidTargetMb = it }, label = { Text("Hedef MB") }, modifier = Modifier.weight(1f), singleLine = true)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = vm.vidMute, onCheckedChange = { vm.vidMute = it })
                Text("Sesi kaldır", color = StudioText, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun AudioSettingsCard(vm: StudioViewModel) {
    Card(colors = CardDefaults.cardColors(containerColor = StudioCard), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Ses & Videodan Ses Ayıklama", color = StudioText, fontWeight = FontWeight.SemiBold)
            Text("MP4/MKV/MOV video seçerek sesini MP3/M4A/WAV olarak çıkarabilirsiniz.", color = StudioMuted, fontSize = 11.5.sp)
            ChipRow(listOf("mp3" to "MP3 (LAME)", "m4a" to "M4A / AAC", "wav" to "WAV"), vm.audFormat) { vm.audFormat = it }
            ChipRow(listOf("64" to "64 kbps", "128" to "128 kbps", "192" to "192 kbps", "320" to "320 kbps"), vm.audBitrate.toString()) { vm.audBitrate = it.toInt() }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(vm.audStartSec, { vm.audStartSec = it }, label = { Text("Başl. (sn)") }, modifier = Modifier.weight(1f), singleLine = true)
                OutlinedTextField(vm.audEndSec, { vm.audEndSec = it }, label = { Text("Bitiş (sn)") }, modifier = Modifier.weight(1f), singleLine = true)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = vm.audMono, onCheckedChange = { vm.audMono = it })
                Text("Mono (tek kanal, daha küçük)", color = StudioText, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun DocOfficeSettingsCard(vm: StudioViewModel) {
    Card(colors = CardDefaults.cardColors(containerColor = StudioCard), shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Belge, Office & PDF Dönüştürücü", color = StudioText, fontWeight = FontWeight.SemiBold)
            Text("Word / Excel / PPT / OpenDocument / PDF", color = StudioMuted, fontSize = 11.5.sp)
            ChipRow(
                listOf("pdf" to "→ PDF", "docx" to "→ DOCX", "doc" to "→ DOC", "rtf" to "→ RTF", "odt" to "→ ODT"),
                vm.docTarget,
            ) { vm.docTarget = it }
            ChipRow(
                listOf("xlsx" to "→ XLSX", "xls" to "→ XLS", "ods" to "→ ODS", "csv" to "→ CSV", "pptx" to "→ PPTX", "odp" to "→ ODP"),
                vm.docTarget,
            ) { vm.docTarget = it }
            ChipRow(
                listOf("png" to "→ PNG", "md" to "→ MD", "html" to "→ HTML", "txt" to "→ TXT", "tex" to "→ .TEX"),
                vm.docTarget,
            ) { vm.docTarget = it }
            Text("PDF Araçları", color = StudioMuted, fontSize = 11.5.sp)
            ChipRow(
                listOf(
                    "pdf_compress" to "Sıkıştır",
                    "pdf_merge" to "Birleştir",
                    "pdf_split" to "Ayır",
                    "pdf_protect" to "Şifrele",
                    "pdf_unlock" to "Şifre Kaldır",
                    "pdf_stamp" to "Damga",
                ),
                vm.docTarget,
            ) { vm.docTarget = it }

            when (vm.docTarget) {
                "pdf_compress" -> {
                    Text("Görsel kalitesi: %${vm.docPdfQuality.toInt()}", color = StudioMuted, fontSize = 12.sp)
                    Slider(vm.docPdfQuality, { vm.docPdfQuality = it }, valueRange = 35f..90f)
                }
                "pdf_split" -> OutlinedTextField(vm.docRange, { vm.docRange = it }, label = { Text("Sayfa aralığı (örn. 1-3, 5)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                "pdf_protect", "pdf_unlock" -> OutlinedTextField(vm.docPassword, { vm.docPassword = it }, label = { Text("PDF Parolası") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                "pdf_stamp" -> {
                    OutlinedTextField(vm.docWatermark, { vm.docWatermark = it }, label = { Text("Çapraz filigran (opsiyonel)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(vm.docAddNumbers, { vm.docAddNumbers = it })
                        Text("Sayfa numarası ekle (1 / N)", color = StudioText, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun JobCard(
    job: StudioJob,
    onCompare: (StudioJob) -> Unit,
    onOpen: (StudioJob) -> Unit,
    onShare: (StudioJob) -> Unit,
    onCancel: (StudioJob) -> Unit = {},
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = StudioCard),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().border(1.dp, StudioBorder, RoundedCornerShape(10.dp)),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("${job.title} → ${job.targetLabel}", color = StudioText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                val badge = when (job.status) {
                    JobStatus.RUNNING -> "%${(job.progress * 100).toInt()}" to StudioAmber
                    JobStatus.COMPLETED -> (job.savingsPercent?.let { if (it > 0) "-%$it" else "Hazır" } ?: "Hazır") to StudioGreen
                    JobStatus.FAILED -> "Hata" to StudioRed
                    JobStatus.CANCELLED -> "İptal" to StudioMuted
                }
                Text(badge.first, color = badge.second, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
            }
            LinearProgressIndicator(
                progress = { if (job.status == JobStatus.COMPLETED) 1f else job.progress.coerceIn(0.04f, 1f) },
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(4.dp)),
                color = when (job.status) {
                    JobStatus.COMPLETED -> StudioGreen
                    JobStatus.FAILED -> StudioRed
                    JobStatus.CANCELLED -> StudioMuted
                    JobStatus.RUNNING -> StudioAccent
                },
                trackColor = StudioBorder,
            )
            val szText = buildString {
                append(StorageHelper.formatBytes(job.originalSize))
                job.output?.let { append(" → ${StorageHelper.formatBytes(it.size)} · ${it.fileName}") }
            }
            Text(szText, color = StudioMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            job.error?.let { Text(it, color = if (job.status == JobStatus.CANCELLED) StudioMuted else StudioRed, fontSize = 11.sp) }
            if (job.status == JobStatus.RUNNING) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(onClick = { onCancel(job) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp)) {
                        Text("İptal", fontSize = 12.sp, color = StudioAmber)
                    }
                }
            }
            if (job.status == JobStatus.COMPLETED) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (job.category == "image" && job.originalLocalFile != null && job.targetLabel in setOf("WEBP", "JPG", "PNG")) {
                        OutlinedButton(onClick = { onCompare(job) }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)) { Text("Karşılaştır", fontSize = 12.sp) }
                    }
                    OutlinedButton(onClick = { onOpen(job) }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)) { Text("Aç", fontSize = 12.sp) }
                    Button(onClick = { onShare(job) }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp)) { Text("Paylaş", fontSize = 12.sp) }
                }
            }
        }
    }
}

internal fun decodePreviewBitmap(file: File?, maxDim: Int = 1080): Bitmap? {
    if (file == null || !file.isFile) return null
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val sample = ImageEngine.computeInSampleSize(bounds.outWidth, bounds.outHeight, maxDim = maxDim)
        val bmp = BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return null
        val orientation = try {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val matrix = Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                    setRotate(180f)
                    postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    setRotate(90f)
                    postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    setRotate(-90f)
                    postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(270f)
                else -> return bmp
            }
        }
        val transformed = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
        if (transformed !== bmp) bmp.recycle()
        transformed
    } catch (_: Exception) {
        null
    }
}

@Composable
private fun BeforeAfterDialog(job: StudioJob, onDismiss: () -> Unit) {
    var split by remember { mutableFloatStateOf(0.5f) }
    var origBmp by remember(job.id) { mutableStateOf<Bitmap?>(null) }
    var outBmp by remember(job.id) { mutableStateOf<Bitmap?>(null) }
    var isLoading by remember(job.id) { mutableStateOf(true) }

    LaunchedEffect(job.id, job.originalLocalFile, job.output?.localFile) {
        isLoading = true
        val (decodedOrig, decodedOut) = withContext(Dispatchers.IO) {
            decodePreviewBitmap(job.originalLocalFile, maxDim = 1080) to
                decodePreviewBitmap(job.output?.localFile, maxDim = 1080)
        }
        origBmp = decodedOrig
        outBmp = decodedOut
        isLoading = false
    }

    // Clear Compose references on exit without recycle() so in-flight draw frames never crash.
    DisposableEffect(job.id) {
        onDispose {
            origBmp = null
            outBmp = null
        }
    }

    val origImage = remember(origBmp) { origBmp?.asImageBitmap() }
    val outImage = remember(outBmp) { outBmp?.asImageBitmap() }

    Dialog(onDismissRequest = onDismiss) {
        Card(colors = CardDefaults.cardColors(containerColor = StudioCard), shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Öncesi / Sonrası", color = StudioText, fontWeight = FontWeight.Bold)
                if (origImage != null && outImage != null) {
                    Box(Modifier.fillMaxWidth().height(260.dp).background(Color.Black, RoundedCornerShape(8.dp)).clip(RoundedCornerShape(8.dp))) {
                        Image(outImage, "Sonrası", Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        Canvas(Modifier.fillMaxSize()) {
                            clipRect(right = size.width * split) {
                                drawImage(origImage, dstSize = IntSize(size.width.toInt(), size.height.toInt()))
                            }
                            drawLine(Color.White, Offset(size.width * split, 0f), Offset(size.width * split, size.height), strokeWidth = 4f)
                        }
                    }
                    Slider(split, { split = it })
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Orijinal: ${StorageHelper.formatBytes(job.originalSize)}", color = StudioMuted, fontSize = 11.sp)
                        Text("Yeni: ${StorageHelper.formatBytes(job.output?.size ?: 0)}", color = StudioGreen, fontSize = 11.sp)
                    }
                } else {
                    Box(Modifier.fillMaxWidth().height(260.dp).background(Color.Black, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                        if (isLoading) CircularProgressIndicator(color = StudioAccent)
                        else Text("Önizleme yüklenemedi.", color = StudioMuted, fontSize = 12.sp)
                    }
                }
                Button(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Kapat") }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Interactive PDF & LaTeX Studio (Direct On-PDF Editing + .tex Live Compiler)
// ---------------------------------------------------------------------------
@Composable
private fun PdfLatexStudioScreen(vm: StudioViewModel, onPickPdf: () -> Unit) {
    var editingSpan by remember { mutableStateOf<PdfSpan?>(null) }
    var spanDraft by remember { mutableStateOf("") }
    var showLatexDialog by remember { mutableStateOf(false) }
    var showTextDialog by remember { mutableStateOf(false) }
    var textDraft by remember { mutableStateOf("") }
    var showSigDialog by remember { mutableStateOf(false) }
    var stageSize by remember { mutableStateOf(IntSize(1, 1)) }

    Column(Modifier.fillMaxSize()) {
        // Mode Switch
        Row(
            Modifier.fillMaxWidth().background(StudioSurface).padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(vm.pdfLatexSubMode == "pdf", { vm.pdfLatexSubMode = "pdf" }, { Text("PDF Düzenle") })
            FilterChip(vm.pdfLatexSubMode == "tex", { vm.pdfLatexSubMode = "tex" }, { Text("LaTeX (.tex)") })
        }

        if (vm.pdfLatexSubMode == "tex") {
            Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ChipRow(
                    listOf(
                        "\\section{Başlık}" to "\\section",
                        "\\frac{a}{b}" to "a/b",
                        "\\sqrt{x}" to "√x",
                        "\\int_{0}^{\\infty} e^{-x^2} dx" to "∫",
                        "\\sum_{i=1}^{n} i" to "∑",
                    ),
                    "",
                ) { snip -> vm.texSource += "\n$snip\n" }
                OutlinedTextField(
                    value = vm.texSource,
                    onValueChange = { vm.texSource = it },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    label = { Text("LaTeX Kaynak Kodu (.tex)") },
                )
                Button(onClick = { vm.compileTexToPdf() }, modifier = Modifier.fillMaxWidth()) {
                    Text("PDF Olarak Derle & Kaydet (Çevrimdışı)")
                }
            }
        } else {
            // Direct PDF Visual & LaTeX Editor
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedButton(onClick = onPickPdf, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("PDF Aç", fontSize = 12.sp) }
                if (vm.activePdfFile != null) {
                    FilterChip(vm.pdfTool == "text", { vm.pdfTool = "text" }, { Text("Metin") })
                    Button(onClick = { vm.refreshLatexPreview(); showLatexDialog = true }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("∑ LaTeX", fontSize = 12.sp) }
                    OutlinedButton(onClick = { showTextDialog = true }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("+ Metin", fontSize = 12.sp) }
                    OutlinedButton(onClick = { vm.addBoxOverlay("whiteout") }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("Silgi", fontSize = 12.sp) }
                    OutlinedButton(onClick = { vm.addBoxOverlay("highlight") }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("Vurgula", fontSize = 12.sp) }
                    OutlinedButton(onClick = { showSigDialog = true }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("İmza", fontSize = 12.sp) }
                    OutlinedButton(onClick = { vm.rotateActivePage() }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text("↻", fontSize = 13.sp) }
                    OutlinedButton(onClick = { vm.convertActivePdfToTex() }, contentPadding = PaddingValues(horizontal = 10.dp)) { Text(".tex'e Çevir", fontSize = 12.sp) }
                    Button(onClick = { vm.exportEditedPdf() }, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("Kaydet", fontSize = 12.sp) }
                }
            }

            val bmp = vm.activePdfBitmap
            val pageMeta = vm.pdfPagesMeta.getOrNull(vm.activePdfPageIndex)
            if (bmp == null || pageMeta == null) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("∑", color = StudioAccentLight, fontSize = 48.sp, fontFamily = FontFamily.Serif)
                        Text("PDF veya LaTeX PDF üzerinde direkt düzenleme", color = StudioText, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text("Satıra dokunup yazıyı değiştirin, eski formüllerin üzerine yeni Computer Modern LaTeX denklemi yerleştirin, imza ekleyin.", color = StudioMuted, fontSize = 12.5.sp)
                        Button(onClick = onPickPdf) { Text("PDF Seç") }
                    }
                }
            } else {
                // Page selector
                if (vm.pdfPagesMeta.size > 1) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { vm.selectPdfPage(vm.activePdfPageIndex - 1) }, enabled = vm.activePdfPageIndex > 0) { Text("◀ Önceki") }
                        Text("Sayfa ${vm.activePdfPageIndex + 1} / ${vm.pdfPagesMeta.size}" + if (vm.activePdfPageIndex in vm.deletedPages) " (SİLİNDİ)" else "", color = StudioText, fontSize = 12.sp)
                        TextButton(onClick = { vm.selectPdfPage(vm.activePdfPageIndex + 1) }, enabled = vm.activePdfPageIndex < vm.pdfPagesMeta.lastIndex) { Text("Sonraki ▶") }
                    }
                }

                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(10.dp),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    val aspect = bmp.width.toFloat() / bmp.height.coerceAtLeast(1)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(aspect)
                            .background(Color.White)
                            .onSizeChanged { stageSize = it },
                    ) {
                        Image(bmp.asImageBitmap(), "PDF Sayfa", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)

                        val scaleX = stageSize.width.toFloat() / pageMeta.widthPt.coerceAtLeast(1f)
                        val scaleY = stageSize.height.toFloat() / pageMeta.heightPt.coerceAtLeast(1f)

                        // Tappable original PDF text spans
                        pageMeta.spans.forEach { sp ->
                            val edit = vm.spanEdits[sp.id]
                            Box(
                                Modifier
                                    .offset { IntOffset((sp.x0 * scaleX).roundToInt(), (sp.y0Top * scaleY).roundToInt()) }
                                    .size(
                                        width = ((sp.x1 - sp.x0) * scaleX / 3f).dp.coerceAtLeast(24.dp),
                                        height = ((sp.y1Top - sp.y0Top) * scaleY / 3f).dp.coerceAtLeast(14.dp),
                                    )
                                    .background(if (edit != null) Color.White else StudioAccent.copy(alpha = 0.08f))
                                    .clickable {
                                        editingSpan = sp
                                        spanDraft = edit?.second ?: sp.text
                                    },
                            ) {
                                if (edit != null) {
                                    Text(edit.second, color = Color.Black, fontSize = 8.sp, maxLines = 1)
                                }
                            }
                        }

                        // Draggable overlays (LaTeX equations, text boxes, whiteout, highlight, signature)
                        vm.overlays.filter { it.pageIndex == vm.activePdfPageIndex }.forEach { ov ->
                            var ox by remember(ov.id) { mutableFloatStateOf(ov.xPt) }
                            var oy by remember(ov.id) { mutableFloatStateOf(ov.yTopPt) }
                            Box(
                                Modifier
                                    .offset { IntOffset((ox * scaleX).roundToInt(), (oy * scaleY).roundToInt()) }
                                    .width((ov.wPt * scaleX / 2.75f).dp.coerceAtLeast(36.dp))
                                    .height((ov.hPt * scaleY / 2.75f).dp.coerceAtLeast(18.dp))
                                    .border(1.dp, StudioAccent)
                                    .background(
                                        when {
                                            ov.type == "whiteout" -> Color.White
                                            ov.type == "highlight" -> Color(0x55FDE047)
                                            ov.maskBackground && ov.type == "latex" -> Color.White
                                            else -> Color.Transparent
                                        }
                                    )
                                    .pointerInput(ov.id, scaleX, scaleY) {
                                        detectDragGestures { change, drag ->
                                            change.consume()
                                            ox = (ox + drag.x / scaleX.coerceAtLeast(0.1f)).coerceAtLeast(0f)
                                            oy = (oy + drag.y / scaleY.coerceAtLeast(0.1f)).coerceAtLeast(0f)
                                            val idx = vm.overlays.indexOfFirst { it.id == ov.id }
                                            if (idx >= 0) vm.overlays[idx] = vm.overlays[idx].copy(xPt = ox, yTopPt = oy)
                                        }
                                    },
                            ) {
                                when (ov.type) {
                                    "latex", "signature" -> ov.bitmap?.let { Image(it.asImageBitmap(), ov.type, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                                    "text" -> Text(ov.content, color = Color.Black, fontSize = 10.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Span edit dialog
    editingSpan?.let { sp ->
        AlertDialog(
            onDismissRequest = { editingSpan = null },
            title = { Text("PDF Metnini Düzenle") },
            text = { OutlinedTextField(spanDraft, { spanDraft = it }, label = { Text("Yeni metin") }, modifier = Modifier.fillMaxWidth()) },
            confirmButton = {
                Button(onClick = {
                    if (spanDraft == sp.text) vm.spanEdits.remove(sp.id)
                    else vm.spanEdits[sp.id] = sp to spanDraft
                    editingSpan = null
                }) { Text("Uygula") }
            },
            dismissButton = { TextButton(onClick = { editingSpan = null }) { Text("Vazgeç") } },
        )
    }

    // LaTeX formula dialog
    if (showLatexDialog) {
        var maskBg by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { showLatexDialog = false },
            title = { Text("LaTeX Denklem Ekle") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        vm.latexFormulaDraft,
                        { vm.refreshLatexPreview(it) },
                        label = { Text("LaTeX Formülü") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(maskBg, { maskBg = it })
                        Text("Eski denklemi kapatmak için beyaz maske", fontSize = 12.sp)
                    }
                    Box(Modifier.fillMaxWidth().height(90.dp).background(Color.White, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                        vm.latexPreviewBmp?.let { Image(it.asImageBitmap(), "Önizleme", Modifier.padding(6.dp), contentScale = ContentScale.Fit) }
                            ?: Text("Önizleme", color = Color.Gray, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    vm.addLatexOverlayToCurrentPage(vm.latexFormulaDraft, maskBg)
                    showLatexDialog = false
                }) { Text("PDF'e Yerleştir") }
            },
            dismissButton = { TextButton(onClick = { showLatexDialog = false }) { Text("Vazgeç") } },
        )
    }

    if (showTextDialog) {
        AlertDialog(
            onDismissRequest = { showTextDialog = false },
            title = { Text("Metin Kutusu Ekle") },
            text = { OutlinedTextField(textDraft, { textDraft = it }, label = { Text("Metin") }, modifier = Modifier.fillMaxWidth()) },
            confirmButton = {
                Button(onClick = { if (textDraft.isNotBlank()) vm.addTextOverlay(textDraft); textDraft = ""; showTextDialog = false }) { Text("Ekle") }
            },
            dismissButton = { TextButton(onClick = { showTextDialog = false }) { Text("Vazgeç") } },
        )
    }

    if (showSigDialog) {
        val strokes = remember { mutableStateListOf<List<Offset>>() }
        var curStroke by remember { mutableStateOf<List<Offset>>(emptyList()) }
        var sigCanvasSize by remember { mutableStateOf(IntSize(600, 220)) }
        AlertDialog(
            onDismissRequest = { showSigDialog = false },
            title = { Text("İmza Çiz") },
            text = {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(160.dp)
                        .background(Color.White, RoundedCornerShape(8.dp))
                        .onSizeChanged { sigCanvasSize = it }
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { curStroke = listOf(it) },
                                onDrag = { change, _ -> change.consume(); curStroke = curStroke + change.position },
                                onDragEnd = { strokes.add(curStroke); curStroke = emptyList() },
                            )
                        },
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        (strokes + listOf(curStroke)).forEach { pts ->
                            for (i in 1 until pts.size) drawLine(Color(0xFF111827), pts[i - 1], pts[i], strokeWidth = 5f)
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val bmp = Bitmap.createBitmap(sigCanvasSize.width.coerceAtLeast(100), sigCanvasSize.height.coerceAtLeast(60), Bitmap.Config.ARGB_8888)
                    val c = AndroidCanvas(bmp)
                    val p = AndroidPaint().apply { color = AndroidColor.BLACK; strokeWidth = 5f; style = AndroidPaint.Style.STROKE; isAntiAlias = true }
                    strokes.forEach { pts ->
                        if (pts.size > 1) {
                            val path = AndroidPath().apply { moveTo(pts[0].x, pts[0].y); pts.drop(1).forEach { lineTo(it.x, it.y) } }
                            c.drawPath(path, p)
                        }
                    }
                    vm.addSignatureOverlay(bmp)
                    showSigDialog = false
                }) { Text("Ekle") }
            },
            dismissButton = { TextButton(onClick = { strokes.clear() }) { Text("Temizle") } },
        )
    }
}

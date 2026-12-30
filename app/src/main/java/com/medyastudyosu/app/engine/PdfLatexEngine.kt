package com.medyastudyosu.app.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import com.tom_roush.pdfbox.util.Matrix
import ru.noties.jlatexmath.JLatexMathDrawable
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.Locale
import kotlin.math.roundToInt

data class PdfSpan(
    val id: String,
    val pageIndex: Int,
    val text: String,
    val x0: Float,
    val y0Top: Float, // top-down PDF pt
    val x1: Float,
    val y1Top: Float,
    val fontSize: Float,
)

data class PdfOverlay(
    val id: String,
    val pageIndex: Int,
    val type: String, // latex | text | whiteout | highlight | signature
    val xPt: Float,
    val yTopPt: Float,
    val wPt: Float,
    val hPt: Float,
    val content: String = "",
    val maskBackground: Boolean = true,
    val colorInt: Int = Color.BLACK,
    val fontSizePt: Float = 14f,
    val bitmap: Bitmap? = null,
)

data class PdfPageMeta(
    val pageIndex: Int,
    val widthPt: Float,
    val heightPt: Float,
    val spans: List<PdfSpan>,
)

object PdfLatexEngine {

    fun assetFontProvider(context: Context): (String, Boolean) -> InputStream? = { family, bold ->
        val fileName = when (family) {
            "mono" -> "DejaVuSansMono.ttf"
            "sans" -> if (bold) "DejaVuSans-Bold.ttf" else "DejaVuSans.ttf"
            else -> if (bold) "DejaVuSerif-Bold.ttf" else "DejaVuSerif.ttf"
        }
        try { context.assets.open("fonts/$fileName") } catch (_: Exception) { null }
    }

    // -----------------------------------------------------------------------
    // PDF Utilities
    // -----------------------------------------------------------------------
    fun compressPdf(src: File, dst: File, quality: Int = 70): File {
        PDDocument.load(src).use { doc ->
            val seen = HashSet<com.tom_roush.pdfbox.cos.COSObject>()
            for (page in doc.pages) {
                val res = page.resources ?: continue
                for (name in res.xObjectNames) {
                    val xobj = res.getXObject(name)
                    if (xobj is PDImageXObject && seen.add(com.tom_roush.pdfbox.cos.COSObject(xobj.cosObject))) {
                        try {
                            val bmp = xobj.image ?: continue
                            val maxSide = if (quality < 55) 960 else 1400
                            val scaled = if (maxOf(bmp.width, bmp.height) > maxSide) {
                                val r = maxSide.toFloat() / maxOf(bmp.width, bmp.height)
                                Bitmap.createScaledBitmap(bmp, (bmp.width * r).roundToInt(), (bmp.height * r).roundToInt(), true)
                            } else bmp
                            val replacement = JPEGFactory.createFromImage(doc, scaled, quality.coerceIn(30, 92) / 100f)
                            res.put(name, replacement)
                            if (scaled !== bmp) scaled.recycle()
                        } catch (_: Exception) {}
                    }
                }
            }
            doc.save(dst)
        }
        return dst
    }

    fun mergePdfs(inputs: List<File>, dst: File): File {
        val out = PDDocument()
        val opened = mutableListOf<PDDocument>()
        try {
            for (f in inputs) {
                val sub = PDDocument.load(f)
                opened.add(sub)
                for (p in sub.pages) out.importPage(p)
            }
            out.save(dst)
        } finally {
            for (sub in opened) {
                try { sub.close() } catch (_: Exception) {}
            }
            out.close()
        }
        return dst
    }

    fun splitPdf(src: File, dst: File, rangeSpec: String): File {
        PDDocument.load(src).use { doc ->
            val indices = parsePageRanges(rangeSpec, doc.numberOfPages)
            PDDocument().use { out ->
                for (idx in indices) out.importPage(doc.getPage(idx))
                out.save(dst)
            }
        }
        return dst
    }

    fun protectPdf(src: File, dst: File, password: String): File {
        PDDocument.load(src).use { doc ->
            val ap = AccessPermission()
            val spp = StandardProtectionPolicy(password, password, ap).apply {
                encryptionKeyLength = 256
                permissions = ap
            }
            doc.protect(spp)
            doc.save(dst)
        }
        return dst
    }

    fun unlockPdf(src: File, dst: File, password: String): File {
        PDDocument.load(src, password).use { doc ->
            doc.isAllSecurityToBeRemoved = true
            doc.save(dst)
        }
        return dst
    }

    fun stampPdf(
        src: File,
        dst: File,
        addNumbers: Boolean,
        watermarkText: String,
        fontProvider: (String, Boolean) -> InputStream?,
    ): File {
        PDDocument.load(src).use { doc ->
            val font = fontProvider("sans", true)?.use { PDType0Font.load(doc, it) } ?: error("Font bulunamadı")
            val total = doc.numberOfPages
            doc.pages.forEachIndexed { idx, page ->
                val rect = page.mediaBox
                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                    if (watermarkText.isNotBlank()) {
                        val gs = PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = 0.16f }
                        cs.setGraphicsStateParameters(gs)
                        cs.setNonStrokingColor(0.45f, 0.45f, 0.45f)
                        val fs = (minOf(rect.width, rect.height) / 8f).coerceAtLeast(20f)
                        val safe = OfficeEngine.sanitizeForFont(watermarkText, font)
                        cs.beginText()
                        cs.setFont(font, fs)
                        cs.setTextMatrix(Matrix.getRotateInstance(Math.toRadians(45.0), rect.width * 0.25f, rect.height * 0.35f))
                        cs.showText(safe)
                        cs.endText()
                        cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = 1f })
                    }
                    if (addNumbers) {
                        val label = "${idx + 1} / $total"
                        val tw = font.getStringWidth(label) / 1000f * 10f
                        cs.setNonStrokingColor(0.2f, 0.2f, 0.2f)
                        cs.beginText()
                        cs.setFont(font, 10f)
                        cs.newLineAtOffset((rect.width - tw) / 2f, 22f)
                        cs.showText(label)
                        cs.endText()
                    }
                }
            }
            doc.save(dst)
        }
        return dst
    }

    fun parsePageRanges(spec: String, total: Int): List<Int> {
        if (spec.isBlank()) return (0 until total).toList()
        val out = mutableListOf<Int>()
        for (part in spec.split(",")) {
            val p = part.trim()
            if (p.isEmpty()) continue
            if ("-" in p) {
                val (aStr, bStr) = p.split("-", limit = 2)
                val a = aStr.trim().toIntOrNull() ?: 1
                val b = bStr.trim().toIntOrNull() ?: total
                for (i in minOf(a, b).coerceAtLeast(1)..maxOf(a, b).coerceAtMost(total)) out += i - 1
            } else {
                val i = p.toIntOrNull()
                if (i != null && i in 1..total) out += i - 1
            }
        }
        return out.ifEmpty { (0 until total).toList() }
    }

    // -----------------------------------------------------------------------
    // Direct On-PDF Visual Inspection & Export
    // -----------------------------------------------------------------------
    fun inspectPdf(src: File): List<PdfPageMeta> {
        val result = mutableListOf<PdfPageMeta>()
        PDDocument.load(src).use { doc ->
            for (pIdx in 0 until doc.numberOfPages) {
                val page = doc.getPage(pIdx)
                val box = page.mediaBox
                val spans = mutableListOf<PdfSpan>()
                var counter = 0
                val stripper = object : PDFTextStripper() {
                    override fun writeString(text: String, positions: MutableList<TextPosition>) {
                        val clean = text.replace("\u00A0", " ").trim()
                        if (clean.isEmpty() || positions.isEmpty()) return
                        val x0 = positions.minOf { it.xDirAdj }
                        val x1 = positions.maxOf { it.xDirAdj + it.widthDirAdj }
                        val yTop = positions.minOf { it.yDirAdj - it.heightDir }
                        val yBot = positions.maxOf { it.yDirAdj + 2f }
                        val fs = positions.maxOf { it.fontSizeInPt }.coerceAtLeast(8f)
                        spans += PdfSpan(
                            id = "p${pIdx}_s${counter++}",
                            pageIndex = pIdx,
                            text = clean,
                            x0 = x0,
                            y0Top = yTop,
                            x1 = x1,
                            y1Top = yBot,
                            fontSize = fs,
                        )
                    }
                }
                stripper.startPage = pIdx + 1
                stripper.endPage = pIdx + 1
                stripper.getText(doc)
                result += PdfPageMeta(pIdx, box.width, box.height, spans)
            }
        }
        return result
    }

    private fun renderOpenPage(renderer: PdfRenderer, pageIndex: Int, targetWidthPx: Int): Bitmap {
        renderer.openPage(pageIndex.coerceIn(0, (renderer.pageCount - 1).coerceAtLeast(0))).use { pg ->
            val scale = targetWidthPx.toFloat() / pg.width.coerceAtLeast(1)
            val h = (pg.height * scale).roundToInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(targetWidthPx, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            pg.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bmp
        }
    }

    fun renderPageBitmap(pdfFile: File, pageIndex: Int, targetWidthPx: Int = 1100): Bitmap {
        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                return renderOpenPage(r, pageIndex, targetWidthPx)
            }
        }
    }

    fun renderAllPagesToPngBytes(pdfFile: File, widthPx: Int = 1280): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                for (i in 0 until r.pageCount) {
                    val bmp = renderOpenPage(r, i, widthPx)
                    val baos = ByteArrayOutputStream()
                    try {
                        bmp.compress(Bitmap.CompressFormat.PNG, 95, baos)
                    } finally {
                        bmp.recycle()
                    }
                    out += baos.toByteArray()
                }
            }
        }
        return out
    }

    fun applyEdits(
        src: File,
        dst: File,
        spanEdits: Map<String, Pair<PdfSpan, String>>,
        overlays: List<PdfOverlay>,
        deletedPages: Set<Int>,
        rotations: Map<Int, Int>,
        fontProvider: (String, Boolean) -> InputStream?,
    ): File {
        PDDocument.load(src).use { doc ->
            val out = PDDocument()
            try {
                val serif = fontProvider("serif", false)?.use { PDType0Font.load(out, it) } ?: error("Serif font yüklenemedi")
                val origToNew = HashMap<Int, PDPage>()
                for (i in 0 until doc.numberOfPages) {
                    if (i in deletedPages) continue
                    val imported = out.importPage(doc.getPage(i))
                    val rot = rotations[i] ?: 0
                    if (rot % 360 != 0) imported.rotation = (imported.rotation + rot) % 360
                    origToNew[i] = imported
                }
                if (out.numberOfPages == 0) error("Tüm sayfalar silindiği için PDF kaydedilemedi.")

                for ((origIdx, page) in origToNew) {
                    val box = page.mediaBox
                    val pEdits = spanEdits.values.filter { it.first.pageIndex == origIdx }
                    val pOverlays = overlays.filter { it.pageIndex == origIdx }
                    if (pEdits.isEmpty() && pOverlays.isEmpty()) continue

                    PDPageContentStream(out, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                        // 1. In-place text span edits (white mask + Unicode Turkish re-insertion)
                        for ((sp, newText) in pEdits) {
                            val pad = 1.5f
                            val rectX = sp.x0 - pad
                            val rectYBottom = box.height - sp.y1Top - pad
                            val rectW = (sp.x1 - sp.x0) + pad * 2f
                            val rectH = (sp.y1Top - sp.y0Top) + pad * 2f
                            cs.setNonStrokingColor(1f, 1f, 1f)
                            cs.addRect(rectX, rectYBottom, rectW, rectH)
                            cs.fill()
                            if (newText.isNotEmpty()) {
                                cs.setNonStrokingColor(0f, 0f, 0f)
                                cs.beginText()
                                cs.setFont(serif, sp.fontSize)
                                cs.newLineAtOffset(sp.x0, box.height - sp.y1Top + 2f)
                                cs.showText(OfficeEngine.sanitizeForFont(newText, serif))
                                cs.endText()
                            }
                        }

                        // 2. Added overlays (LaTeX equation, free text, whiteout, highlight, signature)
                        for (ov in pOverlays) {
                            val yBot = box.height - (ov.yTopPt + ov.hPt)
                            when (ov.type) {
                                "whiteout" -> {
                                    cs.setNonStrokingColor(1f, 1f, 1f)
                                    cs.addRect(ov.xPt, yBot, ov.wPt, ov.hPt)
                                    cs.fill()
                                }
                                "highlight" -> {
                                    cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = 0.34f })
                                    cs.setNonStrokingColor(0.99f, 0.88f, 0.28f)
                                    cs.addRect(ov.xPt, yBot, ov.wPt, ov.hPt)
                                    cs.fill()
                                    cs.setGraphicsStateParameters(PDExtendedGraphicsState().apply { nonStrokingAlphaConstant = 1f })
                                }
                                "text" -> {
                                    if (ov.maskBackground) {
                                        cs.setNonStrokingColor(1f, 1f, 1f)
                                        cs.addRect(ov.xPt, yBot, ov.wPt, ov.hPt)
                                        cs.fill()
                                    }
                                    cs.setNonStrokingColor(
                                        Color.red(ov.colorInt) / 255f,
                                        Color.green(ov.colorInt) / 255f,
                                        Color.blue(ov.colorInt) / 255f,
                                    )
                                    cs.beginText()
                                    cs.setFont(serif, ov.fontSizePt)
                                    cs.newLineAtOffset(ov.xPt + 2f, yBot + ov.hPt - ov.fontSizePt)
                                    cs.showText(OfficeEngine.sanitizeForFont(ov.content, serif))
                                    cs.endText()
                                }
                                "latex" -> {
                                    if (ov.maskBackground) {
                                        cs.setNonStrokingColor(1f, 1f, 1f)
                                        cs.addRect(ov.xPt, yBot, ov.wPt, ov.hPt)
                                        cs.fill()
                                    }
                                    val createdTemp = ov.bitmap == null
                                    val bmp = ov.bitmap ?: renderLatexBitmap(ov.content, textSizePx = 72f, colorInt = ov.colorInt)
                                    if (bmp != null) {
                                        try {
                                            val pdImg = LosslessFactory.createFromImage(out, bmp)
                                            cs.drawImage(pdImg, ov.xPt, yBot, ov.wPt, ov.hPt)
                                        } finally {
                                            if (createdTemp) bmp.recycle()
                                        }
                                    }
                                }
                                "signature" -> {
                                    val bmp = ov.bitmap
                                    if (bmp != null) {
                                        val pdImg = LosslessFactory.createFromImage(out, bmp)
                                        cs.drawImage(pdImg, ov.xPt, yBot, ov.wPt, ov.hPt)
                                    }
                                }
                            }
                        }
                    }
                }
                out.save(dst)
            } finally {
                out.close()
            }
        }
        return dst
    }

    // -----------------------------------------------------------------------
    // Native Computer Modern LaTeX Renderer & Offline .tex -> PDF Compiler
    // -----------------------------------------------------------------------
    fun renderLatexBitmap(latex: String, textSizePx: Float = 56f, colorInt: Int = Color.BLACK): Bitmap? {
        val clean = latex.trim()
            .removePrefix("$$").removeSuffix("$$")
            .removePrefix("\\[").removeSuffix("\\]")
            .removePrefix("$").removeSuffix("$")
            .trim()
        if (clean.isEmpty()) return null
        return try {
            val drawable = JLatexMathDrawable.builder(clean)
                .textSize(textSizePx)
                .color(colorInt)
                .padding(8)
                .build()
            val w = drawable.intrinsicWidth.coerceAtLeast(16)
            val h = drawable.intrinsicHeight.coerceAtLeast(16)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, w, h)
            drawable.draw(canvas)
            bmp
        } catch (_: Exception) {
            null
        }
    }

    fun compileTexToPdf(source: String, dst: File, fontProvider: (String, Boolean) -> InputStream?): File {
        var title = "LaTeX Belgesi"
        Regex("\\\\title\\{([^}]*)\\}").find(source)?.let { title = it.groupValues[1].trim() }
        val bodyMatch = Regex("\\\\begin\\{document\\}(.*)\\\\end\\{document\\}", RegexOption.DOT_MATCHES_ALL).find(source)
        val body = bodyMatch?.groupValues?.get(1) ?: source

        val doc = PDDocument()
        try {
            val regular = fontProvider("serif", false)?.use { PDType0Font.load(doc, it) } ?: error("Serif font yüklenemedi")
            val bold = fontProvider("serif", true)?.use { PDType0Font.load(doc, it) } ?: regular

            val pageSize = PDRectangle.A4
            val margin = 52f
            val contentW = pageSize.width - margin * 2
            var page = PDPage(pageSize).also { doc.addPage(it) }
            var cs = PDPageContentStream(doc, page)
            var y = pageSize.height - margin

            fun newPage() {
                cs.close()
                page = PDPage(pageSize).also { doc.addPage(it) }
                cs = PDPageContentStream(doc, page)
                y = pageSize.height - margin
            }

            fun drawCentered(text: String, f: PDType0Font, sz: Float) {
                val safe = OfficeEngine.sanitizeForFont(text, f)
                val w = f.getStringWidth(safe) / 1000f * sz
                if (y < margin + sz * 1.4f) newPage()
                cs.beginText(); cs.setFont(f, sz); cs.newLineAtOffset(((pageSize.width - w) / 2f).coerceAtLeast(margin), y); cs.showText(safe); cs.endText()
                y -= sz * 1.5f
            }

            // Title header
            if (body.contains("\\maketitle")) {
                drawCentered(title, bold, 19f)
                Regex("\\\\author\\{([^}]*)\\}").find(source)?.let {
                    drawCentered(it.groupValues[1], regular, 12f)
                }
                y -= 10f
            }

            // Split display equations \[...\] or \begin{equation}...\end{equation}
            val eqPattern = Regex("\\\\\\[(.*?)\\\\\\]|\\$\\$(.*?)\\$\\$|\\\\begin\\{equation\\*?\\}(.*?)\\\\end\\{equation\\*?\\}", RegexOption.DOT_MATCHES_ALL)
            var cursor = 0
            fun emitTextChunk(chunk: String) {
                for (rawLine in chunk.lines()) {
                    val ln = rawLine
                        .replace("\\maketitle", "")
                        .replace("\\begin{itemize}", "").replace("\\end{itemize}", "")
                        .replace("\\begin{enumerate}", "").replace("\\end{enumerate}", "")
                        .replace("\\item", "• ")
                        .replace(Regex("\\\\textbf\\{([^}]*)\\}"), "$1")
                        .replace(Regex("\\\\textit\\{([^}]*)\\}"), "$1")
                        .trim()
                    if (ln.isEmpty()) continue
                    val sec = Regex("^\\\\(sub)?section\\*?\\{([^}]*)\\}").find(ln)
                    if (sec != null) {
                        val sz = if (sec.groupValues[1].isEmpty()) 15f else 12.5f
                        y -= 8f
                        if (y < margin + sz * 1.5f) newPage()
                        cs.beginText(); cs.setFont(bold, sz); cs.newLineAtOffset(margin, y)
                        cs.showText(OfficeEngine.sanitizeForFont(sec.groupValues[2], bold))
                        cs.endText()
                        y -= sz * 1.6f
                    } else {
                        val safe = OfficeEngine.sanitizeForFont(ln, regular)
                        val words = safe.split(Regex("\\s+")).filter { it.isNotEmpty() }
                        var cur = StringBuilder()
                        for (w in words) {
                            val trial = if (cur.isEmpty()) w else "$cur $w"
                            if (regular.getStringWidth(trial) / 1000f * 11f > contentW && cur.isNotEmpty()) {
                                if (y < margin + 16f) newPage()
                                cs.beginText(); cs.setFont(regular, 11f); cs.newLineAtOffset(margin, y); cs.showText(cur.toString()); cs.endText()
                                y -= 16f
                                cur = StringBuilder(w)
                            } else cur = StringBuilder(trial)
                        }
                        if (cur.isNotEmpty()) {
                            if (y < margin + 16f) newPage()
                            cs.beginText(); cs.setFont(regular, 11f); cs.newLineAtOffset(margin, y); cs.showText(cur.toString()); cs.endText()
                            y -= 17f
                        }
                    }
                }
            }

            for (m in eqPattern.findAll(body)) {
                emitTextChunk(body.substring(cursor, m.range.first))
                val expr = (m.groupValues[1].ifEmpty { m.groupValues[2] }).ifEmpty { m.groupValues[3] }.trim()
                val bmp = renderLatexBitmap(expr, textSizePx = 58f, colorInt = Color.BLACK)
                if (bmp != null) {
                    val imgW = minOf(contentW * 0.85f, bmp.width * 0.36f)
                    val imgH = bmp.height * (imgW / bmp.width.coerceAtLeast(1))
                    if (y < margin + imgH + 12f) newPage()
                    val pdImg = LosslessFactory.createFromImage(doc, bmp)
                    cs.drawImage(pdImg, (pageSize.width - imgW) / 2f, y - imgH, imgW, imgH)
                    y -= imgH + 14f
                    bmp.recycle()
                } else {
                    emitTextChunk(expr)
                }
                cursor = m.range.last + 1
            }
            emitTextChunk(body.substring(cursor))
            cs.close()
            doc.save(dst)
        } finally {
            doc.close()
        }
        return dst
    }

    val sampleTurkishTemplate = """
\documentclass[11pt,a4paper]{article}
\title{Mühendislik Raporu Başlığı}
\author{Ad Soyad}
\begin{document}
\maketitle

\section{Giriş}
İkinci dereceden denklemin kökleri aşağıdaki formülle bulunur:
\[
x = \frac{-b \pm \sqrt{b^2 - 4ac}}{2a}
\]

\section{Hesaplamalar}
Gaussian integrali:
\begin{equation}
\int_{0}^{\infty} e^{-x^2} dx = \frac{\sqrt{\pi}}{2}
\end{equation}

\begin{itemize}
\item Türkçe karakter testi: ğ, ü, ş, ı, ö, ç, Ğ, Ü, Ş, İ, Ö, Ç.
\item Tamamen telefonunuzda çevrimdışı derlendi.
\end{itemize}
\end{document}
""".trimIndent()
}

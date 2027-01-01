package com.medyastudyosu.app.engine

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import jxl.Workbook as JxlWorkbook
import jxl.write.Label as JxlLabel
import jxl.write.Number as JxlNumber
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

// ---------------------------------------------------------------------------
// Intermediate Models (pure JVM, zero Android UI dependencies -> testable!)
// ---------------------------------------------------------------------------
data class DocRun(val text: String, val bold: Boolean = false, val italic: Boolean = false)
sealed class DocBlock {
    data class Heading(val level: Int, val text: String) : DocBlock()
    data class Paragraph(val runs: List<DocRun>) : DocBlock()
    data class Table(val rows: List<List<String>>) : DocBlock()
    data object PageBreak : DocBlock()
}
data class DocModel(val title: String, val blocks: List<DocBlock>)
data class SheetModel(val name: String, val rows: List<List<String>>)
data class SlideModel(val title: String, val bullets: List<String>, val tables: List<List<List<String>>> = emptyList(), val imagePngBytes: ByteArray? = null, val notes: String = "")
data class DeckModel(val title: String, val slides: List<SlideModel>)

/**
 * Pure-Kotlin / JVM Office & OpenDocument conversion suite running 100% locally on Android.
 * Supports: DOCX, DOC, RTF, ODT, XLSX, XLS, ODS, PPTX, ODP, PPT, EML, CSV, TSV, JSON, XML, MD, HTML, TXT, TEX, PDF.
 */
object OfficeEngine {

    val wordExts = setOf("docx", "doc", "docm", "dotx", "rtf", "odt", "eml", "msg")
    val sheetExts = setOf("xlsx", "xls", "xlsm", "ods", "csv", "tsv", "json", "xml")
    val slideExts = setOf("pptx", "ppt", "ppsx", "odp")
    val textExts = setOf("md", "markdown", "html", "htm", "txt", "tex")

    fun convert(
        src: File,
        dst: File,
        targetFormat: String,
        fontProvider: (family: String, bold: Boolean) -> InputStream?,
        pdfPageRenderer: ((File) -> List<ByteArray>)? = null,
    ): File {
        val s = src.extension.lowercase(Locale.ROOT)
        val d = targetFormat.trimStart('.').lowercase(Locale.ROOT)
        dst.parentFile?.mkdirs()

        // PDF -> Excel / CSV / TSV / PPTX / ODP / Word / RTF / ODT / Text
        if (s == "pdf") {
            return when (d) {
                "xlsx" -> { writeXlsx(pdfToSheets(src), dst); dst }
                "xls" -> { writeXls(pdfToSheets(src), dst); dst }
                "ods" -> { writeOds(pdfToSheets(src), dst); dst }
                "csv" -> { writeDelimited(pdfToSheets(src), dst, ",", "csv") }
                "tsv" -> { writeDelimited(pdfToSheets(src), dst, "\t", "tsv") }
                "pptx" -> {
                    if (pdfPageRenderer != null) {
                        val imgs = pdfPageRenderer(src)
                        val slides = imgs.mapIndexed { idx, bytes -> SlideModel("Sayfa ${idx + 1}", emptyList(), imagePngBytes = bytes) }
                        writePptx(DeckModel(src.nameWithoutExtension, slides), dst)
                    } else {
                        writePptx(docToDeck(pdfToDoc(src)), dst)
                    }
                    dst
                }
                "odp" -> { writeOdp(docToDeck(pdfToDoc(src)), dst); dst }
                "docx" -> { writeDocx(pdfToDoc(src), dst); dst }
                "rtf", "doc" -> { writeRtf(pdfToDoc(src), dst); dst }
                "odt" -> { writeOdt(pdfToDoc(src), dst); dst }
                "md" -> { dst.writeText(docToMarkdown(pdfToDoc(src)), Charsets.UTF_8); dst }
                "html" -> { dst.writeText(docToHtml(pdfToDoc(src)), Charsets.UTF_8); dst }
                "txt" -> { dst.writeText(docToPlainText(pdfToDoc(src)), Charsets.UTF_8); dst }
                "tex" -> { dst.writeText(docToTex(pdfToDoc(src)), Charsets.UTF_8); dst }
                else -> error("Desteklenmeyen dönüşüm: pdf -> $d")
            }
        }

        // Spreadsheet family
        if (s in sheetExts && (d in sheetExts || d in setOf("pdf", "docx", "rtf", "doc", "odt", "html", "md", "txt"))) {
            val sheets = readWorkbook(src, s)
            return when (d) {
                "xlsx" -> { writeXlsx(sheets, dst); dst }
                "xls" -> { writeXls(sheets, dst); dst }
                "ods" -> { writeOds(sheets, dst); dst }
                "csv" -> writeDelimited(sheets, dst, ",", "csv")
                "tsv" -> writeDelimited(sheets, dst, "\t", "tsv")
                "json" -> { dst.writeText(sheetsToJson(sheets), Charsets.UTF_8); dst }
                "xml" -> { dst.writeText(sheetsToXml(sheets), Charsets.UTF_8); dst }
                "pdf" -> { writeDocToPdf(sheetsToDoc(src.nameWithoutExtension, sheets), dst, landscape = true, fontProvider = fontProvider); dst }
                "docx" -> { writeDocx(sheetsToDoc(src.nameWithoutExtension, sheets), dst); dst }
                "rtf", "doc" -> { writeRtf(sheetsToDoc(src.nameWithoutExtension, sheets), dst); dst }
                "odt" -> { writeOdt(sheetsToDoc(src.nameWithoutExtension, sheets), dst); dst }
                "html" -> { dst.writeText(docToHtml(sheetsToDoc(src.nameWithoutExtension, sheets)), Charsets.UTF_8); dst }
                "md" -> { dst.writeText(docToMarkdown(sheetsToDoc(src.nameWithoutExtension, sheets)), Charsets.UTF_8); dst }
                "txt" -> { dst.writeText(docToPlainText(sheetsToDoc(src.nameWithoutExtension, sheets)), Charsets.UTF_8); dst }
                else -> error("Desteklenmeyen tablo dönüşümü: $s -> $d")
            }
        }

        // Presentation family
        if (s in slideExts) {
            if (s in setOf("pptx", "ppsx") && d == "pdf") {
                return PptxPdfRenderer.renderPptxToPdf(src, dst, fontProvider)
            }
            val deck = readDeck(src, s)
            return when (d) {
                "pptx" -> { writePptx(deck, dst); dst }
                "odp" -> { writeOdp(deck, dst); dst }
                "pdf" -> { writeDeckToPdf(deck, dst, fontProvider); dst }
                "docx" -> { writeDocx(deckToDoc(deck), dst); dst }
                "rtf", "doc" -> { writeRtf(deckToDoc(deck), dst); dst }
                "odt" -> { writeOdt(deckToDoc(deck), dst); dst }
                "md" -> { dst.writeText(docToMarkdown(deckToDoc(deck)), Charsets.UTF_8); dst }
                "html" -> { dst.writeText(docToHtml(deckToDoc(deck)), Charsets.UTF_8); dst }
                "txt" -> { dst.writeText(docToPlainText(deckToDoc(deck)), Charsets.UTF_8); dst }
                else -> error("Desteklenmeyen sunum dönüşümü: $s -> $d")
            }
        }

        // Word / Rich / Text / Email family
        val model = readDocModel(src, s)
        return when (d) {
            "docx" -> { writeDocx(model, dst); dst }
            "rtf", "doc" -> { writeRtf(model, dst); dst }
            "odt" -> { writeOdt(model, dst); dst }
            "pdf" -> { writeDocToPdf(model, dst, landscape = false, fontProvider = fontProvider); dst }
            "pptx" -> { writePptx(docToDeck(model), dst); dst }
            "odp" -> { writeOdp(docToDeck(model), dst); dst }
            "xlsx" -> { writeXlsx(docToSheets(model), dst); dst }
            "xls" -> { writeXls(docToSheets(model), dst); dst }
            "ods" -> { writeOds(docToSheets(model), dst); dst }
            "csv" -> writeDelimited(docToSheets(model), dst, ",", "csv")
            "tsv" -> writeDelimited(docToSheets(model), dst, "\t", "tsv")
            "json" -> { dst.writeText(sheetsToJson(docToSheets(model)), Charsets.UTF_8); dst }
            "html" -> { dst.writeText(docToHtml(model), Charsets.UTF_8); dst }
            "md" -> { dst.writeText(docToMarkdown(model), Charsets.UTF_8); dst }
            "txt" -> { dst.writeText(docToPlainText(model), Charsets.UTF_8); dst }
            "tex" -> { dst.writeText(docToTex(model), Charsets.UTF_8); dst }
            else -> error("Desteklenmeyen belge dönüşümü: $s -> $d")
        }
    }

    // -----------------------------------------------------------------------
    // Zip / XML helpers
    // -----------------------------------------------------------------------
    internal fun readZipEntries(file: File): Map<String, ByteArray> {
        val map = HashMap<String, ByteArray>()
        ZipInputStream(FileInputStream(file)).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                if (!e.isDirectory) {
                    map[e.name.replace('\\', '/')] = zis.readBytes()
                }
                e = zis.nextEntry
            }
        }
        return map
    }

    internal fun parseXml(bytes: ByteArray): Element {
        val clean = if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            bytes.copyOfRange(3, bytes.size)
        } else {
            bytes
        }
        val dbf = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            isExpandEntityReferences = false
            try { isXIncludeAware = false } catch (_: Exception) {}
            try { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) } catch (_: Exception) {}
            try { setFeature("http://xml.org/sax/features/external-general-entities", false) } catch (_: Exception) {}
            try { setFeature("http://xml.org/sax/features/external-parameter-entities", false) } catch (_: Exception) {}
            try { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) } catch (_: Exception) {}
        }
        val builder = dbf.newDocumentBuilder().apply {
            setEntityResolver { _, _ -> org.xml.sax.InputSource(java.io.StringReader("")) }
        }
        return builder.parse(ByteArrayInputStream(clean)).documentElement
    }

    internal fun localName(node: Node): String = node.localName ?: node.nodeName.substringAfter(':')

    internal fun childElements(parent: Element, local: String? = null): List<Element> {
        val out = ArrayList<Element>()
        var n = parent.firstChild
        while (n != null) {
            if (n is Element && (local == null || localName(n) == local)) out.add(n)
            n = n.nextSibling
        }
        return out
    }

    private fun allText(node: Node): String {
        val sb = StringBuilder()
        fun walk(n: Node) {
            if (n.nodeType == Node.TEXT_NODE) sb.append(n.nodeValue)
            var c = n.firstChild
            while (c != null) {
                walk(c)
                c = c.nextSibling
            }
        }
        walk(node)
        return sb.toString()
    }

    private fun xmlEsc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun colIndexToLetters(idx: Int): String {
        var n = idx + 1
        val sb = StringBuilder()
        while (n > 0) {
            val rem = (n - 1) % 26
            sb.insert(0, ('A'.code + rem).toChar())
            n = (n - 1) / 26
        }
        return sb.toString()
    }

    private fun colLettersToIndex(cellRef: String): Int {
        var col = 0
        for (ch in cellRef) {
            if (ch in 'A'..'Z') col = col * 26 + (ch - 'A' + 1)
            else if (ch in 'a'..'z') col = col * 26 + (ch - 'a' + 1)
            else break
        }
        return (col - 1).coerceAtLeast(0)
    }

    // -----------------------------------------------------------------------
    // Readers: Document Family
    // -----------------------------------------------------------------------
    fun readDocModel(src: File, ext: String): DocModel {
        val title = src.nameWithoutExtension
        val blocks = mutableListOf<DocBlock>()

        when (ext.lowercase(Locale.ROOT)) {
            "docx", "docm", "dotx" -> {
                val entries = readZipEntries(src)
                val xml = entries["word/document.xml"] ?: error("DOCX document.xml bulunamadı.")
                val root = parseXml(xml)
                val body = childElements(root, "body").firstOrNull() ?: return DocModel(title, emptyList())
                for (child in childElements(body)) {
                    when (localName(child)) {
                        "p" -> {
                            val pPr = childElements(child, "pPr").firstOrNull()
                            val pStyle = pPr?.let { childElements(it, "pStyle").firstOrNull()?.getAttribute("w:val") ?: "" } ?: ""
                            val runs = mutableListOf<DocRun>()
                            for (r in childElements(child, "r")) {
                                val rPr = childElements(r, "rPr").firstOrNull()
                                val bold = rPr != null && childElements(rPr, "b").isNotEmpty()
                                val italic = rPr != null && childElements(rPr, "i").isNotEmpty()
                                val txt = childElements(r, "t").joinToString("") { allText(it) }
                                if (txt.isNotEmpty()) runs += DocRun(txt, bold, italic)
                            }
                            val joined = runs.joinToString("") { it.text }.trim()
                            if (joined.isNotEmpty()) {
                                val st = pStyle.lowercase(Locale.ROOT)
                                when {
                                    "heading1" in st || "title" in st -> blocks += DocBlock.Heading(1, joined)
                                    "heading2" in st -> blocks += DocBlock.Heading(2, joined)
                                    "heading3" in st -> blocks += DocBlock.Heading(3, joined)
                                    else -> blocks += DocBlock.Paragraph(runs)
                                }
                            }
                        }
                        "tbl" -> {
                            val rows = childElements(child, "tr").map { tr ->
                                childElements(tr, "tc").map { tc ->
                                    childElements(tc, "p").joinToString(" ") { allText(it).trim() }.trim()
                                }
                            }.filter { r -> r.any { it.isNotEmpty() } }
                            if (rows.isNotEmpty()) blocks += DocBlock.Table(rows)
                        }
                    }
                }
            }

            "odt" -> {
                val entries = readZipEntries(src)
                val xml = entries["content.xml"] ?: error("ODT content.xml bulunamadı.")
                val root = parseXml(xml)
                val body = childElements(root, "body").firstOrNull()?.let { childElements(it, "text").firstOrNull() }
                    ?: return DocModel(title, emptyList())
                for (child in childElements(body)) {
                    when (localName(child)) {
                        "h" -> {
                            val txt = allText(child).trim()
                            val lvl = child.getAttribute("text:outline-level").toIntOrNull()?.coerceIn(1, 3) ?: 1
                            if (txt.isNotEmpty()) blocks += DocBlock.Heading(lvl, txt)
                        }
                        "p" -> {
                            val txt = allText(child).trim()
                            if (txt.isNotEmpty()) blocks += DocBlock.Paragraph(listOf(DocRun(txt)))
                        }
                        "table" -> {
                            val rows = childElements(child, "table-row").map { tr ->
                                childElements(tr, "table-cell").map { tc -> allText(tc).trim() }
                            }.filter { r -> r.any { it.isNotEmpty() } }
                            if (rows.isNotEmpty()) blocks += DocBlock.Table(rows)
                        }
                    }
                }
            }

            "rtf" -> {
                val rawBytes = src.readBytes()
                val head = String(rawBytes, 0, minOf(256, rawBytes.size), Charsets.US_ASCII)
                val cpg = Regex("\\\\ansicpg(\\d+)").find(head)?.groupValues?.get(1)
                val rtfCharset = when (cpg) {
                    "65001" -> Charsets.UTF_8
                    "1252" -> Charset.forName("windows-1252")
                    else -> Charset.forName("windows-1254")
                }
                val raw = String(rawBytes, rtfCharset)
                val text = decodeRtfText(raw, rtfCharset)
                text.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach {
                    blocks += DocBlock.Paragraph(listOf(DocRun(it)))
                }
            }

            "doc" -> {
                val rawBytes = src.readBytes()
                if (rawBytes.size > 5 && String(rawBytes, 0, 5, Charsets.US_ASCII) == "{\\rtf") {
                    return readDocModel(src, "rtf")
                }
                extractReadableStrings(rawBytes).forEach {
                    blocks += DocBlock.Paragraph(listOf(DocRun(it)))
                }
            }

            "eml" -> {
                val lines = src.readText(Charsets.UTF_8).replace("\r\n", "\n").lines()
                val splitIdx = lines.indexOfFirst { it.isBlank() }
                val headers = if (splitIdx > 0) lines.take(splitIdx) else emptyList()
                val bodyLines = if (splitIdx >= 0) lines.drop(splitIdx + 1) else lines
                val hdrRows = mutableListOf(listOf("Alan", "Değer"))
                headers.forEach { h ->
                    val colon = h.indexOf(':')
                    if (colon > 0) {
                        val k = h.substring(0, colon).trim()
                        if (k.lowercase(Locale.ROOT) in setOf("from", "to", "subject", "date")) {
                            hdrRows += listOf(k, h.substring(colon + 1).trim())
                        }
                    }
                }
                blocks += DocBlock.Heading(1, title)
                if (hdrRows.size > 1) blocks += DocBlock.Table(hdrRows)
                bodyLines.map { it.trim() }.filter { it.isNotEmpty() }.forEach {
                    blocks += DocBlock.Paragraph(listOf(DocRun(it)))
                }
            }

            "msg" -> {
                extractReadableStrings(src.readBytes()).forEach {
                    blocks += DocBlock.Paragraph(listOf(DocRun(it)))
                }
            }

            "html", "htm" -> {
                val stripped = src.readText(Charsets.UTF_8)
                    .replace(Regex("<(script|style)[^>]*>.*?</\\1>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), "")
                    .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
                    .replace(Regex("</(p|div|h[1-6]|li|tr)>", RegexOption.IGNORE_CASE), "\n")
                    .replace(Regex("<[^>]+>"), "")
                unescapeHtml(stripped).lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach {
                    blocks += DocBlock.Paragraph(listOf(DocRun(it)))
                }
            }

            else -> {
                // md, txt, tex
                src.readText(Charsets.UTF_8).lines().forEach { ln ->
                    val t = ln.trim()
                    if (t.isEmpty()) return@forEach
                    val m = Regex("^(#{1,3})\\s+(.*)$").find(t)
                    if (m != null && (ext == "md" || ext == "markdown")) {
                        blocks += DocBlock.Heading(m.groupValues[1].length, m.groupValues[2])
                    } else {
                        blocks += DocBlock.Paragraph(listOf(DocRun(t)))
                    }
                }
            }
        }
        return DocModel(title, blocks)
    }

    private fun decodeRtfText(raw: String, rtfCharset: Charset = Charset.forName("windows-1254")): String {
        val sb = StringBuilder()
        val hexBuf = ByteArrayOutputStream()
        var i = 0
        var skipDest = false
        val len = raw.length

        fun flushHex() {
            if (hexBuf.size() > 0) {
                if (!skipDest) sb.append(String(hexBuf.toByteArray(), rtfCharset))
                hexBuf.reset()
            }
        }

        while (i < len) {
            val ch = raw[i]
            when (ch) {
                '{' -> { flushHex(); i++; if (i + 1 < len && raw[i] == '\\' && raw[i + 1] == '*') skipDest = true }
                '}' -> { flushHex(); skipDest = false; i++ }
                '\\' -> {
                    i++
                    if (i >= len) break
                    val next = raw[i]
                    if (next == '\'' && i + 2 < len) {
                        val hex = raw.substring(i + 1, i + 3).toIntOrNull(16)
                        if (hex != null) {
                            if (!skipDest) hexBuf.write(hex)
                        }
                        i += 3
                    } else if (next == '\\' || next == '{' || next == '}') {
                        flushHex()
                        if (!skipDest) sb.append(next)
                        i++
                    } else {
                        flushHex()
                        val cmdStart = i
                        while (i < len && raw[i].isLetter()) i++
                        val cmd = raw.substring(cmdStart, i)
                        val neg = if (i < len && raw[i] == '-') { i++; true } else false
                        val numStart = i
                        while (i < len && raw[i].isDigit()) i++
                        val numStr = raw.substring(numStart, i)
                        if (i < len && raw[i] == ' ') i++
                        if (cmd in setOf("fonttbl", "colortbl", "stylesheet", "info", "generator", "pict")) {
                            skipDest = true
                            hexBuf.reset()
                        } else if (!skipDest) {
                            when (cmd) {
                                "par", "line", "row" -> sb.append('\n')
                                "tab", "cell" -> sb.append('\t')
                                "u" -> {
                                    var code = numStr.toIntOrNull() ?: 0
                                    if (neg) code = -code
                                    if (code < 0) code += 65536
                                    if (code in 1..65535) sb.append(code.toChar())
                                    if (i < len && raw[i] == '?') i++
                                }
                            }
                        }
                    }
                }
                '\r', '\n' -> { flushHex(); i++ }
                else -> {
                    flushHex()
                    if (!skipDest) sb.append(ch)
                    i++
                }
            }
        }
        flushHex()
        return sb.toString()
    }

    private fun extractReadableStrings(bytes: ByteArray): List<String> {
        val text = String(bytes, Charsets.UTF_16LE)
        return Regex("[\\p{L}\\p{N}\\s.,;:!?()\\-/]{8,}").findAll(text)
            .map { it.value.replace(Regex("\\s+"), " ").trim() }
            .filter { it.length >= 8 && it.any(Char::isLetter) }
            .distinct()
            .take(500)
            .toList()
    }

    private fun unescapeHtml(s: String): String = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&nbsp;", " ")

    // -----------------------------------------------------------------------
    // Writers: DOCX / RTF / ODT / MD / HTML / TXT / TEX
    // -----------------------------------------------------------------------
    fun writeDocx(model: DocModel, dst: File) {
        val bodyXml = StringBuilder()
        for (blk in model.blocks) {
            when (blk) {
                is DocBlock.Heading -> {
                    val sz = when (blk.level) { 1 -> 34; 2 -> 28; else -> 24 }
                    bodyXml.append("""<w:p><w:pPr><w:pStyle w:val="Heading${blk.level}"/></w:pPr><w:r><w:rPr><w:b/><w:sz w:val="$sz"/></w:rPr><w:t xml:space="preserve">${xmlEsc(blk.text)}</w:t></w:r></w:p>""")
                }
                is DocBlock.Paragraph -> {
                    bodyXml.append("<w:p>")
                    for (r in blk.runs) {
                        val b = if (r.bold) "<w:b/>" else ""
                        val it = if (r.italic) "<w:i/>" else ""
                        bodyXml.append("""<w:r><w:rPr>$b$it</w:rPr><w:t xml:space="preserve">${xmlEsc(r.text)}</w:t></w:r>""")
                    }
                    bodyXml.append("</w:p>")
                }
                is DocBlock.Table -> {
                    if (blk.rows.isNotEmpty()) {
                        bodyXml.append("""<w:tbl><w:tblPr><w:tblBorders><w:top w:val="single" w:sz="4" w:color="94A3B8"/><w:left w:val="single" w:sz="4" w:color="94A3B8"/><w:bottom w:val="single" w:sz="4" w:color="94A3B8"/><w:right w:val="single" w:sz="4" w:color="94A3B8"/><w:insideH w:val="single" w:sz="4" w:color="CBD5E1"/><w:insideV w:val="single" w:sz="4" w:color="CBD5E1"/></w:tblBorders></w:tblPr>""")
                        blk.rows.forEachIndexed { rIdx, row ->
                            bodyXml.append("<w:tr>")
                            row.forEach { cell ->
                                val bTag = if (rIdx == 0) "<w:b/>" else ""
                                bodyXml.append("""<w:tc><w:p><w:r><w:rPr>$bTag</w:rPr><w:t xml:space="preserve">${xmlEsc(cell)}</w:t></w:r></w:p></w:tc>""")
                            }
                            bodyXml.append("</w:tr>")
                        }
                        bodyXml.append("</w:tbl>")
                    }
                }
                DocBlock.PageBreak -> bodyXml.append("""<w:p><w:r><w:br w:type="page"/></w:r></w:p>""")
            }
        }
        val docXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>$bodyXml<w:sectPr/></w:body></w:document>"""
        val stylesXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
<w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:rPr><w:b/><w:sz w:val="34"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="Heading2"><w:name w:val="heading 2"/><w:rPr><w:b/><w:sz w:val="28"/></w:rPr></w:style>
<w:style w:type="paragraph" w:styleId="Heading3"><w:name w:val="heading 3"/><w:rPr><w:b/><w:sz w:val="24"/></w:rPr></w:style>
</w:styles>"""
        val ct = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
<Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
</Types>"""
        val rels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"""
        val docRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>"""

        writeAtomically(dst) { tmp ->
            ZipOutputStream(FileOutputStream(tmp)).use { zos ->
                putZipText(zos, "[Content_Types].xml", ct)
                putZipText(zos, "_rels/.rels", rels)
                putZipText(zos, "word/_rels/document.xml.rels", docRels)
                putZipText(zos, "word/document.xml", docXml)
                putZipText(zos, "word/styles.xml", stylesXml)
            }
        }
    }

    fun writeRtf(model: DocModel, dst: File) {
        val sb = StringBuilder("{\\rtf1\\ansi\\ansicpg1254\\deff0\\uc1{\\fonttbl{\\f0 Times New Roman;}}\\f0\\fs22 ")
        fun esc(s: String): String = buildString {
            for (ch in s) {
                when {
                    ch == '\\' -> append("\\\\")
                    ch == '{' -> append("\\{")
                    ch == '}' -> append("\\}")
                    ch == '\n' -> append("\\line ")
                    ch.code < 128 -> append(ch)
                    else -> {
                        val sc = if (ch.code <= 32767) ch.code else ch.code - 65536
                        append("\\u$sc?")
                    }
                }
            }
        }
        for (blk in model.blocks) {
            when (blk) {
                is DocBlock.Heading -> {
                    val fs = if (blk.level == 1) 34 else 28
                    sb.append("\\pard\\sb160\\sa80\\b\\fs$fs ${esc(blk.text)}\\b0\\fs22\\par\n")
                }
                is DocBlock.Paragraph -> {
                    sb.append("\\pard\\sa90 ")
                    for (r in blk.runs) {
                        var t = esc(r.text)
                        if (r.bold) t = "\\b $t\\b0 "
                        if (r.italic) t = "\\i $t\\i0 "
                        sb.append(t)
                    }
                    sb.append("\\par\n")
                }
                is DocBlock.Table -> {
                    for ((ri, row) in blk.rows.withIndex()) {
                        val cw = (9000 / row.size.coerceAtLeast(1)).coerceAtLeast(1000)
                        sb.append("\\trowd\\trgaph60")
                        row.indices.forEach { ci -> sb.append("\\clbrdrt\\brdrs\\clbrdrl\\brdrs\\clbrdrb\\brdrs\\clbrdrr\\brdrs\\cellx${(ci + 1) * cw}") }
                        row.forEach { cell ->
                            val c = if (ri == 0) "\\b ${esc(cell)}\\b0 " else esc(cell)
                            sb.append("\\intbl $c\\cell ")
                        }
                        sb.append("\\row\n")
                    }
                }
                DocBlock.PageBreak -> sb.append("\\page\n")
            }
        }
        sb.append("}")
        writeAtomically(dst) { tmp ->
            tmp.writeText(sb.toString(), Charsets.US_ASCII)
        }
    }

    fun writeOdt(model: DocModel, dst: File) {
        val sb = StringBuilder()
        for (blk in model.blocks) {
            when (blk) {
                is DocBlock.Heading -> sb.append("""<text:h text:outline-level="${blk.level}">${xmlEsc(blk.text)}</text:h>""")
                is DocBlock.Paragraph -> sb.append("""<text:p>${xmlEsc(blk.runs.joinToString("") { it.text })}</text:p>""")
                is DocBlock.Table -> {
                    sb.append("<table:table>")
                    blk.rows.forEach { r ->
                        sb.append("<table:table-row>")
                        r.forEach { c -> sb.append("""<table:table-cell office:value-type="string"><text:p>${xmlEsc(c)}</text:p></table:table-cell>""") }
                        sb.append("</table:table-row>")
                    }
                    sb.append("</table:table>")
                }
                DocBlock.PageBreak -> {}
            }
        }
        val content = """<?xml version="1.0" encoding="UTF-8"?>
<office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0" office:version="1.2">
<office:body><office:text>$sb</office:text></office:body></office:document-content>"""
        writeOdfZip(dst, "application/vnd.oasis.opendocument.text", content)
    }

    private inline fun writeAtomically(dst: File, block: (File) -> Unit) {
        val parent = dst.absoluteFile.parentFile?.apply { mkdirs() } ?: File(".")
        val tmp = File(parent, ".${dst.name}.${System.nanoTime()}.tmp")
        try {
            block(tmp)
            try {
                Files.move(tmp.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (t: Throwable) {
            try { if (tmp.exists()) tmp.delete() } catch (_: Exception) {}
            throw t
        }
    }

    private fun writeOdfZip(
        dst: File,
        mime: String,
        contentXml: String,
        extraEntries: List<Pair<String, ByteArray>> = emptyList(),
        extraManifestEntries: String = "",
    ) {
        val manifest = """<?xml version="1.0" encoding="UTF-8"?>
<manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0" manifest:version="1.2">
<manifest:file-entry manifest:full-path="/" manifest:media-type="$mime"/>
<manifest:file-entry manifest:full-path="content.xml" manifest:media-type="text/xml"/>$extraManifestEntries
</manifest:manifest>"""
        writeAtomically(dst) { tmp ->
            ZipOutputStream(FileOutputStream(tmp)).use { zos ->
                putZipText(zos, "mimetype", mime)
                putZipText(zos, "META-INF/manifest.xml", manifest)
                putZipText(zos, "content.xml", contentXml)
                extraEntries.forEach { (path, bytes) ->
                    zos.putNextEntry(ZipEntry(path))
                    zos.write(bytes)
                    zos.closeEntry()
                }
            }
        }
    }

    private fun putZipText(zos: ZipOutputStream, name: String, content: String) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(content.toByteArray(Charsets.UTF_8))
        zos.closeEntry()
    }

    // -----------------------------------------------------------------------
    // Readers & Writers: Spreadsheets (XLSX / XLS / ODS / CSV / JSON / XML)
    // -----------------------------------------------------------------------
    fun readWorkbook(src: File, ext: String): List<SheetModel> {
        return when (ext.lowercase(Locale.ROOT)) {
            "xlsx", "xlsm" -> {
                val entries = readZipEntries(src)
                val sharedStrings = mutableListOf<String>()
                entries["xl/sharedStrings.xml"]?.let { ssBytes ->
                    val ssRoot = parseXml(ssBytes)
                    for (si in childElements(ssRoot, "si")) {
                        sharedStrings += allText(si)
                    }
                }
                val sheetNames = mutableListOf<String>()
                entries["xl/workbook.xml"]?.let { wbBytes ->
                    val wbRoot = parseXml(wbBytes)
                    childElements(wbRoot, "sheets").firstOrNull()?.let { shWrap ->
                        for (sh in childElements(shWrap, "sheet")) {
                            sheetNames += sh.getAttribute("name").ifEmpty { "Sayfa${sheetNames.size + 1}" }
                        }
                    }
                }
                val sheetKeys = entries.keys.filter { it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml") }.sorted()
                sheetKeys.mapIndexed { idx, key ->
                    val root = parseXml(entries[key]!!)
                    val sData = childElements(root, "sheetData").firstOrNull()
                    val rows = mutableListOf<List<String>>()
                    if (sData != null) {
                        for (rowEl in childElements(sData, "row")) {
                            val cells = mutableListOf<String>()
                            for (c in childElements(rowEl, "c")) {
                                val ref = c.getAttribute("r")
                                val colIdx = if (ref.isNotEmpty()) colLettersToIndex(ref) else cells.size
                                while (cells.size < colIdx) cells += ""
                                val t = c.getAttribute("t")
                                val valText = when (t) {
                                    "s" -> {
                                        val siIdx = childElements(c, "v").firstOrNull()?.let { allText(it).toIntOrNull() }
                                        if (siIdx != null && siIdx in sharedStrings.indices) sharedStrings[siIdx] else ""
                                    }
                                    "inlineStr" -> childElements(c, "is").firstOrNull()?.let { allText(it) } ?: ""
                                    else -> childElements(c, "v").firstOrNull()?.let { allText(it) } ?: ""
                                }
                                cells += valText
                            }
                            if (cells.any { it.isNotEmpty() }) rows += cells
                        }
                    }
                    SheetModel(sheetNames.getOrElse(idx) { "Sayfa${idx + 1}" }, rows)
                }.ifEmpty { listOf(SheetModel("Sayfa1", emptyList())) }
            }

            "xls" -> {
                val wb = JxlWorkbook.getWorkbook(src)
                try {
                    wb.sheets.map { sh ->
                        val rows = (0 until sh.rows).map { r ->
                            (0 until sh.columns).map { c -> sh.getCell(c, r).contents ?: "" }
                        }.filter { r -> r.any { it.isNotEmpty() } }
                        SheetModel(sh.name.ifEmpty { "Sayfa1" }, rows)
                    }
                } finally {
                    wb.close()
                }
            }

            "ods" -> {
                val entries = readZipEntries(src)
                val xml = entries["content.xml"] ?: error("ODS content.xml bulunamadı.")
                val root = parseXml(xml)
                val spreadsheet = childElements(root, "body").firstOrNull()?.let { childElements(it, "spreadsheet").firstOrNull() }
                    ?: return listOf(SheetModel("Sayfa1", emptyList()))
                childElements(spreadsheet, "table").map { tb ->
                    val sname = tb.getAttribute("table:name").ifEmpty { "Sayfa" }
                    val rows = mutableListOf<List<String>>()
                    for (tr in childElements(tb, "table-row")) {
                        val vals = mutableListOf<String>()
                        for (tc in childElements(tr, "table-cell")) {
                            val rep = tc.getAttribute("table:number-columns-repeated").toIntOrNull() ?: 1
                            val txt = allText(tc).trim()
                            if (rep > 25 && txt.isEmpty()) continue
                            repeat(rep.coerceAtMost(25)) { vals += txt }
                        }
                        while (vals.isNotEmpty() && vals.last().isEmpty()) vals.removeAt(vals.lastIndex)
                        if (vals.isNotEmpty()) rows += vals
                    }
                    SheetModel(sname, rows)
                }.ifEmpty { listOf(SheetModel("Sayfa1", emptyList())) }
            }

            "csv", "tsv" -> {
                val delim = if (ext == "tsv") '\t' else ','
                val raw = src.readText(Charsets.UTF_8).removePrefix("\uFEFF")
                val rows = raw.lines().filter { it.isNotEmpty() }.map { parseCsvLine(it, delim) }
                listOf(SheetModel(src.nameWithoutExtension.take(31), rows))
            }

            "xml" -> parseXmlWorkbook(src, src.nameWithoutExtension.take(31).ifEmpty { "Sayfa1" })

            "json" -> parseJsonWorkbook(
                src.readText(Charsets.UTF_8).removePrefix("\uFEFF"),
                src.nameWithoutExtension.take(31).ifEmpty { "Sayfa1" },
            )

            else -> error("Desteklenmeyen tablo formatı: $ext")
        }
    }

    private fun parseXmlWorkbook(src: File, defaultSheetName: String): List<SheetModel> {
        val root = parseXml(src.readBytes())
        val sheetEls = childElements(root, "sheet")
        return if (localName(root) == "workbook" || sheetEls.isNotEmpty()) {
            sheetEls.mapIndexed { idx, sh ->
                val name = sh.getAttribute("name").ifEmpty { "Sayfa${idx + 1}" }
                SheetModel(name, xmlRecordsToRows(childElements(sh)))
            }.ifEmpty { listOf(SheetModel(defaultSheetName, emptyList())) }
        } else {
            listOf(SheetModel(defaultSheetName, xmlRecordsToRows(childElements(root))))
        }
    }

    private fun xmlRecordsToRows(recordEls: List<Element>): List<List<String>> {
        if (recordEls.isEmpty()) return emptyList()
        val headers = LinkedHashSet<String>()
        val records = recordEls.map { rec ->
            val fields = LinkedHashMap<String, String>()
            childElements(rec).forEach { el ->
                val key = localName(el)
                headers += key
                fields[key] = allText(el)
            }
            fields
        }
        if (headers.isEmpty()) return emptyList()
        val hdrList = headers.toList()
        return listOf(hdrList) + records.map { rec -> hdrList.map { rec[it] ?: "" } }
    }

    private fun parseJsonWorkbook(raw: String, defaultSheetName: String): List<SheetModel> {
        val root = JsonReader(raw).parse()
        return when (root) {
            is List<*> -> listOf(SheetModel(defaultSheetName, jsonArrayToRows(root)))
            is Map<*, *> -> {
                if (root.isNotEmpty() && root.values.all { it is List<*> }) {
                    root.entries.map { (k, v) ->
                        SheetModel(k?.toString()?.take(31).orEmpty().ifEmpty { defaultSheetName }, jsonArrayToRows(v as List<*>))
                    }
                } else {
                    listOf(SheetModel(defaultSheetName, jsonArrayToRows(listOf(root))))
                }
            }
            else -> throw IllegalArgumentException("JSON kökü dizi veya nesne olmalıdır.")
        }
    }

    private fun jsonArrayToRows(items: List<*>): List<List<String>> {
        if (items.isEmpty()) return emptyList()
        if (items.all { it is Map<*, *> }) {
            val headers = LinkedHashSet<String>()
            val maps = items.map { it as Map<*, *> }
            maps.forEach { m -> m.keys.forEach { headers += it?.toString().orEmpty() } }
            val hdrList = headers.toList()
            return listOf(hdrList) + maps.map { m -> hdrList.map { k -> jsonCellString(m[k]) } }
        }
        if (items.all { it is List<*> }) {
            return items.map { row -> (row as List<*>).map(::jsonCellString) }
        }
        return items.map { listOf(jsonCellString(it)) }
    }

    private fun jsonCellString(value: Any?): String = when (value) {
        null -> ""
        is String -> value
        else -> value.toString()
    }

    private class JsonReader(private val s: String, private val maxDepth: Int = 64) {
        private var pos = 0

        fun parse(): Any? {
            skipWs()
            if (pos >= s.length) throw IllegalArgumentException("JSON içeriği boş.")
            val value = readValue(depth = 0)
            skipWs()
            if (pos != s.length) throw IllegalArgumentException("JSON sonunda beklenmeyen karakter (konum $pos).")
            return value
        }

        private fun skipWs() {
            while (pos < s.length && (s[pos] == ' ' || s[pos] == '\t' || s[pos] == '\r' || s[pos] == '\n')) pos++
        }

        private fun readValue(depth: Int): Any? {
            if (depth > maxDepth) throw IllegalArgumentException("JSON iç içe geçme derinliği sınırını aştı ($maxDepth).")
            skipWs()
            if (pos >= s.length) throw IllegalArgumentException("Eksik JSON verisi (konum $pos).")
            return when (s[pos]) {
                '{' -> readObject(depth + 1)
                '[' -> readArray(depth + 1)
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                '-', in '0'..'9' -> readNumber()
                else -> throw IllegalArgumentException("Geçersiz JSON karakteri '${s[pos]}' (konum $pos).")
            }
        }

        private fun readLiteral(lit: String, result: Any?): Any? {
            if (!s.startsWith(lit, pos)) throw IllegalArgumentException("Geçersiz JSON sabiti (konum $pos).")
            pos += lit.length
            return result
        }

        private fun readObject(depth: Int): LinkedHashMap<String, Any?> {
            pos++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWs()
            if (pos < s.length && s[pos] == '}') {
                pos++
                return map
            }
            while (true) {
                skipWs()
                if (pos >= s.length || s[pos] != '"') throw IllegalArgumentException("JSON nesnesinde anahtar dizgesi bekleniyordu (konum $pos).")
                val key = readString()
                skipWs()
                if (pos >= s.length || s[pos] != ':') throw IllegalArgumentException("JSON nesnesinde ':' bekleniyordu (konum $pos).")
                pos++
                map[key] = readValue(depth)
                skipWs()
                if (pos >= s.length) throw IllegalArgumentException("Kapatılmamış JSON nesnesi (konum $pos).")
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> { pos++; return map }
                    else -> throw IllegalArgumentException("JSON nesnesinde ',' veya '}' bekleniyordu (konum $pos).")
                }
            }
        }

        private fun readArray(depth: Int): ArrayList<Any?> {
            pos++ // '['
            val list = ArrayList<Any?>()
            skipWs()
            if (pos < s.length && s[pos] == ']') {
                pos++
                return list
            }
            while (true) {
                list.add(readValue(depth))
                skipWs()
                if (pos >= s.length) throw IllegalArgumentException("Kapatılmamış JSON dizisi (konum $pos).")
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> { pos++; return list }
                    else -> throw IllegalArgumentException("JSON dizisinde ',' veya ']' bekleniyordu (konum $pos).")
                }
            }
        }

        private fun readString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < s.length) {
                val ch = s[pos++]
                when {
                    ch == '"' -> return sb.toString()
                    ch == '\\' -> {
                        if (pos >= s.length) throw IllegalArgumentException("Eksik JSON kaçış dizisi (konum $pos).")
                        when (val esc = s[pos++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) throw IllegalArgumentException("Eksik Unicode kaçışı (konum $pos).")
                                val hex = s.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16) ?: throw IllegalArgumentException("Geçersiz Unicode kaçışı '\\u$hex'.")
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("Geçersiz JSON kaçışı '\\$esc' (konum ${pos - 1}).")
                        }
                    }
                    ch.code < 0x20 -> throw IllegalArgumentException("JSON dizgesinde kaçışsız kontrol karakteri (konum ${pos - 1}).")
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("Kapatılmamış JSON dizgesi.")
        }

        private fun readNumber(): String {
            val start = pos
            if (s[pos] == '-') pos++
            if (pos >= s.length) throw IllegalArgumentException("Eksik JSON sayısı (konum $start).")
            if (s[pos] == '0') {
                pos++
            } else if (s[pos] in '1'..'9') {
                while (pos < s.length && s[pos] in '0'..'9') pos++
            } else {
                throw IllegalArgumentException("Geçersiz JSON sayısı (konum $start).")
            }
            if (pos < s.length && s[pos] == '.') {
                pos++
                val fracStart = pos
                while (pos < s.length && s[pos] in '0'..'9') pos++
                if (pos == fracStart) throw IllegalArgumentException("Geçersiz JSON ondalık sayısı (konum $start).")
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                val expStart = pos
                while (pos < s.length && s[pos] in '0'..'9') pos++
                if (pos == expStart) throw IllegalArgumentException("Geçersiz JSON üslü sayısı (konum $start).")
            }
            return s.substring(start, pos)
        }
    }

    private fun parseCsvLine(line: String, delim: Char): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var inQ = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' && inQ && i + 1 < line.length && line[i + 1] == '"' -> { cur.append('"'); i++ }
                ch == '"' -> inQ = !inQ
                ch == delim && !inQ -> { out += cur.toString(); cur.clear() }
                else -> cur.append(ch)
            }
            i++
        }
        out += cur.toString()
        return out
    }

    fun writeXlsx(sheets: List<SheetModel>, dst: File) {
        val safeSheets = sheets.ifEmpty { listOf(SheetModel("Sayfa1", emptyList())) }
        val wbSheetsXml = StringBuilder()
        val wbRelsXml = StringBuilder()
        val ctOverrides = StringBuilder()
        val sheetXmlList = mutableListOf<Pair<String, String>>()

        safeSheets.forEachIndexed { idx, sh ->
            val n = idx + 1
            val sName = sh.name.replace(Regex("[:\\\\/?*\\[\\]]"), "_").take(31).ifEmpty { "Sayfa$n" }
            wbSheetsXml.append("""<sheet name="${xmlEsc(sName)}" sheetId="$n" r:id="rId$n"/>""")
            wbRelsXml.append("""<Relationship Id="rId$n" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet$n.xml"/>""")
            ctOverrides.append("""<Override PartName="/xl/worksheets/sheet$n.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""")

            val sd = StringBuilder()
            sh.rows.forEachIndexed { rIdx, row ->
                val rNum = rIdx + 1
                sd.append("""<row r="$rNum">""")
                row.forEachIndexed { cIdx, rawVal ->
                    val ref = "${colIndexToLetters(cIdx)}$rNum"
                    val numVal = rawVal.toDoubleOrNull()
                    val styleAttr = if (rIdx == 0) """ s="1"""" else ""
                    if (numVal != null && rawVal.trim().matches(Regex("-?\\d+(\\.\\d+)?"))) {
                        sd.append("""<c r="$ref"$styleAttr><v>${rawVal.trim()}</v></c>""")
                    } else {
                        sd.append("""<c r="$ref" t="inlineStr"$styleAttr><is><t xml:space="preserve">${xmlEsc(rawVal)}</t></is></c>""")
                    }
                }
                sd.append("</row>")
            }
            val shXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>$sd</sheetData></worksheet>"""
            sheetXmlList += "xl/worksheets/sheet$n.xml" to shXml
        }

        val wbXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>$wbSheetsXml</sheets></workbook>"""
        val stylesIdx = safeSheets.size + 1
        wbRelsXml.append("""<Relationship Id="rId$stylesIdx" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""")
        val wbRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">$wbRelsXml</Relationships>"""
        val stylesXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
<fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><color rgb="FF1E1B4B"/><name val="Calibri"/></font></fonts>
<fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FFEEF2FF"/></patternFill></fill></fills>
<borders count="1"><border/></borders>
<cellXfs count="2"><xf fontId="0" fillId="0" borderId="0"/><xf fontId="1" fillId="2" borderId="0" applyFont="1" applyFill="1"/></cellXfs>
</styleSheet>"""
        val ct = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
<Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
$ctOverrides
</Types>"""
        val rootRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>"""

        ZipOutputStream(FileOutputStream(dst)).use { zos ->
            putZipText(zos, "[Content_Types].xml", ct)
            putZipText(zos, "_rels/.rels", rootRels)
            putZipText(zos, "xl/workbook.xml", wbXml)
            putZipText(zos, "xl/_rels/workbook.xml.rels", wbRels)
            putZipText(zos, "xl/styles.xml", stylesXml)
            sheetXmlList.forEach { (p, x) -> putZipText(zos, p, x) }
        }
    }

    fun writeXls(sheets: List<SheetModel>, dst: File) {
        val wb = JxlWorkbook.createWorkbook(dst)
        try {
            val safe = sheets.ifEmpty { listOf(SheetModel("Sayfa1", emptyList())) }
            safe.forEachIndexed { idx, sh ->
                val ws = wb.createSheet(sh.name.take(31).ifEmpty { "Sayfa${idx + 1}" }, idx)
                sh.rows.forEachIndexed { r, row ->
                    row.forEachIndexed { c, v ->
                        val num = v.trim().toDoubleOrNull()
                        if (num != null && v.trim().matches(Regex("-?\\d+(\\.\\d+)?"))) {
                            ws.addCell(JxlNumber(c, r, num))
                        } else {
                            ws.addCell(JxlLabel(c, r, v))
                        }
                    }
                }
            }
            wb.write()
        } finally {
            wb.close()
        }
    }

    fun writeOds(sheets: List<SheetModel>, dst: File) {
        val sb = StringBuilder()
        sheets.ifEmpty { listOf(SheetModel("Sayfa1", emptyList())) }.forEach { sh ->
            sb.append("""<table:table table:name="${xmlEsc(sh.name.take(31))}">""")
            sh.rows.forEach { row ->
                sb.append("<table:table-row>")
                row.forEach { v ->
                    val num = v.trim().toDoubleOrNull()
                    if (num != null && v.trim().matches(Regex("-?\\d+(\\.\\d+)?"))) {
                        sb.append("""<table:table-cell office:value-type="float" office:value="${v.trim()}"><text:p>${xmlEsc(v.trim())}</text:p></table:table-cell>""")
                    } else {
                        sb.append("""<table:table-cell office:value-type="string"><text:p>${xmlEsc(v)}</text:p></table:table-cell>""")
                    }
                }
                sb.append("</table:table-row>")
            }
            sb.append("</table:table>")
        }
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
<office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0" office:version="1.2">
<office:body><office:spreadsheet>$sb</office:spreadsheet></office:body></office:document-content>"""
        writeOdfZip(dst, "application/vnd.oasis.opendocument.spreadsheet", xml)
    }

    private fun writeDelimited(sheets: List<SheetModel>, dst: File, delim: String, ext: String): File {
        fun csvEncode(rows: List<List<String>>): String = buildString {
            append('\uFEFF')
            for (r in rows) {
                append(r.joinToString(delim) { cell ->
                    if (cell.contains(delim) || cell.contains('"') || cell.contains('\n')) {
                        "\"${cell.replace("\"", "\"\"")}\""
                    } else cell
                })
                append("\r\n")
            }
        }
        val nonEmpty = sheets.filter { it.rows.isNotEmpty() }.ifEmpty { sheets.take(1) }
        if (nonEmpty.size <= 1) {
            dst.writeText(csvEncode(nonEmpty.firstOrNull()?.rows ?: emptyList()), Charsets.UTF_8)
            return dst
        }
        val zipDst = File(dst.parentFile, "${dst.nameWithoutExtension}.zip")
        ZipOutputStream(FileOutputStream(zipDst)).use { zos ->
            nonEmpty.forEachIndexed { idx, sh ->
                putZipText(zos, "${sh.name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifEmpty { "Sayfa${idx + 1}" }}.$ext", csvEncode(sh.rows))
            }
        }
        return zipDst
    }

    // -----------------------------------------------------------------------
    // Readers & Writers: Presentations (PPTX / ODP / PPT)
    // -----------------------------------------------------------------------
    fun readDeck(src: File, ext: String): DeckModel {
        val title = src.nameWithoutExtension
        return when (ext.lowercase(Locale.ROOT)) {
            "pptx", "ppsx" -> {
                val entries = readZipEntries(src)
                val slideKeys = entries.keys.filter { it.startsWith("ppt/slides/slide") && it.endsWith(".xml") }
                    .sortedBy { Regex("slide(\\d+)\\.xml").find(it)?.groupValues?.get(1)?.toIntOrNull() ?: 0 }
                val slides = slideKeys.mapIndexed { idx, key ->
                    val root = parseXml(entries[key]!!)
                    val tables = mutableListOf<List<List<String>>>()
                    var phTitle: String? = null
                    var largestText: String? = null
                    var largestSz = -1
                    val texts = mutableListOf<String>()

                    fun maxFontSizeOf(el: Element): Int {
                        var best = -1
                        fun scan(n: Node) {
                            if (n is Element) {
                                val ln = localName(n)
                                if (ln == "rPr" || ln == "defRPr") {
                                    val sz = n.getAttribute("sz").toIntOrNull() ?: -1
                                    if (sz > best) best = sz
                                }
                            }
                            var c = n.firstChild
                            while (c != null) { scan(c); c = c.nextSibling }
                        }
                        scan(el)
                        return best
                    }

                    fun findPhType(sp: Element): String? {
                        var found: String? = null
                        fun scan(n: Node) {
                            if (found != null) return
                            if (n is Element && localName(n) == "ph") {
                                found = n.getAttribute("type").ifEmpty { "body" }
                                return
                            }
                            var c = n.firstChild
                            while (c != null) { scan(c); c = c.nextSibling }
                        }
                        scan(sp)
                        return found
                    }

                    fun walkTbl(tbl: Element) {
                        val rows = childElements(tbl, "tr").map { tr ->
                            childElements(tr, "tc").map { tc ->
                                val cellParas = mutableListOf<String>()
                                fun collectP(n: Node) {
                                    if (n is Element && localName(n) == "p") {
                                        val t = allText(n).trim()
                                        if (t.isNotEmpty()) cellParas += t
                                        return
                                    }
                                    var c = n.firstChild
                                    while (c != null) { collectP(c); c = c.nextSibling }
                                }
                                collectP(tc)
                                cellParas.joinToString(" ")
                            }
                        }.filter { r -> r.any { it.isNotEmpty() } }
                        if (rows.isNotEmpty()) tables += rows
                    }

                    fun walkShapes(node: Node) {
                        if (node is Element) {
                            val ln = localName(node)
                            if (ln == "tbl") {
                                walkTbl(node)
                                return
                            }
                            if (ln == "sp") {
                                val spParas = mutableListOf<String>()
                                fun collectP(n: Node) {
                                    if (n is Element && localName(n) == "p") {
                                        val t = allText(n).trim()
                                        if (t.isNotEmpty()) spParas += t
                                        return
                                    }
                                    var c = n.firstChild
                                    while (c != null) { collectP(c); c = c.nextSibling }
                                }
                                collectP(node)
                                if (spParas.isNotEmpty()) {
                                    val joined = spParas.joinToString(" ")
                                    val ph = findPhType(node)
                                    val sz = maxFontSizeOf(node)
                                    if (phTitle == null && (ph == "title" || ph == "ctrTitle")) {
                                        phTitle = joined
                                    } else if (sz > largestSz && joined.length <= 160) {
                                        largestSz = sz
                                        largestText = joined
                                    }
                                    texts += spParas
                                }
                                return
                            }
                            if (ln == "p") {
                                val t = allText(node).trim()
                                if (t.isNotEmpty()) texts += t
                                return
                            }
                        }
                        var c = node.firstChild
                        while (c != null) { walkShapes(c); c = c.nextSibling }
                    }
                    walkShapes(root)
                    var slideImg: ByteArray? = null
                    entries["ppt/slides/_rels/${key.substringAfterLast('/')}.rels"]?.let { relBytes ->
                        val relRoot = parseXml(relBytes)
                        val imgTarget = childElements(relRoot, "Relationship")
                            .firstOrNull { it.getAttribute("Type").endsWith("/image") }
                            ?.getAttribute("Target")
                        if (!imgTarget.isNullOrBlank()) {
                            slideImg = entries["ppt/media/" + imgTarget.substringAfterLast('/')]
                        }
                    }
                    val titleText = phTitle ?: largestText ?: texts.firstOrNull() ?: "Slayt ${idx + 1}"
                    val bullets = texts.filterNot { it == titleText }.filter { it.isNotBlank() }
                    SlideModel(titleText, bullets, tables = tables, imagePngBytes = slideImg)
                }
                DeckModel(title, slides.ifEmpty { listOf(SlideModel(title, emptyList())) })
            }

            "odp" -> {
                val entries = readZipEntries(src)
                val xml = entries["content.xml"] ?: error("ODP content.xml bulunamadı.")
                val root = parseXml(xml)
                val pres = childElements(root, "body").firstOrNull()?.let { childElements(it, "presentation").firstOrNull() }
                    ?: return DeckModel(title, listOf(SlideModel(title, emptyList())))
                val slides = childElements(pres, "page").mapIndexed { idx, pg ->
                    val texts = mutableListOf<String>()
                    val tables = mutableListOf<List<List<String>>>()
                    var slideImg: ByteArray? = null
                    fun walk(n: Node) {
                        if (n is Element) {
                            when (localName(n)) {
                                "table" -> {
                                    val rows = childElements(n, "table-row").map { tr ->
                                        childElements(tr, "table-cell").map { tc -> allText(tc).trim() }
                                    }.filter { r -> r.any { it.isNotEmpty() } }
                                    if (rows.isNotEmpty()) tables += rows
                                    return
                                }
                                "image" -> {
                                    val href = n.getAttributeNS("http://www.w3.org/1999/xlink", "href")
                                        .ifEmpty { n.getAttribute("xlink:href") }
                                    if (slideImg == null && href.isNotEmpty()) slideImg = entries[href]
                                    return
                                }
                                "p" -> {
                                    val t = allText(n).trim()
                                    if (t.isNotEmpty()) texts += t
                                    return
                                }
                            }
                        }
                        var c = n.firstChild
                        while (c != null) { walk(c); c = c.nextSibling }
                    }
                    walk(pg)
                    SlideModel(texts.firstOrNull() ?: "Slayt ${idx + 1}", texts.drop(1), tables = tables, imagePngBytes = slideImg)
                }
                DeckModel(title, slides.ifEmpty { listOf(SlideModel(title, emptyList())) })
            }

            else -> {
                val lines = extractReadableStrings(src.readBytes())
                val slides = lines.chunked(8).ifEmpty { listOf(listOf(title)) }.map {
                    SlideModel(it.first(), it.drop(1))
                }
                DeckModel(title, slides)
            }
        }
    }

    private fun expandSlidesForWrite(slides: List<SlideModel>): List<SlideModel> {
        val out = mutableListOf<SlideModel>()
        for (sl in slides) {
            val chunks = mutableListOf<List<List<String>>>()
            for (tbl in sl.tables) {
                if (tbl.isEmpty()) continue
                if (tbl.size <= 15) {
                    chunks += tbl
                } else {
                    val hdr = tbl.first()
                    chunks += tbl.take(15)
                    tbl.drop(15).chunked(14).forEach { part ->
                        chunks += listOf(hdr) + part
                    }
                }
            }
            if (chunks.isEmpty()) {
                out += sl.copy(tables = emptyList())
            } else {
                out += sl.copy(tables = listOf(chunks.first()))
                chunks.drop(1).forEach { extra ->
                    out += SlideModel("${sl.title} (devam)", emptyList(), tables = listOf(extra))
                }
            }
        }
        return out
    }

    fun writePptx(deck: DeckModel, dst: File) {
        val slides = expandSlidesForWrite(deck.slides.ifEmpty { listOf(SlideModel(deck.title, emptyList())) })
        val sldIds = StringBuilder()
        val presRels = StringBuilder()
        val ctOverrides = StringBuilder()
        val mediaFiles = mutableListOf<Pair<String, ByteArray>>()
        val slideXmls = mutableListOf<Triple<String, String, String>>()

        slides.forEachIndexed { idx, sl ->
            val n = idx + 1
            sldIds.append("""<p:sldId id="${255 + n}" r:id="rId$n"/>""")
            presRels.append("""<Relationship Id="rId$n" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide$n.xml"/>""")
            ctOverrides.append("""<Override PartName="/ppt/slides/slide$n.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>""")

            val spXml = StringBuilder()
            val sldRelSb = StringBuilder()
            val hasImg = sl.imagePngBytes != null
            val hasTbl = sl.tables.isNotEmpty()
            if (hasImg && sl.bullets.isEmpty() && !hasTbl) {
                val mName = "image$n.png"
                mediaFiles += "ppt/media/$mName" to sl.imagePngBytes!!
                sldRelSb.append("""<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/$mName"/>""")
                spXml.append("""<p:pic><p:nvPicPr><p:cNvPr id="2" name="Image $n"/><p:cNvPicPr/><p:nvPr/></p:nvPicPr><p:blipFill><a:blip r:embed="rId1"/><a:stretch><a:fillRect/></a:stretch></p:blipFill><p:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="12192000" cy="6858000"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr></p:pic>""")
            } else {
                var nextId = 2
                spXml.append("""<p:sp><p:nvSpPr><p:cNvPr id="${nextId++}" name="Title"/><p:cNvSpPr/><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr><p:spPr><a:xfrm><a:off x="548640" y="365760"/><a:ext cx="11094720" cy="731520"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr><p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:rPr sz="2800" b="1"/><a:t>${xmlEsc(sl.title)}</a:t></a:r></a:p></p:txBody></p:sp>""")
                val topAreaH = if (hasTbl) 2194560 else 4800000
                if (sl.bullets.isNotEmpty()) {
                    val bodyW = if (hasImg) 5486400 else 10911840
                    val ps = sl.bullets.joinToString("") { """<a:p><a:r><a:rPr sz="1800"/><a:t>• ${xmlEsc(it)}</a:t></a:r></a:p>""" }
                    spXml.append("""<p:sp><p:nvSpPr><p:cNvPr id="${nextId++}" name="Body"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr><p:spPr><a:xfrm><a:off x="640080" y="1280160"/><a:ext cx="$bodyW" cy="$topAreaH"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr><p:txBody><a:bodyPr wrap="square"/><a:lstStyle/>$ps</p:txBody></p:sp>""")
                }
                if (hasImg) {
                    val mName = "image$n.png"
                    mediaFiles += "ppt/media/$mName" to sl.imagePngBytes!!
                    sldRelSb.append("""<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="../media/$mName"/>""")
                    val imgX = if (sl.bullets.isNotEmpty()) 6309360 else 640080
                    val imgW = if (sl.bullets.isNotEmpty()) 5242560 else 10911840
                    spXml.append("""<p:pic><p:nvPicPr><p:cNvPr id="${nextId++}" name="Image $n"/><p:cNvPicPr/><p:nvPr/></p:nvPicPr><p:blipFill><a:blip r:embed="rId1"/><a:stretch><a:fillRect/></a:stretch></p:blipFill><p:spPr><a:xfrm><a:off x="$imgX" y="1280160"/><a:ext cx="$imgW" cy="$topAreaH"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr></p:pic>""")
                }
                sl.tables.forEachIndexed { tIdx, tbl ->
                    if (tbl.isEmpty()) return@forEachIndexed
                    val cols = tbl.maxOf { it.size }.coerceAtLeast(1)
                    val colW = 10911840 / cols
                    val tblY = if (sl.bullets.isNotEmpty() || hasImg) 3657600 else 1280160
                    val rowH = ((6583680 - tblY) / tbl.size.coerceAtLeast(1)).coerceIn(228600, 457200)
                    val tblH = rowH * tbl.size
                    val gridCols = "<a:gridCol w=\"$colW\"/>".repeat(cols)
                    val rowsXml = tbl.mapIndexed { rIdx, row ->
                        val bAttr = if (rIdx == 0) """ b="1"""" else ""
                        val cellsXml = (0 until cols).joinToString("") { cIdx ->
                            """<a:tc><a:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:rPr sz="1400"$bAttr/><a:t>${xmlEsc(row.getOrElse(cIdx) { "" })}</a:t></a:r></a:p></a:txBody><a:tcPr/></a:tc>"""
                        }
                        """<a:tr h="$rowH">$cellsXml</a:tr>"""
                    }.joinToString("")
                    spXml.append("""<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id="${nextId++}" name="Table ${tIdx + 1}"/><p:cNvGraphicFramePr/><p:nvPr/></p:nvGraphicFramePr><p:xfrm><a:off x="640080" y="$tblY"/><a:ext cx="10911840" cy="$tblH"/></p:xfrm><a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/table"><a:tbl><a:tblPr firstRow="1" bandRow="1"/><a:tblGrid>$gridCols</a:tblGrid>$rowsXml</a:tbl></a:graphicData></a:graphic></p:graphicFrame>""")
                }
            }
            val sXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
<p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>$spXml</p:spTree></p:cSld></p:sld>"""
            val srXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">$sldRelSb</Relationships>"""
            slideXmls += Triple("ppt/slides/slide$n.xml", sXml, srXml)
        }

        val presXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:presentation xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
<p:sldIdLst>$sldIds</p:sldIdLst><p:sldSz cx="12192000" cy="6858000"/><p:notesSz cx="6858000" cy="9144000"/></p:presentation>"""
        val pRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">$presRels</Relationships>"""
        val rootRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/>
</Relationships>"""
        val ct = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Default Extension="png" ContentType="image/png"/>
<Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>
$ctOverrides
</Types>"""

        writeAtomically(dst) { tmp ->
            ZipOutputStream(FileOutputStream(tmp)).use { zos ->
                putZipText(zos, "[Content_Types].xml", ct)
                putZipText(zos, "_rels/.rels", rootRels)
                putZipText(zos, "ppt/presentation.xml", presXml)
                putZipText(zos, "ppt/_rels/presentation.xml.rels", pRels)
                slideXmls.forEachIndexed { idx, (path, xml, relXml) ->
                    putZipText(zos, path, xml)
                    putZipText(zos, "ppt/slides/_rels/slide${idx + 1}.xml.rels", relXml)
                }
                mediaFiles.forEach { (mPath, bytes) ->
                    zos.putNextEntry(ZipEntry(mPath))
                    zos.write(bytes)
                    zos.closeEntry()
                }
            }
        }
    }

    fun writeOdp(deck: DeckModel, dst: File) {
        val slides = expandSlidesForWrite(deck.slides.ifEmpty { listOf(SlideModel(deck.title, emptyList())) })
        val pages = StringBuilder()
        val extraEntries = mutableListOf<Pair<String, ByteArray>>()
        val extraManifest = StringBuilder()
        slides.forEachIndexed { idx, sl ->
            val n = idx + 1
            val hasImg = sl.imagePngBytes != null
            pages.append("""<draw:page draw:name="Slayt$n"><draw:frame svg:x="1.5cm" svg:y="1cm" svg:width="26cm" svg:height="2.5cm"><draw:text-box><text:p>${xmlEsc(sl.title)}</text:p></draw:text-box></draw:frame>""")
            if (sl.bullets.isNotEmpty()) {
                val bw = if (hasImg) "12.5cm" else "26cm"
                val bullets = sl.bullets.joinToString("") { """<text:p>• ${xmlEsc(it)}</text:p>""" }
                pages.append("""<draw:frame svg:x="1.5cm" svg:y="4cm" svg:width="$bw" svg:height="6.5cm"><draw:text-box>$bullets</draw:text-box></draw:frame>""")
            }
            if (hasImg) {
                val imgPath = "Pictures/image$n.png"
                extraEntries += imgPath to sl.imagePngBytes!!
                extraManifest.append("""<manifest:file-entry manifest:full-path="$imgPath" manifest:media-type="image/png"/>""")
                val ix = if (sl.bullets.isNotEmpty()) "15cm" else "1.5cm"
                val iw = if (sl.bullets.isNotEmpty()) "12.5cm" else "26cm"
                pages.append("""<draw:frame svg:x="$ix" svg:y="4cm" svg:width="$iw" svg:height="6.5cm"><draw:image xlink:href="$imgPath" xlink:type="simple" xlink:show="embed" xlink:actuate="onLoad"/></draw:frame>""")
            }
            sl.tables.forEachIndexed { tIdx, tbl ->
                if (tbl.isEmpty()) return@forEachIndexed
                val cols = tbl.maxOf { it.size }.coerceAtLeast(1)
                val ty = if (sl.bullets.isNotEmpty() || hasImg) "11cm" else "4cm"
                val rowsXml = tbl.joinToString("") { row ->
                    val cells = (0 until cols).joinToString("") { cIdx ->
                        """<table:table-cell office:value-type="string"><text:p>${xmlEsc(row.getOrElse(cIdx) { "" })}</text:p></table:table-cell>"""
                    }
                    "<table:table-row>$cells</table:table-row>"
                }
                pages.append("""<draw:frame svg:x="1.5cm" svg:y="$ty" svg:width="26cm" svg:height="7cm"><table:table table:name="Tablo${n}_${tIdx + 1}"><table:table-column table:number-columns-repeated="$cols"/>$rowsXml</table:table></draw:frame>""")
            }
            pages.append("</draw:page>")
        }
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
<office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0" xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0" xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0" xmlns:xlink="http://www.w3.org/1999/xlink" office:version="1.2">
<office:body><office:presentation>$pages</office:presentation></office:body></office:document-content>"""
        writeOdfZip(dst, "application/vnd.oasis.opendocument.presentation", xml, extraEntries, extraManifest.toString())
    }

    // -----------------------------------------------------------------------
    // PDF Readers & Writers (Turkish Unicode via PDType0Font DejaVu TTF)
    // -----------------------------------------------------------------------
    fun pdfToDoc(pdfFile: File): DocModel {
        PDDocument.load(pdfFile).use { doc ->
            val txt = PDFTextStripper().getText(doc).replace("\u00A0", " ")
            val blocks = txt.lines().map { it.trim() }.filter { it.isNotEmpty() }.map {
                DocBlock.Paragraph(listOf(DocRun(it)))
            }
            return DocModel(pdfFile.nameWithoutExtension, blocks)
        }
    }

    fun pdfToSheets(pdfFile: File): List<SheetModel> {
        val sheets = mutableListOf<SheetModel>()
        PDDocument.load(pdfFile).use { doc ->
            for (p in 1..doc.numberOfPages) {
                val items = mutableListOf<Triple<Float, Float, String>>()
                val stripper = object : PDFTextStripper() {
                    override fun writeString(text: String, textPositions: MutableList<TextPosition>) {
                        if (text.isBlank() || textPositions.isEmpty()) return
                        val y = textPositions.first().yDirAdj
                        val x = textPositions.first().xDirAdj
                        items += Triple(y, x, text.replace("\u00A0", " ").trim())
                    }
                }
                stripper.startPage = p
                stripper.endPage = p
                stripper.getText(doc)
                if (items.isNotEmpty()) {
                    val sorted = items.sortedWith(compareBy({ (it.first / 4f).toInt() }, { it.second }))
                    val grouped = mutableListOf<Pair<Float, MutableList<Pair<Float, String>>>>()
                    for ((y, x, t) in sorted) {
                        val last = grouped.lastOrNull()
                        if (last != null && kotlin.math.abs(y - last.first) <= 4.5f) {
                            last.second += x to t
                        } else {
                            grouped += y to mutableListOf(x to t)
                        }
                    }
                    val rows = grouped.map { (_, cols) ->
                        cols.sortedBy { it.first }.map { it.second }
                    }
                    sheets += SheetModel("Sayfa$p", rows)
                }
            }
        }
        return sheets.ifEmpty { listOf(SheetModel("Sayfa1", emptyList())) }
    }

    fun writeDocToPdf(
        model: DocModel,
        dst: File,
        landscape: Boolean = false,
        fontProvider: (family: String, bold: Boolean) -> InputStream?,
    ) {
        val doc = PDDocument()
        try {
            val regularFont = fontProvider("serif", false)?.use { PDType0Font.load(doc, it) }
                ?: error("Türkçe PDF fontu yüklenemedi.")
            val boldFont = fontProvider("serif", true)?.use { PDType0Font.load(doc, it) } ?: regularFont

            val rect = if (landscape) PDRectangle(PDRectangle.A4.height, PDRectangle.A4.width) else PDRectangle.A4
            val margin = 42f
            val contentW = rect.width - margin * 2
            var page = PDPage(rect).also { doc.addPage(it) }
            var cs = PDPageContentStream(doc, page)
            var y = rect.height - margin

            fun newPage() {
                cs.close()
                page = PDPage(rect).also { doc.addPage(it) }
                cs = PDPageContentStream(doc, page)
                y = rect.height - margin
            }

            fun drawWrapped(text: String, font: PDType0Font, size: Float, x: Float, maxW: Float, lineH: Float) {
                val safe = sanitizeForFont(text, font)
                val words = safe.split(Regex("\\s+")).filter { it.isNotEmpty() }
                if (words.isEmpty()) return
                var line = StringBuilder()
                for (w in words) {
                    val trial = if (line.isEmpty()) w else "$line $w"
                    val width = font.getStringWidth(trial) / 1000f * size
                    if (width > maxW && line.isNotEmpty()) {
                        if (y < margin + lineH) newPage()
                        cs.beginText(); cs.setFont(font, size); cs.newLineAtOffset(x, y); cs.showText(line.toString()); cs.endText()
                        y -= lineH
                        line = StringBuilder(w)
                    } else {
                        line = StringBuilder(trial)
                    }
                }
                if (line.isNotEmpty()) {
                    if (y < margin + lineH) newPage()
                    cs.beginText(); cs.setFont(font, size); cs.newLineAtOffset(x, y); cs.showText(line.toString()); cs.endText()
                    y -= lineH
                }
            }

            for (blk in model.blocks) {
                when (blk) {
                    is DocBlock.Heading -> {
                        val sz = when (blk.level) { 1 -> 16f; 2 -> 13f; else -> 11.5f }
                        y -= 6f
                        drawWrapped(blk.text, boldFont, sz, margin, contentW, sz * 1.38f)
                        y -= 4f
                    }
                    is DocBlock.Paragraph -> {
                        val txt = blk.runs.joinToString("") { it.text }
                        val hasBold = blk.runs.size == 1 && blk.runs[0].bold
                        drawWrapped(txt, if (hasBold) boldFont else regularFont, 10.5f, margin, contentW, 15f)
                        y -= 4f
                    }
                    is DocBlock.Table -> {
                        if (blk.rows.isNotEmpty()) {
                            val cols = blk.rows.maxOf { it.size }.coerceAtLeast(1)
                            val colW = contentW / cols
                            val rowH = 18f
                            blk.rows.forEachIndexed { rIdx, row ->
                                if (y < margin + rowH) newPage()
                                val topY = y
                                cs.setStrokingColor(0.6f, 0.65f, 0.72f)
                                cs.setLineWidth(0.5f)
                                cs.addRect(margin, topY - rowH, contentW, rowH)
                                cs.stroke()
                                val f = if (rIdx == 0) boldFont else regularFont
                                row.forEachIndexed { cIdx, cell ->
                                    val cellSafe = sanitizeForFont(cell, f).take(32)
                                    cs.beginText()
                                    cs.setFont(f, 8.5f)
                                    cs.newLineAtOffset(margin + cIdx * colW + 4f, topY - rowH + 5.5f)
                                    cs.showText(cellSafe)
                                    cs.endText()
                                }
                                y -= rowH
                            }
                            y -= 8f
                        }
                    }
                    DocBlock.PageBreak -> newPage()
                }
            }
            cs.close()
            doc.save(dst)
        } finally {
            doc.close()
        }
    }

    fun writeDeckToPdf(
        deck: DeckModel,
        dst: File,
        fontProvider: (family: String, bold: Boolean) -> InputStream?,
    ) {
        val doc = PDDocument()
        try {
            val regular = fontProvider("sans", false)?.use { PDType0Font.load(doc, it) } ?: error("Font yüklenemedi")
            val bold = fontProvider("sans", true)?.use { PDType0Font.load(doc, it) } ?: regular
            val pageSize = PDRectangle(960f, 540f) // 16:9

            fun wrapLines(text: String, font: PDType0Font, size: Float, maxW: Float): List<String> {
                val safe = sanitizeForFont(text, font)
                val words = safe.split(Regex("\\s+")).filter { it.isNotEmpty() }
                if (words.isEmpty()) return emptyList()
                val out = mutableListOf<String>()
                var cur = StringBuilder()
                for (w in words) {
                    val trial = if (cur.isEmpty()) w else "$cur $w"
                    val width = font.getStringWidth(trial) / 1000f * size
                    if (width > maxW && cur.isNotEmpty()) {
                        out += cur.toString()
                        cur = StringBuilder(w)
                    } else {
                        cur = StringBuilder(trial)
                    }
                }
                if (cur.isNotEmpty()) out += cur.toString()
                return out
            }

            for (sl in deck.slides.ifEmpty { listOf(SlideModel(deck.title, emptyList())) }) {
                var page = PDPage(pageSize).also { doc.addPage(it) }
                var cs = PDPageContentStream(doc, page)
                var y = pageSize.height - 110f

                fun drawHeader(cont: Boolean) {
                    cs.setNonStrokingColor(0.95f, 0.96f, 1.0f)
                    cs.addRect(0f, pageSize.height - 80f, pageSize.width, 80f)
                    cs.fill()
                    val titleStr = if (cont) "${sl.title} (devam)" else sl.title
                    val tLines = wrapLines(titleStr, bold, 20f, pageSize.width - 84f).take(2)
                    cs.setNonStrokingColor(0.11f, 0.1f, 0.29f)
                    var ty = pageSize.height - (if (tLines.size > 1) 34f else 48f)
                    for (tl in tLines) {
                        cs.beginText(); cs.setFont(bold, 20f); cs.newLineAtOffset(42f, ty)
                        cs.showText(tl); cs.endText()
                        ty -= 24f
                    }
                    y = pageSize.height - 110f
                }

                fun newContPage() {
                    cs.close()
                    page = PDPage(pageSize).also { doc.addPage(it) }
                    cs = PDPageContentStream(doc, page)
                    drawHeader(cont = true)
                }

                drawHeader(cont = false)

                if (sl.imagePngBytes != null) {
                    try {
                        val img = com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject.createFromByteArray(doc, sl.imagePngBytes, "slide.png")
                        val maxW = pageSize.width - 84f
                        val maxH = y - 36f
                        val scale = minOf(maxW / img.width.coerceAtLeast(1), maxH / img.height.coerceAtLeast(1))
                        val dw = img.width * scale
                        val dh = img.height * scale
                        cs.drawImage(img, (pageSize.width - dw) / 2f, 36f + (maxH - dh) / 2f, dw, dh)
                        y = 36f
                    } catch (_: Throwable) {}
                }

                cs.setNonStrokingColor(0.1f, 0.1f, 0.1f)
                for (b in sl.bullets) {
                    val lines = wrapLines("• $b", regular, 13.5f, pageSize.width - 96f)
                    for (ln in lines) {
                        if (y < 36f) newContPage()
                        cs.setNonStrokingColor(0.1f, 0.1f, 0.1f)
                        cs.beginText(); cs.setFont(regular, 13.5f); cs.newLineAtOffset(48f, y)
                        cs.showText(ln); cs.endText()
                        y -= 19f
                    }
                    y -= 4f
                }

                for (tbl in sl.tables) {
                    if (tbl.isEmpty()) continue
                    y -= 6f
                    val cols = tbl.maxOf { it.size }.coerceAtLeast(1)
                    val tableW = pageSize.width - 96f
                    val colW = tableW / cols
                    val cellSize = 10f
                    tbl.forEachIndexed { rIdx, row ->
                        val cellFont = if (rIdx == 0) bold else regular
                        val wrappedCells = (0 until cols).map { cIdx ->
                            wrapLines(row.getOrNull(cIdx).orEmpty(), cellFont, cellSize, colW - 10f).ifEmpty { listOf("") }
                        }
                        val maxLines = wrappedCells.maxOf { it.size }
                        val rowH = maxOf(22f, maxLines * 13.5f + 8f)
                        if (y - rowH < 36f) newContPage()
                        val topY = y
                        if (rIdx == 0) {
                            cs.setNonStrokingColor(0.09f, 0.27f, 0.34f)
                            cs.addRect(48f, topY - rowH, tableW, rowH)
                            cs.fill()
                        } else if (rIdx % 2 == 1) {
                            cs.setNonStrokingColor(0.95f, 0.97f, 0.97f)
                            cs.addRect(48f, topY - rowH, tableW, rowH)
                            cs.fill()
                        }
                        cs.setStrokingColor(0.72f, 0.80f, 0.82f)
                        cs.setLineWidth(0.6f)
                        for (cIdx in 0 until cols) {
                            val cx = 48f + cIdx * colW
                            cs.addRect(cx, topY - rowH, colW, rowH)
                            cs.stroke()
                            if (rIdx == 0) cs.setNonStrokingColor(1f, 1f, 1f) else cs.setNonStrokingColor(0.1f, 0.1f, 0.15f)
                            var cy = topY - 14f
                            for (cl in wrappedCells[cIdx]) {
                                cs.beginText(); cs.setFont(cellFont, cellSize); cs.newLineAtOffset(cx + 5f, cy)
                                cs.showText(cl); cs.endText()
                                cy -= 13.5f
                            }
                        }
                        y -= rowH
                    }
                    y -= 10f
                }

                cs.close()
            }
            doc.save(dst)
        } finally {
            doc.close()
        }
    }

    fun sanitizeForFont(text: String, font: PDType0Font): String = buildString {
        for (ch in text) {
            if (ch == '\t' || ch == ' ') append(' ')
            else if (ch.code < 32) continue
            else {
                try {
                    font.encode(ch.toString())
                    append(ch)
                } catch (_: Exception) {
                    append('?')
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Cross-Model & Text Converters
    // -----------------------------------------------------------------------
    private fun docToSheets(model: DocModel): List<SheetModel> {
        val tables = model.blocks.filterIsInstance<DocBlock.Table>()
        if (tables.isNotEmpty()) {
            return tables.mapIndexed { i, t -> SheetModel("Tablo_${i + 1}", t.rows) }
        }
        val rows = mutableListOf(listOf("İçerik"))
        model.blocks.forEach {
            when (it) {
                is DocBlock.Heading -> rows += listOf(it.text)
                is DocBlock.Paragraph -> rows += listOf(it.runs.joinToString("") { r -> r.text })
                else -> {}
            }
        }
        return listOf(SheetModel("Sayfa1", rows))
    }

    private fun sheetsToDoc(title: String, sheets: List<SheetModel>): DocModel {
        val blocks = mutableListOf<DocBlock>()
        sheets.forEach { sh ->
            blocks += DocBlock.Heading(2, sh.name)
            if (sh.rows.isNotEmpty()) blocks += DocBlock.Table(sh.rows)
        }
        return DocModel(title, blocks)
    }

    private fun docToDeck(model: DocModel): DeckModel {
        val slides = mutableListOf<SlideModel>()
        var curTitle = model.title
        var bullets = mutableListOf<String>()
        for (blk in model.blocks) {
            when (blk) {
                is DocBlock.Heading -> {
                    if (bullets.isNotEmpty()) {
                        slides += SlideModel(curTitle, bullets)
                        bullets = mutableListOf()
                    }
                    curTitle = blk.text
                }
                is DocBlock.Paragraph -> {
                    bullets += blk.runs.joinToString("") { it.text }
                    if (bullets.size >= 8) {
                        slides += SlideModel(curTitle, bullets)
                        bullets = mutableListOf()
                    }
                }
                DocBlock.PageBreak -> {
                    slides += SlideModel(curTitle, bullets)
                    bullets = mutableListOf()
                }
                else -> {}
            }
        }
        if (bullets.isNotEmpty() || slides.isEmpty()) slides += SlideModel(curTitle, bullets)
        return DeckModel(model.title, slides)
    }

    private fun deckToDoc(deck: DeckModel): DocModel {
        val blocks = mutableListOf<DocBlock>()
        deck.slides.forEachIndexed { idx, sl ->
            if (idx > 0) blocks += DocBlock.PageBreak
            blocks += DocBlock.Heading(1, "Slayt ${idx + 1}: ${sl.title}")
            sl.bullets.forEach { blocks += DocBlock.Paragraph(listOf(DocRun("• $it"))) }
            if (sl.notes.isNotBlank()) blocks += DocBlock.Paragraph(listOf(DocRun("Notlar: ${sl.notes}", italic = true)))
        }
        return DocModel(deck.title, blocks)
    }

    private fun docToPlainText(model: DocModel): String = buildString {
        for (blk in model.blocks) {
            when (blk) {
                is DocBlock.Heading -> append(blk.text).append("\n\n")
                is DocBlock.Paragraph -> append(blk.runs.joinToString("") { it.text }).append("\n\n")
                is DocBlock.Table -> { blk.rows.forEach { append(it.joinToString("\t")).append('\n') }; append('\n') }
                DocBlock.PageBreak -> append("\n---\n\n")
            }
        }
    }

    private fun docToMarkdown(model: DocModel): String = buildString {
        for (blk in model.blocks) {
            when (blk) {
                is DocBlock.Heading -> append("#".repeat(blk.level)).append(' ').append(blk.text).append("\n\n")
                is DocBlock.Paragraph -> append(blk.runs.joinToString("") { it.text }).append("\n\n")
                is DocBlock.Table -> if (blk.rows.isNotEmpty()) {
                    append("| ${blk.rows.first().joinToString(" | ")} |\n")
                    append("| ${blk.rows.first().joinToString(" | ") { "---" }} |\n")
                    blk.rows.drop(1).forEach { append("| ${it.joinToString(" | ")} |\n") }
                    append('\n')
                }
                DocBlock.PageBreak -> append("---\n\n")
            }
        }
    }

    private fun docToHtml(model: DocModel): String = buildString {
        append("<!DOCTYPE html><html lang=\"tr\"><head><meta charset=\"utf-8\"/><title>${xmlEsc(model.title)}</title>")
        append("<style>body{font-family:Georgia,serif;max-width:820px;margin:24px auto;padding:0 16px;line-height:1.5}table{border-collapse:collapse;width:100%}th,td{border:1px solid #999;padding:6px}</style></head><body>")
        for (blk in model.blocks) {
            when (blk) {
                is DocBlock.Heading -> append("<h${blk.level}>${xmlEsc(blk.text)}</h${blk.level}>")
                is DocBlock.Paragraph -> append("<p>${blk.runs.joinToString("") { r -> var t = xmlEsc(r.text); if (r.bold) t = "<strong>$t</strong>"; if (r.italic) t = "<em>$t</em>"; t }}</p>")
                is DocBlock.Table -> {
                    append("<table>")
                    blk.rows.forEachIndexed { i, r ->
                        val tag = if (i == 0) "th" else "td"
                        append("<tr>${r.joinToString("") { "<$tag>${xmlEsc(it)}</$tag>" }}</tr>")
                    }
                    append("</table>")
                }
                DocBlock.PageBreak -> append("<hr/>")
            }
        }
        append("</body></html>")
    }

    private fun docToTex(model: DocModel): String = buildString {
        append("\\documentclass[11pt,a4paper]{article}\n\\usepackage[utf8]{inputenc}\n\\usepackage[turkish]{babel}\n\\usepackage{amsmath,amssymb}\n")
        append("\\title{${model.title}}\n\\begin{document}\n\\maketitle\n\n")
        for (blk in model.blocks) {
            when (blk) {
                is DocBlock.Heading -> append("\\${if (blk.level == 1) "section" else "subsection"}{${blk.text}}\n\n")
                is DocBlock.Paragraph -> append(blk.runs.joinToString("") { it.text }).append("\n\n")
                is DocBlock.Table -> if (blk.rows.isNotEmpty()) {
                    val spec = blk.rows.first().joinToString("|") { "l" }
                    append("\\begin{tabular}{|$spec|}\\hline\n")
                    blk.rows.forEach { append(it.joinToString(" & ")).append(" \\\\ \\hline\n") }
                    append("\\end{tabular}\n\n")
                }
                DocBlock.PageBreak -> append("\\newpage\n\n")
            }
        }
        append("\\end{document}\n")
    }

    private fun sheetsToJson(sheets: List<SheetModel>): String {
        fun esc(s: String) = s
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t")
        fun sheetArr(rows: List<List<String>>): String {
            if (rows.isEmpty()) return "[]"
            val hdr = rows.first()
            return rows.drop(1).joinToString(",\n  ", "[\n  ", "\n]") { r ->
                hdr.mapIndexed { i, k -> "\"${esc(k)}\": \"${esc(r.getOrElse(i) { "" })}\"" }.joinToString(", ", "{", "}")
            }
        }
        return if (sheets.size == 1) sheetArr(sheets.first().rows)
        else sheets.joinToString(",\n", "{\n", "\n}") { "\"${esc(it.name)}\": ${sheetArr(it.rows)}" }
    }

    internal fun sheetsToXml(sheets: List<SheetModel>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><workbook>")
        sheets.forEach { sh ->
            append("""<sheet name="${xmlEsc(sh.name)}">""")
            val hdr = sh.rows.firstOrNull() ?: emptyList()
            sh.rows.drop(1).forEach { r ->
                append("<row>")
                hdr.forEachIndexed { i, k ->
                    var tag = k.replace(Regex("[^a-zA-Z0-9_-]"), "_")
                    if (tag.isEmpty() || (!tag[0].isLetter() && tag[0] != '_')) {
                        tag = "col_$tag"
                    }
                    append("<$tag>${xmlEsc(r.getOrElse(i) { "" })}</$tag>")
                }
                append("</row>")
            }
            append("</sheet>")
        }
        append("</workbook>")
    }
}

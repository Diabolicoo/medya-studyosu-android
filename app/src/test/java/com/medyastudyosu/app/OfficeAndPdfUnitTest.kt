package com.medyastudyosu.app

import com.medyastudyosu.app.engine.AudioEngine
import com.medyastudyosu.app.engine.DeckModel
import com.medyastudyosu.app.engine.DocBlock
import com.medyastudyosu.app.engine.DocModel
import com.medyastudyosu.app.engine.DocRun
import com.medyastudyosu.app.engine.GifEncoder
import com.medyastudyosu.app.engine.OfficeEngine
import com.medyastudyosu.app.engine.PdfLatexEngine
import com.medyastudyosu.app.engine.SheetModel
import com.medyastudyosu.app.engine.SlideModel
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.PI
import kotlin.math.sin

class OfficeAndPdfUnitTest {

    private fun testFonts(): (String, Boolean) -> InputStream? = { family, bold ->
        val name = when (family) {
            "mono" -> "DejaVuSansMono.ttf"
            "sans" -> if (bold) "DejaVuSans-Bold.ttf" else "DejaVuSans.ttf"
            else -> if (bold) "DejaVuSerif-Bold.ttf" else "DejaVuSerif.ttf"
        }
        val f = File("src/main/assets/fonts/$name")
        if (f.exists()) FileInputStream(f) else null
    }

    @Test
    fun wordRoundTripTurkish() {
        val dir = createTempDir("ms_word")
        try {
            val model = DocModel(
                "Türkçe Rapor",
                listOf(
                    DocBlock.Heading(1, "Hafta 4 Mühendislik Raporu"),
                    DocBlock.Paragraph(listOf(DocRun("Karakterler: ğüşıöçĞÜŞİÖÇ"))),
                    DocBlock.Table(listOf(listOf("Ürün", "Adet"), listOf("Kalem", "42"))),
                ),
            )
            val docx = File(dir, "in.docx")
            val rtf = File(dir, "mid.rtf")
            val docx2 = File(dir, "out.docx")
            val odt = File(dir, "mid.odt")
            val docx3 = File(dir, "out_odt.docx")
            val pdf = File(dir, "out.pdf")

            OfficeEngine.writeDocx(model, docx)
            OfficeEngine.convert(docx, rtf, "rtf", testFonts())
            OfficeEngine.convert(rtf, docx2, "docx", testFonts())
            val readRtf = OfficeEngine.readDocModel(docx2, "docx")
            val joinedRtf = readRtf.blocks.filterIsInstance<DocBlock.Paragraph>().joinToString(" ") { it.runs.joinToString("") { r -> r.text } }
            assertTrue("RTF round-trip missing Turkish text: $joinedRtf", joinedRtf.contains("ğüşıöçĞÜŞİÖÇ"))

            OfficeEngine.convert(docx, odt, "odt", testFonts())
            OfficeEngine.convert(odt, docx3, "docx", testFonts())
            assertTrue(docx3.length() > 500)

            OfficeEngine.convert(docx, pdf, "pdf", testFonts())
            assertTrue(pdf.length() > 2000)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun excelRoundTripTurkish() {
        val dir = createTempDir("ms_xl")
        try {
            val sheets = listOf(
                SheetModel("Satışlar", listOf(listOf("Şehir", "Adet", "Tutar"), listOf("İstanbul", "15", "1250.5"))),
                SheetModel("Özet", listOf(listOf("Toplam", "1250.5"))),
            )
            val xlsx = File(dir, "in.xlsx")
            val ods = File(dir, "mid.ods")
            val xls = File(dir, "mid.xls")
            val xlsx2 = File(dir, "out.xlsx")

            OfficeEngine.writeXlsx(sheets, xlsx)
            OfficeEngine.convert(xlsx, ods, "ods", testFonts())
            OfficeEngine.convert(ods, xlsx2, "xlsx", testFonts())
            val back = OfficeEngine.readWorkbook(xlsx2, "xlsx")
            assertTrue(back.any { it.rows.flatten().contains("İstanbul") })

            OfficeEngine.convert(xlsx, xls, "xls", testFonts())
            val backXls = OfficeEngine.readWorkbook(xls, "xls")
            assertTrue(backXls.any { it.rows.flatten().contains("İstanbul") })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun pptxOdpRoundTripAndPdfTools() {
        val dir = createTempDir("ms_ppt")
        try {
            val deck = DeckModel(
                "Sunum",
                listOf(
                    SlideModel("Giriş Slaytı", listOf("Türkçe içerik: ğüşıöç", "Madde 2")),
                    SlideModel("Sonuç Slaytı", listOf("Tamamlandı")),
                ),
            )
            val pptx = File(dir, "in.pptx")
            val odp = File(dir, "mid.odp")
            val pptx2 = File(dir, "out.pptx")
            val pdf1 = File(dir, "s1.pdf")
            val merged = File(dir, "merged.pdf")
            val enc = File(dir, "enc.pdf")
            val dec = File(dir, "dec.pdf")

            OfficeEngine.writePptx(deck, pptx)
            OfficeEngine.convert(pptx, odp, "odp", testFonts())
            OfficeEngine.convert(odp, pptx2, "pptx", testFonts())
            val back = OfficeEngine.readDeck(pptx2, "pptx")
            assertTrue(back.slides.size == 2)

            OfficeEngine.convert(pptx, pdf1, "pdf", testFonts())
            PdfLatexEngine.mergePdfs(listOf(pdf1, pdf1), merged)
            assertTrue(merged.length() > pdf1.length())

            PdfLatexEngine.protectPdf(pdf1, enc, "1234")
            PdfLatexEngine.unlockPdf(enc, dec, "1234")
            assertTrue(dec.length() > 1000)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun gifAndMp3EncodersProduceValidHeaders() {
        val dir = createTempDir("ms_media")
        try {
            // GIF89a 2-frame animation
            val baos = ByteArrayOutputStream()
            val enc = GifEncoder(16, 16, delayCs = 10, loopCount = 0)
            enc.start(baos)
            enc.addFrame(baos, IntArray(16 * 16) { 0xFFFF0000.toInt() })
            enc.addFrame(baos, IntArray(16 * 16) { 0xFF0000FF.toInt() })
            enc.finish(baos)
            val gifBytes = baos.toByteArray()
            assertTrue(String(gifBytes, 0, 6, Charsets.US_ASCII) == "GIF89a")

            // LAME MP3 encoding of 0.3s 440Hz sine PCM
            val sr = 44100
            val frames = (sr * 0.3).toInt()
            val pcm = ByteArray(frames * 2)
            val bb = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until frames) {
                val sample = (sin(2.0 * PI * 440.0 * i / sr) * 16000).toInt().toShort()
                bb.putShort(sample)
            }
            val mp3File = File(dir, "tone.mp3")
            AudioEngine.encodePcmToMp3File(pcm, sr, 1, 128, mp3File)
            assertTrue("MP3 output empty", mp3File.exists() && mp3File.length() > 500)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun pptx2dRendererPreservesDiagramsTablesAndFullTurkishText() {
        val dir = createTempDir("ms_pptx2d")
        try {
            val longSentence = "Bu çok uzun bir Türkçe mühendislik test cümlesidir ve ardışıl lojik devre tasarımında durum makineleri ile sayıcıların tüm detaylarını eksiksiz olarak sonuna kadar korumalıdır."
            val slideXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
  <p:cSld>
    <p:bg><p:bgPr><a:solidFill><a:srgbClr val="FFFFFF"/></a:solidFill></p:bgPr></p:bg>
    <p:spTree>
      <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
      <p:grpSpPr><a:xfrm/></p:grpSpPr>
      <p:sp>
        <p:nvSpPr><p:cNvPr id="2" name="RectBox"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
        <p:spPr><a:xfrm><a:off x="500000" y="300000"/><a:ext cx="11000000" cy="1100000"/></a:xfrm><a:prstGeom prst="roundRect"><a:avLst><a:gd name="adj" fmla="val 12000"/></a:avLst></a:prstGeom><a:solidFill><a:srgbClr val="16384B"/></a:solidFill><a:ln w="12700"><a:solidFill><a:srgbClr val="006E68"/></a:solidFill></a:ln></p:spPr>
        <p:txBody><a:bodyPr wrap="square" anchor="ctr"/><a:lstStyle/><a:p><a:pPr algn="ctr"/><a:r><a:rPr sz="1600" b="1"><a:solidFill><a:srgbClr val="FFFFFF"/></a:solidFill></a:rPr><a:t>$longSentence</a:t></a:r></a:p></p:txBody>
      </p:sp>
      <p:sp>
        <p:nvSpPr><p:cNvPr id="3" name="Oval"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
        <p:spPr><a:xfrm><a:off x="600000" y="1700000"/><a:ext cx="1500000" cy="900000"/></a:xfrm><a:prstGeom prst="ellipse"><a:avLst/></a:prstGeom><a:solidFill><a:srgbClr val="EEF6F6"/></a:solidFill><a:ln w="25400"><a:solidFill><a:srgbClr val="006E68"/></a:solidFill></a:ln></p:spPr>
        <p:txBody><a:bodyPr anchor="ctr"/><a:lstStyle/><a:p><a:pPr algn="ctr"/><a:r><a:rPr sz="1600" b="1"><a:solidFill><a:srgbClr val="193349"/></a:solidFill></a:rPr><a:t>S₀</a:t></a:r></a:p></p:txBody>
      </p:sp>
      <p:sp>
        <p:nvSpPr><p:cNvPr id="4" name="Curve"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
        <p:spPr><a:xfrm><a:off x="2100000" y="1700000"/><a:ext cx="1500000" cy="600000"/></a:xfrm><a:custGeom><a:pathLst><a:path w="1500000" h="600000"><a:moveTo><a:pt x="0" y="600000"/></a:moveTo><a:cubicBezTo><a:pt x="400000" y="0"/><a:pt x="1100000" y="0"/><a:pt x="1500000" y="600000"/></a:cubicBezTo></a:path></a:pathLst></a:custGeom><a:noFill/><a:ln w="25400"><a:solidFill><a:srgbClr val="193349"/></a:solidFill></a:ln></p:spPr>
      </p:sp>
      <p:sp>
        <p:nvSpPr><p:cNvPr id="5" name="ZeroHeightWire"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
        <p:spPr><a:xfrm><a:off x="3600000" y="2150000"/><a:ext cx="2000000" cy="0"/></a:xfrm><a:custGeom><a:pathLst><a:path w="2000000" h="0"><a:moveTo><a:pt x="0" y="0"/></a:moveTo><a:lnTo><a:pt x="2000000" y="0"/></a:lnTo></a:path></a:pathLst></a:custGeom><a:noFill/><a:ln w="25400"><a:solidFill><a:srgbClr val="006E68"/></a:solidFill><a:prstDash val="dash"/></a:ln></p:spPr>
      </p:sp>
      <p:graphicFrame>
        <p:nvGraphicFramePr><p:cNvPr id="6" name="Table"/><p:cNvGraphicFramePr/><p:nvPr/></p:nvGraphicFramePr>
        <p:xfrm><a:off x="600000" y="3000000"/><a:ext cx="10800000" cy="1800000"/></p:xfrm>
        <a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/table"><a:tbl>
          <a:tblPr firstRow="0" bandRow="0"/>
          <a:tblGrid><a:gridCol w="2700000"/><a:gridCol w="2700000"/><a:gridCol w="2700000"/><a:gridCol w="2700000"/></a:tblGrid>
          <a:tr h="600000">
            <a:tc><a:txBody><a:bodyPr/><a:lstStyle/><a:p><a:pPr algn="ctr"/><a:r><a:rPr sz="1600" b="1"><a:solidFill><a:srgbClr val="FFFFFF"/></a:solidFill></a:rPr><a:t>S</a:t></a:r></a:p></a:txBody><a:tcPr><a:solidFill><a:srgbClr val="174657"/></a:solidFill></a:tcPr></a:tc>
            <a:tc><a:txBody><a:bodyPr/><a:lstStyle/><a:p><a:pPr algn="ctr"/><a:r><a:rPr sz="1600" b="1"><a:solidFill><a:srgbClr val="FFFFFF"/></a:solidFill></a:rPr><a:t>R</a:t></a:r></a:p></a:txBody><a:tcPr><a:solidFill><a:srgbClr val="174657"/></a:solidFill></a:tcPr></a:tc>
            <a:tc><a:txBody><a:bodyPr/><a:lstStyle/><a:p><a:pPr algn="ctr"/><a:r><a:rPr sz="1600" b="1"><a:solidFill><a:srgbClr val="FFFFFF"/></a:solidFill></a:rPr><a:t>Sonraki Q⁺</a:t></a:r></a:p></a:txBody><a:tcPr><a:solidFill><a:srgbClr val="174657"/></a:solidFill></a:tcPr></a:tc>
            <a:tc><a:txBody><a:bodyPr/><a:lstStyle/><a:p><a:pPr algn="ctr"/><a:r><a:rPr sz="1600" b="1"><a:solidFill><a:srgbClr val="FFFFFF"/></a:solidFill></a:rPr><a:t>İşlem</a:t></a:r></a:p></a:txBody><a:tcPr><a:solidFill><a:srgbClr val="174657"/></a:solidFill></a:tcPr></a:tc>
          </a:tr>
          <a:tr h="600000">
            <a:tc><a:txBody><a:bodyPr/><a:lstStyle/><a:p><a:pPr algn="ctr"/><a:r><a:rPr sz="1500"/><a:t>1</a:t></a:r></a:p></a:txBody><a:tcPr><a:solidFill><a:srgbClr val="EEF6F6"/></a:solidFill></a:tcPr></a:tc>
            <a:tc><a:txBody><a:bodyPr/><a:lstStyle/><a:p><a:pPr algn="ctr"/><a:r><a:rPr sz="1500"/><a:t>1</a:t></a:r></a:p></a:txBody><a:tcPr><a:solidFill><a:srgbClr val="EEF6F6"/></a:solidFill></a:tcPr></a:tc>
            <a:tc><a:txBody><a:bodyPr/><a:lstStyle/><a:p><a:pPr algn="ctr"/><a:r><a:rPr sz="1500"/><a:t>—</a:t></a:r></a:p></a:txBody><a:tcPr><a:solidFill><a:srgbClr val="EEF6F6"/></a:solidFill></a:tcPr></a:tc>
            <a:tc><a:txBody><a:bodyPr/><a:lstStyle/><a:p><a:pPr algn="ctr"/><a:r><a:rPr sz="1500"/><a:t>Yasak Durum</a:t></a:r></a:p></a:txBody><a:tcPr><a:solidFill><a:srgbClr val="EEF6F6"/></a:solidFill></a:tcPr></a:tc>
          </a:tr>
        </a:tbl></a:graphicData></a:graphic>
      </p:graphicFrame>
    </p:spTree>
  </p:cSld>
</p:sld>"""
            val presXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<p:presentation xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
  <p:sldIdLst><p:sldId id="256" r:id="rId1"/></p:sldIdLst>
  <p:sldSz cx="12192000" cy="6858000"/>
</p:presentation>"""
            val pRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide1.xml"/>
</Relationships>"""
            val rootRels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/>
</Relationships>"""
            val ct = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
</Types>"""
            val synPptx = File(dir, "syn.pptx")
            val synPdf = File(dir, "syn.pdf")
            ZipOutputStream(FileOutputStream(synPptx)).use { zos ->
                fun put(name: String, content: String) {
                    zos.putNextEntry(ZipEntry(name))
                    zos.write(content.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
                put("[Content_Types].xml", ct)
                put("_rels/.rels", rootRels)
                put("ppt/presentation.xml", presXml)
                put("ppt/_rels/presentation.xml.rels", pRels)
                put("ppt/slides/slide1.xml", slideXml)
            }
            OfficeEngine.convert(synPptx, synPdf, "pdf", testFonts())
            assertTrue(synPdf.exists() && synPdf.length() > 3000)
            PDDocument.load(synPdf).use { doc ->
                assertEquals(1, doc.numberOfPages)
                val txt = PDFTextStripper().getText(doc).replace(Regex("\\s+"), " ")
                assertTrue("Full Turkish sentence tail missing: $txt", txt.contains("eksiksiz olarak sonuna kadar korumalıdır."))
                assertTrue("Table cell missing: $txt", txt.contains("Sonraki Q⁺") && txt.contains("Yasak Durum"))
            }

            // Real 56-slide Logic Design PPTX verification (when present on Desktop)
            val realPptx = File(System.getProperty("user.home") ?: ".", "Desktop").listFiles()
                ?.firstOrNull { it.extension.equals("pptx", ignoreCase = true) && it.name.contains("lojik", ignoreCase = true) }
            if (realPptx != null) {
                val out56 = File(dir, "lojik_out.pdf")
                OfficeEngine.convert(realPptx, out56, "pdf", testFonts())
                PDDocument.load(out56).use { doc ->
                    assertEquals(56, doc.numberOfPages)
                    val allText = PDFTextStripper().getText(doc).replace(Regex("\\s+"), " ")
                    assertTrue("Missing slide 2 tail", allText.contains("de bilmeliyiz."))
                    assertTrue("Missing slide 4 tail", allText.contains("yalnızca Q bağlıdır."))
                    assertTrue("Missing slide 2 headings", allText.contains("Kombinasyonel devre") && allText.contains("Ardışıl devre"))
                    assertTrue("Missing slide 7 Yasak cell", allText.contains("Yasak"))
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rtfAnsicpg65001And1252DecodeCleanly() {
        val dir = createTempDir("ms_rtf_cpg")
        try {
            val utf8Rtf = File(dir, "utf8.rtf")
            utf8Rtf.writeBytes("{\\rtf1\\ansi\\ansicpg65001\\deff0 Merhaba ğüşıöçĞÜŞİÖÇ ve \\'c3\\'a7\\par}".toByteArray(Charsets.UTF_8))
            val utf8Text = OfficeEngine.readDocModel(utf8Rtf, "rtf").blocks
                .filterIsInstance<DocBlock.Paragraph>()
                .joinToString(" ") { it.runs.joinToString("") { r -> r.text } }
            assertTrue("UTF-8 RTF decoding failed: $utf8Text", utf8Text.contains("Merhaba ğüşıöçĞÜŞİÖÇ ve ç"))

            val cp1252 = Charset.forName("windows-1252")
            val cp1252Rtf = File(dir, "cp1252.rtf")
            cp1252Rtf.writeBytes("{\\rtf1\\ansi\\ansicpg1252\\uc1 “Türkçe \\u351?\\u287?\\u305?\\u304? öüçÖÜÇ — \\'80120”\\par}".toByteArray(cp1252))
            val cp1252Text = OfficeEngine.readDocModel(cp1252Rtf, "rtf").blocks
                .filterIsInstance<DocBlock.Paragraph>()
                .joinToString(" ") { it.runs.joinToString("") { r -> r.text } }
            assertTrue("windows-1252 RTF decoding failed: $cp1252Text", cp1252Text.contains("“Türkçe şğıİ öüçÖÜÇ — €120”"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sheetsToXmlPrefixesNumericDashAndEmptyHeaders() {
        val dir = createTempDir("ms_xml_hdr")
        try {
            val csv = File(dir, "in.csv")
            val xml = File(dir, "out.xml")
            csv.writeText("2025,-fark,\n100,-5,not\n", Charsets.UTF_8)
            OfficeEngine.convert(csv, xml, "xml", testFonts())
            val xmlBytes = xml.readBytes()
            val xmlText = String(xmlBytes, Charsets.UTF_8)
            OfficeEngine.parseXml(xmlBytes)
            assertTrue("Numeric header missing col_ prefix: $xmlText", xmlText.contains("<col_2025>100</col_2025>"))
            assertTrue("Dash header missing col_ prefix: $xmlText", xmlText.contains("<col_-fark>-5</col_-fark>"))
            assertTrue("Empty header missing col_ prefix: $xmlText", xmlText.contains("<col_>not</col_>"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun writePptxAndWriteOdpPreserveTablesAndBulletsWithImage() {
        val dir = createTempDir("ms_deck_combo")
        try {
            val pngBytes = Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC"
            )
            val expectedTable = listOf(listOf("Giriş", "Çıkış"), listOf("D=1", "Q=1"))
            val deck = DeckModel(
                "TestSunum",
                listOf(
                    SlideModel(
                        title = "Devre Özeti",
                        bullets = listOf("Flip-flop gecikmesi: 2ns", "Kurulum süresi: 1ns"),
                        tables = listOf(expectedTable),
                        imagePngBytes = pngBytes,
                    )
                ),
            )
            val pptxFile = File(dir, "combo.pptx")
            val odpFile = File(dir, "combo.odp")

            OfficeEngine.writePptx(deck, pptxFile)
            OfficeEngine.writeOdp(deck, odpFile)
            // Atomic overwrite & no leftover temp files
            OfficeEngine.writePptx(deck, pptxFile)
            OfficeEngine.writeOdp(deck, odpFile)
            val docFile = File(dir, "atomic.docx")
            val rtfFile = File(dir, "atomic.rtf")
            val docModel = DocModel("Atomik", listOf(DocBlock.Paragraph(listOf(DocRun("Tamam")))))
            OfficeEngine.writeDocx(docModel, docFile)
            OfficeEngine.writeRtf(docModel, rtfFile)
            assertTrue("Leftover .tmp files found", dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })

            val readPptx = OfficeEngine.readDeck(pptxFile, "pptx")
            assertTrue("PPTX bullets missing", readPptx.slides.first().bullets.any { it.contains("Flip-flop gecikmesi: 2ns") })
            assertTrue("PPTX second bullet missing", readPptx.slides.first().bullets.any { it.contains("Kurulum süresi: 1ns") })
            assertEquals("PPTX table missing", listOf(expectedTable), readPptx.slides.first().tables)
            assertTrue(
                "PPTX media entry missing",
                OfficeEngine.readZipEntries(pptxFile).any { it.key.startsWith("ppt/media/image") && it.value.contentEquals(pngBytes) }
            )
            assertTrue("PPTX readDeck imagePngBytes missing", readPptx.slides.first().imagePngBytes?.contentEquals(pngBytes) == true)

            val odpEntries = OfficeEngine.readZipEntries(odpFile)
            val odpXml = String(odpEntries["content.xml"]!!, Charsets.UTF_8)
            assertTrue("ODP missing <table:table>", odpXml.contains("<table:table"))
            val readOdp = OfficeEngine.readDeck(odpFile, "odp")
            assertTrue("ODP bullets missing", readOdp.slides.first().bullets.any { it.contains("Flip-flop gecikmesi: 2ns") })
            assertEquals("ODP table missing", listOf(expectedTable), readOdp.slides.first().tables)
            assertTrue("ODP readDeck imagePngBytes missing", readOdp.slides.first().imagePngBytes?.contentEquals(pngBytes) == true)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun readWorkbookParsesJsonAndXmlStructuresAndRoundTrips() {
        val dir = createTempDir("ms_json_xml_wb")
        try {
            // 1. JSON object array: key union, missing key, null, number/boolean, escapes
            val recordsJson = File(dir, "records.json")
            recordsJson.writeText(
                """[{"a":1,"b":"x \"kırık\"\nsatır\t\\yol","ok":true},{"a":2,"b":null,"c":"\u00e7\u015f"}]""",
                Charsets.UTF_8,
            )
            val recSheet = OfficeEngine.readWorkbook(recordsJson, "json").single()
            assertEquals(
                listOf(
                    listOf("a", "b", "ok", "c"),
                    listOf("1", "x \"kırık\"\nsatır\t\\yol", "true", ""),
                    listOf("2", "", "", "çş"),
                ),
                recSheet.rows,
            )

            // 2. JSON 2D array
            val matrixJson = File(dir, "matrix.json")
            matrixJson.writeText("""[["Kod","Değer"],["R1",42.5],["R2",null]]""", Charsets.UTF_8)
            val matSheet = OfficeEngine.readWorkbook(matrixJson, "json").single()
            assertEquals(
                listOf(
                    listOf("Kod", "Değer"),
                    listOf("R1", "42.5"),
                    listOf("R2", ""),
                ),
                matSheet.rows,
            )

            // 3. Multi-sheet round-trip against sheetsToJson & sheetsToXml via OfficeEngine.convert
            val multi = listOf(
                SheetModel("Sayfa1", listOf(listOf("Ad", "Not"), listOf("Ali", "satır1\nsatır2"), listOf("Veli", "a\tb"))),
                SheetModel("Sayfa2", listOf(listOf("Şehir", "Tutar"), listOf("İstanbul", "1250"))),
            )
            val xlsx = File(dir, "multi.xlsx")
            val jsonOut = File(dir, "multi.json")
            val xmlOut = File(dir, "multi.xml")
            OfficeEngine.writeXlsx(multi, xlsx)
            OfficeEngine.convert(xlsx, jsonOut, "json", testFonts())
            OfficeEngine.convert(xlsx, xmlOut, "xml", testFonts())

            assertEquals(multi, OfficeEngine.readWorkbook(jsonOut, "json"))
            val expectedXmlRoundTrip = listOf(
                multi[0],
                SheetModel("Sayfa2", listOf(listOf("_ehir", "Tutar"), listOf("İstanbul", "1250"))),
            )
            assertEquals(expectedXmlRoundTrip, OfficeEngine.readWorkbook(xmlOut, "xml"))

            // 4. Flat XML <root><row>...</row></root> with sparse columns
            val flatXml = File(dir, "flat.xml")
            flatXml.writeText(
                """<?xml version="1.0" encoding="UTF-8"?><root><row><kod>K1</kod><tutar>100</tutar></row><row><kod>K2</kod><not>ek</not></row></root>""",
                Charsets.UTF_8,
            )
            assertEquals(
                listOf(
                    listOf("kod", "tutar", "not"),
                    listOf("K1", "100", ""),
                    listOf("K2", "", "ek"),
                ),
                OfficeEngine.readWorkbook(flatXml, "xml").single().rows,
            )

            // 5. Malformed, truncated, and overly deep JSON + malformed XML fail cleanly
            val truncatedJson = File(dir, "truncated.json").apply { writeText("""[{"a": 1""", Charsets.UTF_8) }
            val deepJson = File(dir, "deep.json").apply { writeText("[".repeat(80) + "]".repeat(80), Charsets.UTF_8) }
            val badXml = File(dir, "bad.xml").apply { writeText("<root><row></root>", Charsets.UTF_8) }
            assertTrue("Truncated JSON should fail", runCatching { OfficeEngine.readWorkbook(truncatedJson, "json") }.isFailure)
            assertTrue("Overly deep JSON should fail", runCatching { OfficeEngine.readWorkbook(deepJson, "json") }.isFailure)
            assertTrue("Malformed XML should fail", runCatching { OfficeEngine.readWorkbook(badXml, "xml") }.isFailure)
        } finally {
            dir.deleteRecursively()
        }
    }
}

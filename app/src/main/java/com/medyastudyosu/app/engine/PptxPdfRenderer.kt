package com.medyastudyosu.app.engine

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import java.io.InputStream
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin 2D OOXML / DrawingML presentation-to-PDF vector renderer using pdfbox-android.
 * Renders slide backgrounds, themes, master/layout decorative shapes, grouped transforms,
 * preset & custom Bezier/polyline vector geometries, connectors/arrows, dashed lines,
 * tables with merged cells & borders, embedded pictures, and untruncated wrapped Turkish text.
 */
object PptxPdfRenderer {

    private const val EMU_PER_PT = 12700f
    private const val BEZIER_CIRCLE = 0.55228475f

    private fun emuToPt(emu: Long): Float = emu / EMU_PER_PT
    private fun emuToPt(emu: Double): Float = (emu / 12700.0).toFloat()

    // -----------------------------------------------------------------------
    // Internal Data Types
    // -----------------------------------------------------------------------
    private data class Rgba(val r: Float, val g: Float, val b: Float, val a: Float = 1f) {
        fun luminance(): Float = 0.2126f * r + 0.7152f * g + 0.0722f * b
    }

    private data class RelEntry(val id: String, val type: String, val target: String)

    private data class BoxTransform(
        val x: Float,
        val y: Float,
        val w: Float,
        val h: Float,
        val rotDeg: Float = 0f,
        val flipH: Boolean = false,
        val flipV: Boolean = false,
    )

    private data class GroupMap(
        val gx: Float = 0f,
        val gy: Float = 0f,
        val gw: Float = 1f,
        val gh: Float = 1f,
        val chX: Float = 0f,
        val chY: Float = 0f,
        val chW: Float = 1f,
        val chH: Float = 1f,
    ) {
        fun map(b: BoxTransform): BoxTransform {
            if (chW <= 0f || chH <= 0f) return b
            val sx = gw / chW
            val sy = gh / chH
            return b.copy(
                x = gx + (b.x - chX) * sx,
                y = gy + (b.y - chY) * sy,
                w = b.w * sx,
                h = b.h * sy,
            )
        }

        fun composeChild(childXfrm: Element?): GroupMap {
            if (childXfrm == null) return this
            val off = OfficeEngine.childElements(childXfrm, "off").firstOrNull()
            val ext = OfficeEngine.childElements(childXfrm, "ext").firstOrNull()
            val chOff = OfficeEngine.childElements(childXfrm, "chOff").firstOrNull()
            val chExt = OfficeEngine.childElements(childXfrm, "chExt").firstOrNull()
            val ox = emuToPt(off?.getAttribute("x")?.toLongOrNull() ?: 0L)
            val oy = emuToPt(off?.getAttribute("y")?.toLongOrNull() ?: 0L)
            val ow = emuToPt(ext?.getAttribute("cx")?.toLongOrNull() ?: 0L)
            val oh = emuToPt(ext?.getAttribute("cy")?.toLongOrNull() ?: 0L)
            val cox = emuToPt(chOff?.getAttribute("x")?.toLongOrNull() ?: 0L)
            val coy = emuToPt(chOff?.getAttribute("y")?.toLongOrNull() ?: 0L)
            val cow = emuToPt(chExt?.getAttribute("cx")?.toLongOrNull() ?: 0L)
            val coh = emuToPt(chExt?.getAttribute("cy")?.toLongOrNull() ?: 0L)
            if (ow <= 0f || oh <= 0f || cow <= 0f || coh <= 0f) return this
            val mapped = map(BoxTransform(ox, oy, ow, oh))
            return GroupMap(mapped.x, mapped.y, mapped.w, mapped.h, cox, coy, cow, coh)
        }
    }

    private data class StrokeSpec(
        val color: Rgba,
        val widthPt: Float,
        val dash: FloatArray,
        val headEnd: String?,
        val tailEnd: String?,
        val capStyle: Int,
        val joinStyle: Int,
    )

    private class ThemePalette(
        val scheme: Map<String, Rgba>,
        val clrMap: Map<String, String>,
    ) {
        fun withClrMapOverride(ovr: Map<String, String>): ThemePalette =
            if (ovr.isEmpty()) this else ThemePalette(scheme, clrMap + ovr)

        fun resolveScheme(name: String): Rgba? {
            val mapped = clrMap[name] ?: name
            return scheme[mapped] ?: scheme[name]
        }
    }

    private class FontBank(
        val sansReg: PDType0Font,
        val sansBold: PDType0Font,
        val serifReg: PDType0Font,
        val serifBold: PDType0Font,
        val monoReg: PDType0Font,
    ) {
        fun pick(typeface: String?, bold: Boolean): PDType0Font {
            val tf = (typeface ?: "").lowercase(Locale.ROOT)
            return when {
                "mono" in tf || "consolas" in tf || "courier" in tf -> monoReg
                "serif" in tf || "times" in tf || "cambria" in tf || "georgia" in tf -> if (bold) serifBold else serifReg
                else -> if (bold) sansBold else sansReg
            }
        }
    }

    private data class RenderContext(
        val doc: PDDocument,
        val entries: Map<String, ByteArray>,
        val xmlCache: HashMap<String, Element>,
        val relsCache: HashMap<String, Map<String, RelEntry>>,
        val imageCache: HashMap<String, PDImageXObject?>,
        val fonts: FontBank,
        val pageW: Float,
        val pageH: Float,
        val slideNumber: Int,
        val theme: ThemePalette,
        val slideIsDark: Boolean,
        val layoutRoot: Element?,
        val masterRoot: Element?,
        val activePartPath: String,
        val activeRels: Map<String, RelEntry>,
    )

    private data class PlaceholderMatch(
        val layoutSp: Element?,
        val masterSp: Element?,
        val phType: String,
    )

    private data class TextRunData(
        val text: String,
        val fontSizePt: Float,
        val bold: Boolean,
        val italic: Boolean,
        val color: Rgba,
        val typeface: String?,
        val baselinePct: Int,
        val isBreak: Boolean = false,
    )

    private data class ParagraphData(
        val runs: List<TextRunData>,
        val algn: String,
        val lineSpcMult: Float,
        val lineSpcPts: Float?,
        val spcBefPt: Float,
        val spcAftPt: Float,
        val marLPt: Float,
        val indentPt: Float,
        val firstLineBullet: String?,
        val defaultSizePt: Float,
    )

    private data class LayoutSegment(
        val safeText: String,
        val font: PDType0Font,
        val drawSize: Float,
        val baseSize: Float,
        val color: Rgba,
        val widthPt: Float,
        val yShiftPt: Float,
    )

    private data class VisualLine(
        val segments: List<LayoutSegment>,
        val algn: String,
        val indentLeftPt: Float,
        val maxBaseSize: Float,
        val lineSpcMult: Float,
        val lineSpcPts: Float?,
        val extraBefPt: Float,
        val extraAftPt: Float,
    ) {
        val totalWidth: Float get() = segments.sumOf { it.widthPt.toDouble() }.toFloat()
    }

    // -----------------------------------------------------------------------
    // Entry Point
    // -----------------------------------------------------------------------
    fun renderPptxToPdf(
        src: File,
        dst: File,
        fontProvider: (family: String, bold: Boolean) -> InputStream?,
    ): File {
        val entries = OfficeEngine.readZipEntries(src)
        val xmlCache = HashMap<String, Element>()
        val relsCache = HashMap<String, Map<String, RelEntry>>()
        val imageCache = HashMap<String, PDImageXObject?>()

        fun getXml(path: String): Element? {
            xmlCache[path]?.let { return it }
            val bytes = entries[path] ?: return null
            return try {
                OfficeEngine.parseXml(bytes).also { xmlCache[path] = it }
            } catch (_: Exception) {
                null
            }
        }

        fun getRels(partPath: String): Map<String, RelEntry> {
            relsCache[partPath]?.let { return it }
            val dir = partPath.substringBeforeLast('/', "")
            val name = partPath.substringAfterLast('/')
            val relsPath = if (dir.isEmpty()) "_rels/$name.rels" else "$dir/_rels/$name.rels"
            val root = getXml(relsPath) ?: return emptyMap<String, RelEntry>().also { relsCache[partPath] = it }
            val map = HashMap<String, RelEntry>()
            for (rel in OfficeEngine.childElements(root, "Relationship")) {
                val id = rel.getAttribute("Id")
                val type = rel.getAttribute("Type")
                val target = rel.getAttribute("Target")
                if (id.isNotEmpty() && target.isNotEmpty()) {
                    map[id] = RelEntry(id, type, normalizeZipPath(partPath, target))
                }
            }
            relsCache[partPath] = map
            return map
        }

        val presPath = "ppt/presentation.xml"
        val presRoot = getXml(presPath)
        val presRels = getRels(presPath)

        var slideCx = 12192000L
        var slideCy = 6858000L
        val orderedSlides = mutableListOf<String>()

        if (presRoot != null) {
            OfficeEngine.childElements(presRoot, "sldSz").firstOrNull()?.let { sz ->
                sz.getAttribute("cx").toLongOrNull()?.takeIf { it > 0L }?.let { slideCx = it }
                sz.getAttribute("cy").toLongOrNull()?.takeIf { it > 0L }?.let { slideCy = it }
            }
            OfficeEngine.childElements(presRoot, "sldIdLst").firstOrNull()?.let { lst ->
                for (sldId in OfficeEngine.childElements(lst, "sldId")) {
                    val rid = getRelId(sldId) ?: continue
                    val target = presRels[rid]?.target ?: continue
                    if (entries.containsKey(target)) orderedSlides += target
                }
            }
        }
        if (orderedSlides.isEmpty()) {
            orderedSlides += entries.keys
                .filter { it.startsWith("ppt/slides/slide") && it.endsWith(".xml") }
                .sortedBy { Regex("slide(\\d+)\\.xml").find(it)?.groupValues?.get(1)?.toIntOrNull() ?: 0 }
        }

        val pageW = emuToPt(slideCx)
        val pageH = emuToPt(slideCy)
        val pageRect = PDRectangle(pageW, pageH)

        dst.parentFile?.mkdirs()
        val doc = PDDocument()
        try {
            val sansReg = fontProvider("sans", false)?.use { PDType0Font.load(doc, it) }
                ?: error("Türkçe PDF fontu (DejaVuSans) yüklenemedi.")
            val sansBold = fontProvider("sans", true)?.use { PDType0Font.load(doc, it) } ?: sansReg
            val serifReg = fontProvider("serif", false)?.use { PDType0Font.load(doc, it) } ?: sansReg
            val serifBold = fontProvider("serif", true)?.use { PDType0Font.load(doc, it) } ?: sansBold
            val monoReg = fontProvider("mono", false)?.use { PDType0Font.load(doc, it) } ?: sansReg
            val fonts = FontBank(sansReg, sansBold, serifReg, serifBold, monoReg)

            val defaultTheme = parseTheme(getXml("ppt/theme/theme1.xml"))

            if (orderedSlides.isEmpty()) {
                val page = PDPage(pageRect).also { doc.addPage(it) }
                PDPageContentStream(doc, page).use { cs ->
                    cs.setNonStrokingColor(1f, 1f, 1f)
                    cs.addRect(0f, 0f, pageW, pageH)
                    cs.fill()
                }
            } else {
                orderedSlides.forEachIndexed { idx, slidePath ->
                    val slideRoot = getXml(slidePath) ?: return@forEachIndexed
                    val slideRels = getRels(slidePath)

                    val layoutPath = slideRels.values.firstOrNull { it.type.endsWith("/slideLayout") }?.target
                    val layoutRoot = layoutPath?.let { getXml(it) }
                    val layoutRels = layoutPath?.let { getRels(it) }.orEmpty()

                    val masterPath = layoutRels.values.firstOrNull { it.type.endsWith("/slideMaster") }?.target
                    val masterRoot = masterPath?.let { getXml(it) }
                    val masterRels = masterPath?.let { getRels(it) }.orEmpty()

                    val themePath = masterRels.values.firstOrNull { it.type.endsWith("/theme") }?.target
                        ?: "ppt/theme/theme1.xml"
                    var theme = getXml(themePath)?.let { parseTheme(it) } ?: defaultTheme
                    masterRoot?.let { theme = applyColorMap(theme, it) }
                    layoutRoot?.let { theme = applyColorMapOverride(theme, it) }
                    theme = applyColorMapOverride(theme, slideRoot)

                    val page = PDPage(pageRect).also { doc.addPage(it) }
                    PDPageContentStream(doc, page).use { cs ->
                        val baseCtx = RenderContext(
                            doc = doc,
                            entries = entries,
                            xmlCache = xmlCache,
                            relsCache = relsCache,
                            imageCache = imageCache,
                            fonts = fonts,
                            pageW = pageW,
                            pageH = pageH,
                            slideNumber = idx + 1,
                            theme = theme,
                            slideIsDark = false,
                            layoutRoot = layoutRoot,
                            masterRoot = masterRoot,
                            activePartPath = slidePath,
                            activeRels = slideRels,
                        )

                        // 1. Background (slide -> layout -> master -> white)
                        val bgColor = drawSlideBackground(cs, baseCtx, slideRoot, layoutRoot, masterRoot, layoutPath, layoutRels, masterPath, masterRels)
                        val slideIsDark = bgColor != null && bgColor.luminance() < 0.40f
                        val slideCtx = baseCtx.copy(slideIsDark = slideIsDark)

                        // 2. Master & Layout decorative shapes (skip placeholders & respect showMasterSp)
                        val slideShowMaster = slideRoot.getAttribute("showMasterSp") != "0"
                        val layoutShowMaster = layoutRoot?.getAttribute("showMasterSp") != "0"

                        if (slideShowMaster && layoutShowMaster && masterRoot != null) {
                            val mTree = findSpTree(masterRoot)
                            if (mTree != null && masterPath != null) {
                                val mCtx = slideCtx.copy(activePartPath = masterPath, activeRels = masterRels)
                                renderTree(cs, mCtx, mTree, GroupMap(), skipPlaceholders = true)
                            }
                        }
                        if (slideShowMaster && layoutRoot != null) {
                            val lTree = findSpTree(layoutRoot)
                            if (lTree != null && layoutPath != null) {
                                val lCtx = slideCtx.copy(activePartPath = layoutPath, activeRels = layoutRels)
                                renderTree(cs, lCtx, lTree, GroupMap(), skipPlaceholders = true)
                            }
                        }

                        // 3. Slide shapes
                        val sTree = findSpTree(slideRoot)
                        if (sTree != null) {
                            renderTree(cs, slideCtx, sTree, GroupMap(), skipPlaceholders = false)
                        }
                    }
                }
            }

            doc.save(dst)
        } finally {
            doc.close()
        }
        return dst
    }

    // -----------------------------------------------------------------------
    // Zip Path, Relationship & Theme Helpers
    // -----------------------------------------------------------------------
    private fun normalizeZipPath(baseFile: String, target: String): String {
        val raw = if (target.startsWith("/")) {
            target.trimStart('/')
        } else {
            val dir = baseFile.substringBeforeLast('/', "")
            if (dir.isEmpty()) target else "$dir/$target"
        }
        val parts = ArrayDeque<String>()
        for (seg in raw.replace('\\', '/').split('/')) {
            when (seg) {
                "", "." -> {}
                ".." -> if (parts.isNotEmpty()) parts.removeLast()
                else -> parts.addLast(seg)
            }
        }
        return parts.joinToString("/")
    }

    private fun getRelId(el: Element): String? {
        val v1 = el.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
        if (v1.isNotEmpty()) return v1
        val v2 = el.getAttribute("r:id")
        return v2.ifEmpty { null }
    }

    private fun getEmbedRelId(el: Element): String? {
        val v1 = el.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "embed")
        if (v1.isNotEmpty()) return v1
        val v2 = el.getAttribute("r:embed")
        if (v2.isNotEmpty()) return v2
        val v3 = el.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "link")
        if (v3.isNotEmpty()) return v3
        val v4 = el.getAttribute("r:link")
        return v4.ifEmpty { null }
    }

    private fun findDescendant(root: Element, local: String): Element? {
        fun walk(n: Node): Element? {
            var c = n.firstChild
            while (c != null) {
                if (c is Element) {
                    if (OfficeEngine.localName(c) == local) return c
                    walk(c)?.let { return it }
                }
                c = c.nextSibling
            }
            return null
        }
        return walk(root)
    }

    private fun findSpTree(partRoot: Element): Element? {
        val cSld = OfficeEngine.childElements(partRoot, "cSld").firstOrNull() ?: return null
        return OfficeEngine.childElements(cSld, "spTree").firstOrNull()
    }

    private fun defaultColorMap(): Map<String, String> = mapOf(
        "bg1" to "lt1",
        "tx1" to "dk1",
        "bg2" to "lt2",
        "tx2" to "dk2",
        "accent1" to "accent1",
        "accent2" to "accent2",
        "accent3" to "accent3",
        "accent4" to "accent4",
        "accent5" to "accent5",
        "accent6" to "accent6",
        "hlink" to "hlink",
        "folHlink" to "folHlink",
    )

    private fun parseTheme(themeRoot: Element?): ThemePalette {
        val scheme = HashMap<String, Rgba>(
            mapOf(
                "dk1" to hexToRgba("000000"),
                "lt1" to hexToRgba("FFFFFF"),
                "dk2" to hexToRgba("1F497D"),
                "lt2" to hexToRgba("EEECE1"),
                "accent1" to hexToRgba("4F81BD"),
                "accent2" to hexToRgba("C0504D"),
                "accent3" to hexToRgba("9BBB59"),
                "accent4" to hexToRgba("8064A2"),
                "accent5" to hexToRgba("4BACC6"),
                "accent6" to hexToRgba("F79646"),
                "hlink" to hexToRgba("0000FF"),
                "folHlink" to hexToRgba("800080"),
            )
        )
        if (themeRoot != null) {
            val clrScheme = findDescendant(themeRoot, "clrScheme")
            if (clrScheme != null) {
                for (slot in OfficeEngine.childElements(clrScheme)) {
                    val slotName = OfficeEngine.localName(slot)
                    val srgb = OfficeEngine.childElements(slot, "srgbClr").firstOrNull()
                    val sys = OfficeEngine.childElements(slot, "sysClr").firstOrNull()
                    val hex = when {
                        srgb != null -> srgb.getAttribute("val")
                        sys != null -> sys.getAttribute("lastClr").ifEmpty {
                            when (sys.getAttribute("val")) {
                                "windowText" -> "000000"
                                "window" -> "FFFFFF"
                                else -> "000000"
                            }
                        }
                        else -> ""
                    }
                    if (hex.length == 6) scheme[slotName] = hexToRgba(hex)
                }
            }
        }
        return ThemePalette(scheme, defaultColorMap())
    }

    private fun applyColorMap(theme: ThemePalette, masterRoot: Element): ThemePalette {
        val cm = OfficeEngine.childElements(masterRoot, "clrMap").firstOrNull() ?: return theme
        return theme.withClrMapOverride(readColorMapAttrs(cm))
    }

    private fun applyColorMapOverride(theme: ThemePalette, partRoot: Element): ThemePalette {
        val ovr = OfficeEngine.childElements(partRoot, "clrMapOvr").firstOrNull() ?: return theme
        val mapEl = OfficeEngine.childElements(ovr, "overrideClrMapping").firstOrNull() ?: return theme
        return theme.withClrMapOverride(readColorMapAttrs(mapEl))
    }

    private fun readColorMapAttrs(el: Element): Map<String, String> {
        val out = HashMap<String, String>()
        val keys = listOf("bg1", "tx1", "bg2", "tx2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6", "hlink", "folHlink")
        for (k in keys) {
            val v = el.getAttribute(k)
            if (v.isNotEmpty()) out[k] = v
        }
        return out
    }

    private fun hexToRgba(hex: String, alpha: Float = 1f): Rgba {
        val clean = hex.trim().removePrefix("#")
        val v = clean.toLongOrNull(16) ?: 0L
        val r = ((v shr 16) and 0xFFL) / 255f
        val g = ((v shr 8) and 0xFFL) / 255f
        val b = (v and 0xFFL) / 255f
        return Rgba(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f), alpha.coerceIn(0f, 1f))
    }

    private fun resolveColor(container: Element?, theme: ThemePalette, phColor: Rgba? = null): Rgba? {
        if (container == null) return null
        val srgb = OfficeEngine.childElements(container, "srgbClr").firstOrNull()
        val sys = OfficeEngine.childElements(container, "sysClr").firstOrNull()
        val scheme = OfficeEngine.childElements(container, "schemeClr").firstOrNull()
        val scrgb = OfficeEngine.childElements(container, "scrgbClr").firstOrNull()
        val prst = OfficeEngine.childElements(container, "prstClr").firstOrNull()

        val clrEl: Element
        var base: Rgba
        when {
            srgb != null -> {
                clrEl = srgb
                val h = srgb.getAttribute("val")
                if (h.length != 6) return null
                base = hexToRgba(h)
            }
            sys != null -> {
                clrEl = sys
                val h = sys.getAttribute("lastClr").ifEmpty {
                    when (sys.getAttribute("val")) {
                        "windowText" -> "000000"
                        "window" -> "FFFFFF"
                        else -> "000000"
                    }
                }
                base = hexToRgba(h)
            }
            scheme != null -> {
                clrEl = scheme
                val name = scheme.getAttribute("val")
                base = if (name == "phClr") (phColor ?: theme.resolveScheme("accent1") ?: Rgba(0f, 0f, 0f))
                else (theme.resolveScheme(name) ?: return null)
            }
            scrgb != null -> {
                clrEl = scrgb
                val r = (scrgb.getAttribute("r").toFloatOrNull() ?: 0f) / 100000f
                val g = (scrgb.getAttribute("g").toFloatOrNull() ?: 0f) / 100000f
                val b = (scrgb.getAttribute("b").toFloatOrNull() ?: 0f) / 100000f
                base = Rgba(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f))
            }
            prst != null -> {
                clrEl = prst
                base = presetColor(prst.getAttribute("val")) ?: return null
            }
            else -> return null
        }

        // Apply OOXML color modifiers in order
        var r = base.r
        var g = base.g
        var b = base.b
        var a = base.a
        var lumMod = 1f
        var lumOff = 0f
        var hasLum = false
        for (mod in OfficeEngine.childElements(clrEl)) {
            val v = mod.getAttribute("val").toFloatOrNull() ?: continue
            when (OfficeEngine.localName(mod)) {
                "alpha" -> a = (v / 100000f).coerceIn(0f, 1f)
                "tint" -> {
                    val f = (v / 100000f).coerceIn(0f, 1f)
                    r = r * f + (1f - f)
                    g = g * f + (1f - f)
                    b = b * f + (1f - f)
                }
                "shade" -> {
                    val f = (v / 100000f).coerceIn(0f, 1f)
                    r *= f; g *= f; b *= f
                }
                "lumMod" -> { lumMod = v / 100000f; hasLum = true }
                "lumOff" -> { lumOff = v / 100000f; hasLum = true }
            }
        }
        if (hasLum) {
            val hsl = rgbToHsl(r, g, b)
            val newL = (hsl[2] * lumMod + lumOff).coerceIn(0f, 1f)
            val rgb = hslToRgb(hsl[0], hsl[1], newL)
            r = rgb[0]; g = rgb[1]; b = rgb[2]
        }
        return Rgba(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f), a.coerceIn(0f, 1f))
    }

    private fun presetColor(name: String): Rgba? = when (name.lowercase(Locale.ROOT)) {
        "black" -> Rgba(0f, 0f, 0f)
        "white" -> Rgba(1f, 1f, 1f)
        "red" -> Rgba(1f, 0f, 0f)
        "green" -> Rgba(0f, 0.5f, 0f)
        "blue" -> Rgba(0f, 0f, 1f)
        "yellow" -> Rgba(1f, 1f, 0f)
        "gray", "grey" -> Rgba(0.5f, 0.5f, 0.5f)
        "lightgray", "lightgrey" -> Rgba(0.83f, 0.83f, 0.83f)
        "darkgray", "darkgrey" -> Rgba(0.4f, 0.4f, 0.4f)
        "orange" -> Rgba(1f, 0.65f, 0f)
        else -> null
    }

    private fun rgbToHsl(r: Float, g: Float, b: Float): FloatArray {
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val l = (max + min) / 2f
        if (max == min) return floatArrayOf(0f, 0f, l)
        val d = max - min
        val s = if (l > 0.5f) d / (2f - max - min) else d / (max + min)
        val h = when (max) {
            r -> ((g - b) / d + (if (g < b) 6f else 0f)) / 6f
            g -> ((b - r) / d + 2f) / 6f
            else -> ((r - g) / d + 4f) / 6f
        }
        return floatArrayOf(h, s, l)
    }

    private fun hslToRgb(h: Float, s: Float, l: Float): FloatArray {
        if (s == 0f) return floatArrayOf(l, l, l)
        fun hue2rgb(p: Float, q: Float, tIn: Float): Float {
            var t = tIn
            if (t < 0f) t += 1f
            if (t > 1f) t -= 1f
            return when {
                t < 1f / 6f -> p + (q - p) * 6f * t
                t < 1f / 2f -> q
                t < 2f / 3f -> p + (q - p) * (2f / 3f - t) * 6f
                else -> p
            }
        }
        val q = if (l < 0.5f) l * (1f + s) else l + s - l * s
        val p = 2f * l - q
        return floatArrayOf(hue2rgb(p, q, h + 1f / 3f), hue2rgb(p, q, h), hue2rgb(p, q, h - 1f / 3f))
    }

    private fun applyAlpha(cs: PDPageContentStream, alpha: Float) {
        if (alpha >= 0.995f) return
        try {
            val gs = PDExtendedGraphicsState().apply {
                nonStrokingAlphaConstant = alpha.coerceIn(0f, 1f)
                strokingAlphaConstant = alpha.coerceIn(0f, 1f)
            }
            cs.setGraphicsStateParameters(gs)
        } catch (_: Throwable) {}
    }

    // -----------------------------------------------------------------------
    // Image Cache
    // -----------------------------------------------------------------------
    private fun loadImage(ctx: RenderContext, relId: String?): PDImageXObject? {
        if (relId.isNullOrEmpty()) return null
        val target = ctx.activeRels[relId]?.target ?: return null
        if (ctx.imageCache.containsKey(target)) return ctx.imageCache[target]
        val bytes = ctx.entries[target] ?: return null.also { ctx.imageCache[target] = null }
        val img = try {
            PDImageXObject.createFromByteArray(ctx.doc, bytes, target)
        } catch (_: Throwable) {
            null
        }
        ctx.imageCache[target] = img
        return img
    }

    // -----------------------------------------------------------------------
    // Background
    // -----------------------------------------------------------------------
    private fun drawSlideBackground(
        cs: PDPageContentStream,
        ctx: RenderContext,
        slideRoot: Element,
        layoutRoot: Element?,
        masterRoot: Element?,
        layoutPath: String?,
        layoutRels: Map<String, RelEntry>,
        masterPath: String?,
        masterRels: Map<String, RelEntry>,
    ): Rgba? {
        val candidates = listOf(
            Triple(slideRoot, ctx.activePartPath, ctx.activeRels),
            Triple(layoutRoot, layoutPath ?: ctx.activePartPath, layoutRels),
            Triple(masterRoot, masterPath ?: ctx.activePartPath, masterRels),
        )
        for ((part, pPath, pRels) in candidates) {
            if (part == null) continue
            val cSld = OfficeEngine.childElements(part, "cSld").firstOrNull() ?: continue
            val bg = OfficeEngine.childElements(cSld, "bg").firstOrNull() ?: continue
            val bgPr = OfficeEngine.childElements(bg, "bgPr").firstOrNull()
            if (bgPr != null) {
                val solid = OfficeEngine.childElements(bgPr, "solidFill").firstOrNull()
                if (solid != null) {
                    val col = resolveColor(solid, ctx.theme) ?: Rgba(1f, 1f, 1f)
                    fillRectWithAlpha(cs, 0f, 0f, ctx.pageW, ctx.pageH, col)
                    return col
                }
                val grad = OfficeEngine.childElements(bgPr, "gradFill").firstOrNull()
                if (grad != null) {
                    val stops = readGradientStops(grad, ctx.theme)
                    if (stops.isNotEmpty()) {
                        drawLinearGradientRect(cs, 0f, 0f, ctx.pageW, ctx.pageH, stops, grad)
                        return stops.first().second
                    }
                }
                val blip = OfficeEngine.childElements(bgPr, "blipFill").firstOrNull()
                if (blip != null) {
                    val rid = OfficeEngine.childElements(blip, "blip").firstOrNull()?.let { getEmbedRelId(it) }
                    val img = loadImage(ctx.copy(activePartPath = pPath, activeRels = pRels), rid)
                    if (img != null) {
                        cs.drawImage(img, 0f, 0f, ctx.pageW, ctx.pageH)
                        return Rgba(1f, 1f, 1f)
                    }
                }
            }
            val bgRef = OfficeEngine.childElements(bg, "bgRef").firstOrNull()
            if (bgRef != null) {
                val col = resolveColor(bgRef, ctx.theme) ?: Rgba(1f, 1f, 1f)
                fillRectWithAlpha(cs, 0f, 0f, ctx.pageW, ctx.pageH, col)
                return col
            }
        }
        // Default white background
        cs.setNonStrokingColor(1f, 1f, 1f)
        cs.addRect(0f, 0f, ctx.pageW, ctx.pageH)
        cs.fill()
        return Rgba(1f, 1f, 1f)
    }

    private fun readGradientStops(gradFill: Element, theme: ThemePalette): List<Pair<Float, Rgba>> {
        val gsLst = OfficeEngine.childElements(gradFill, "gsLst").firstOrNull() ?: return emptyList()
        return OfficeEngine.childElements(gsLst, "gs").mapNotNull { gs ->
            val pos = (gs.getAttribute("pos").toFloatOrNull() ?: 0f) / 100000f
            val col = resolveColor(gs, theme) ?: return@mapNotNull null
            pos.coerceIn(0f, 1f) to col
        }.sortedBy { it.first }
    }

    private fun drawLinearGradientRect(
        cs: PDPageContentStream,
        pdfX: Float,
        pdfY: Float,
        w: Float,
        h: Float,
        stops: List<Pair<Float, Rgba>>,
        gradFill: Element,
    ) {
        if (stops.size == 1) {
            fillRectWithAlpha(cs, pdfX, pdfY, w, h, stops[0].second)
            return
        }
        val lin = OfficeEngine.childElements(gradFill, "lin").firstOrNull()
        val angDeg = (lin?.getAttribute("ang")?.toFloatOrNull() ?: 5400000f) / 60000f
        val vertical = abs(sin(angDeg * PI / 180.0)) >= abs(cos(angDeg * PI / 180.0))
        val steps = 20
        for (i in 0 until steps) {
            val t = (i + 0.5f) / steps
            val c = interpolateStops(stops, t)
            cs.setNonStrokingColor(c.r, c.g, c.b)
            if (vertical) {
                val stripH = h / steps
                val sy = pdfY + h - (i + 1) * stripH
                cs.addRect(pdfX, sy, w, stripH + 0.4f)
            } else {
                val stripW = w / steps
                cs.addRect(pdfX + i * stripW, pdfY, stripW + 0.4f, h)
            }
            cs.fill()
        }
    }

    private fun interpolateStops(stops: List<Pair<Float, Rgba>>, t: Float): Rgba {
        if (t <= stops.first().first) return stops.first().second
        if (t >= stops.last().first) return stops.last().second
        for (i in 0 until stops.size - 1) {
            val (p0, c0) = stops[i]
            val (p1, c1) = stops[i + 1]
            if (t in p0..p1) {
                val f = if (p1 > p0) (t - p0) / (p1 - p0) else 0f
                return Rgba(
                    c0.r + (c1.r - c0.r) * f,
                    c0.g + (c1.g - c0.g) * f,
                    c0.b + (c1.b - c0.b) * f,
                    c0.a + (c1.a - c0.a) * f,
                )
            }
        }
        return stops.last().second
    }

    private fun fillRectWithAlpha(cs: PDPageContentStream, pdfX: Float, pdfY: Float, w: Float, h: Float, col: Rgba) {
        if (w <= 0f || h <= 0f) return
        cs.saveGraphicsState()
        applyAlpha(cs, col.a)
        cs.setNonStrokingColor(col.r, col.g, col.b)
        cs.addRect(pdfX, pdfY, w, h)
        cs.fill()
        cs.restoreGraphicsState()
    }

    // -----------------------------------------------------------------------
    // Shape Tree Traversal
    // -----------------------------------------------------------------------
    private fun renderTree(
        cs: PDPageContentStream,
        ctx: RenderContext,
        container: Element,
        gmap: GroupMap,
        skipPlaceholders: Boolean,
    ) {
        for (child in OfficeEngine.childElements(container)) {
            when (OfficeEngine.localName(child)) {
                "sp" -> if (!skipPlaceholders || !hasPlaceholder(child)) renderShape(cs, ctx, child, gmap, isConnector = false)
                "cxnSp" -> if (!skipPlaceholders || !hasPlaceholder(child)) renderShape(cs, ctx, child, gmap, isConnector = true)
                "pic" -> if (!skipPlaceholders || !hasPlaceholder(child)) renderPicture(cs, ctx, child, gmap)
                "graphicFrame" -> if (!skipPlaceholders || !hasPlaceholder(child)) renderGraphicFrame(cs, ctx, child, gmap)
                "grpSp" -> {
                    val grpSpPr = OfficeEngine.childElements(child, "grpSpPr").firstOrNull()
                    val xfrm = grpSpPr?.let { OfficeEngine.childElements(it, "xfrm").firstOrNull() }
                    renderTree(cs, ctx, child, gmap.composeChild(xfrm), skipPlaceholders)
                }
                "AlternateContent" -> {
                    val fallback = OfficeEngine.childElements(child, "Fallback").firstOrNull()
                    val choice = OfficeEngine.childElements(child, "Choice").firstOrNull()
                    val fallbackHasValidImg = fallback != null && findDescendant(fallback, "blip")?.let {
                        loadImage(ctx, getEmbedRelId(it)) != null
                    } == true
                    val picked = when {
                        fallbackHasValidImg -> fallback
                        choice != null -> choice
                        else -> fallback
                    }
                    if (picked != null) renderTree(cs, ctx, picked, gmap, skipPlaceholders)
                }
            }
        }
    }

    private fun getNvPr(el: Element): Element? {
        val nv = OfficeEngine.childElements(el, "nvSpPr").firstOrNull()
            ?: OfficeEngine.childElements(el, "nvCxnSpPr").firstOrNull()
            ?: OfficeEngine.childElements(el, "nvPicPr").firstOrNull()
            ?: OfficeEngine.childElements(el, "nvGraphicFramePr").firstOrNull()
            ?: return null
        return OfficeEngine.childElements(nv, "nvPr").firstOrNull()
    }

    private fun hasPlaceholder(el: Element): Boolean =
        getNvPr(el)?.let { OfficeEngine.childElements(it, "ph").isNotEmpty() } == true

    private fun findPlaceholderMatch(el: Element, ctx: RenderContext): PlaceholderMatch? {
        val ph = getNvPr(el)?.let { OfficeEngine.childElements(it, "ph").firstOrNull() } ?: return null
        val phType = ph.getAttribute("type")
        val phIdx = ph.getAttribute("idx")
        val effType = when {
            phType.isNotEmpty() -> phType
            phIdx.isNotEmpty() -> "body"
            else -> "body"
        }
        val layoutMatch = ctx.layoutRoot?.let { findSpTree(it) }?.let { findMatchingPhInTree(it, phType, phIdx) }
        val masterMatch = ctx.masterRoot?.let { findSpTree(it) }?.let { findMatchingPhInTree(it, phType, phIdx) }
        return PlaceholderMatch(layoutMatch, masterMatch, effType)
    }

    private fun findMatchingPhInTree(tree: Element, targetType: String, targetIdx: String): Element? {
        val sps = OfficeEngine.childElements(tree, "sp")
        if (targetIdx.isNotEmpty()) {
            sps.firstOrNull { sp ->
                getNvPr(sp)?.let { OfficeEngine.childElements(it, "ph").firstOrNull()?.getAttribute("idx") } == targetIdx
            }?.let { return it }
        }
        if (targetType.isNotEmpty()) {
            sps.firstOrNull { sp ->
                getNvPr(sp)?.let { OfficeEngine.childElements(it, "ph").firstOrNull()?.getAttribute("type") } == targetType
            }?.let { return it }
            val fallbackType = when (targetType) {
                "ctrTitle" -> "title"
                "subTitle", "obj" -> "body"
                else -> null
            }
            if (fallbackType != null) {
                sps.firstOrNull { sp ->
                    getNvPr(sp)?.let { OfficeEngine.childElements(it, "ph").firstOrNull()?.getAttribute("type") } == fallbackType
                }?.let { return it }
            }
        } else if (targetIdx.isNotEmpty()) {
            sps.firstOrNull { sp ->
                val t = getNvPr(sp)?.let { OfficeEngine.childElements(it, "ph").firstOrNull()?.getAttribute("type") }
                t == "body"
            }?.let { return it }
        }
        return null
    }

    private fun readDirectXfrm(container: Element?): BoxTransform? {
        if (container == null) return null
        val xfrm = OfficeEngine.childElements(container, "xfrm").firstOrNull() ?: return null
        val off = OfficeEngine.childElements(xfrm, "off").firstOrNull() ?: return null
        val ext = OfficeEngine.childElements(xfrm, "ext").firstOrNull() ?: return null
        val x = emuToPt(off.getAttribute("x").toLongOrNull() ?: 0L)
        val y = emuToPt(off.getAttribute("y").toLongOrNull() ?: 0L)
        val w = emuToPt(ext.getAttribute("cx").toLongOrNull() ?: 0L)
        val h = emuToPt(ext.getAttribute("cy").toLongOrNull() ?: 0L)
        val rot = (xfrm.getAttribute("rot").toFloatOrNull() ?: 0f) / 60000f
        val flipH = xfrm.getAttribute("flipH") == "1" || xfrm.getAttribute("flipH") == "true"
        val flipV = xfrm.getAttribute("flipV") == "1" || xfrm.getAttribute("flipV") == "true"
        return BoxTransform(x, y, w, h, rot, flipH, flipV)
    }

    private fun resolveShapeBox(el: Element, phMatch: PlaceholderMatch?, gmap: GroupMap): BoxTransform? {
        val spPr = OfficeEngine.childElements(el, "spPr").firstOrNull()
        val raw = readDirectXfrm(spPr)
            ?: readDirectXfrm(phMatch?.layoutSp?.let { OfficeEngine.childElements(it, "spPr").firstOrNull() })
            ?: readDirectXfrm(phMatch?.masterSp?.let { OfficeEngine.childElements(it, "spPr").firstOrNull() })
            ?: return null
        return gmap.map(raw)
    }

    // -----------------------------------------------------------------------
    // Shape & Connector Rendering
    // -----------------------------------------------------------------------
    private fun renderShape(
        cs: PDPageContentStream,
        ctx: RenderContext,
        sp: Element,
        gmap: GroupMap,
        isConnector: Boolean,
    ) {
        val phMatch = findPlaceholderMatch(sp, ctx)
        val box = resolveShapeBox(sp, phMatch, gmap) ?: return
        val spPr = OfficeEngine.childElements(sp, "spPr").firstOrNull()
        val lSpPr = phMatch?.layoutSp?.let { OfficeEngine.childElements(it, "spPr").firstOrNull() }
        val mSpPr = phMatch?.masterSp?.let { OfficeEngine.childElements(it, "spPr").firstOrNull() }
        val styleEl = OfficeEngine.childElements(sp, "style").firstOrNull()

        // Fill resolution
        val fillColor = resolveShapeFillColor(spPr, lSpPr, mSpPr, styleEl, ctx.theme)
        val gradFillEl = spPr?.let { OfficeEngine.childElements(it, "gradFill").firstOrNull() }
            ?: if (spPr == null || !hasExplicitFill(spPr)) {
                lSpPr?.let { OfficeEngine.childElements(it, "gradFill").firstOrNull() }
            } else null
        val blipFillEl = spPr?.let { OfficeEngine.childElements(it, "blipFill").firstOrNull() }
            ?: if (spPr == null || !hasExplicitFill(spPr)) {
                lSpPr?.let { OfficeEngine.childElements(it, "blipFill").firstOrNull() }
            } else null

        // Stroke resolution
        val stroke = resolveStroke(spPr, lSpPr, styleEl, ctx.theme)

        val custGeom = spPr?.let { OfficeEngine.childElements(it, "custGeom").firstOrNull() }
        val prstGeom = spPr?.let { OfficeEngine.childElements(it, "prstGeom").firstOrNull() }
            ?: lSpPr?.let { OfficeEngine.childElements(it, "prstGeom").firstOrNull() }
            ?: mSpPr?.let { OfficeEngine.childElements(it, "prstGeom").firstOrNull() }
        val prstName = prstGeom?.getAttribute("prst")?.takeIf { it.isNotEmpty() }
            ?: if (isConnector) "straightConnector1" else "rect"

        cs.saveGraphicsState()
        applyRotation(cs, box, ctx.pageH)

        // Blip fill (e.g., PowerPoint Fallback equation PNG or picture-filled shape)
        if (blipFillEl != null && box.w > 0f && box.h > 0f) {
            val rid = OfficeEngine.childElements(blipFillEl, "blip").firstOrNull()?.let { getEmbedRelId(it) }
            val img = loadImage(ctx, rid)
            if (img != null) {
                drawBlipInBox(cs, img, blipFillEl, box, ctx.pageH)
            }
        } else if (custGeom != null) {
            renderCustomGeom(cs, custGeom, box, ctx.pageH, fillColor, stroke)
        } else if (gradFillEl != null && box.w > 0f && box.h > 0f) {
            val stops = readGradientStops(gradFillEl, ctx.theme)
            if (stops.isNotEmpty()) {
                drawLinearGradientRect(cs, box.x, ctx.pageH - box.y - box.h, box.w, box.h, stops, gradFillEl)
            }
            if (stroke != null) renderPresetGeom(cs, prstName, prstGeom, box, ctx.pageH, null, stroke)
        } else if (fillColor != null || stroke != null) {
            renderPresetGeom(cs, prstName, prstGeom, box, ctx.pageH, fillColor, stroke)
        }

        // Rich text inside shape
        val txBody = OfficeEngine.childElements(sp, "txBody").firstOrNull()
        if (txBody != null && box.w > 1f && box.h > 1f) {
            val defaultDark = if (fillColor != null && fillColor.a > 0.5f) fillColor.luminance() < 0.40f else ctx.slideIsDark
            drawTextBody(
                cs = cs,
                ctx = ctx,
                txBody = txBody,
                box = box,
                phMatch = phMatch,
                tcPr = null,
                defaultTextColor = if (defaultDark) Rgba(1f, 1f, 1f) else Rgba(0.09f, 0.13f, 0.17f),
                isTableCell = false,
            )
        }

        cs.restoreGraphicsState()
    }

    private fun hasExplicitFill(spPr: Element): Boolean {
        for (c in OfficeEngine.childElements(spPr)) {
            when (OfficeEngine.localName(c)) {
                "noFill", "solidFill", "gradFill", "blipFill", "pattFill", "grpFill" -> return true
            }
        }
        return false
    }

    private fun resolveShapeFillColor(
        spPr: Element?,
        lSpPr: Element?,
        mSpPr: Element?,
        styleEl: Element?,
        theme: ThemePalette,
    ): Rgba? {
        if (spPr != null && hasExplicitFill(spPr)) {
            if (OfficeEngine.childElements(spPr, "noFill").isNotEmpty()) return null
            OfficeEngine.childElements(spPr, "solidFill").firstOrNull()?.let { return resolveColor(it, theme) }
            OfficeEngine.childElements(spPr, "gradFill").firstOrNull()?.let { grad ->
                val stops = readGradientStops(grad, theme)
                if (stops.isNotEmpty()) return stops[stops.size / 2].second
            }
            return null
        }
        if (styleEl != null) {
            val fillRef = OfficeEngine.childElements(styleEl, "fillRef").firstOrNull()
            val idx = fillRef?.getAttribute("idx")?.toIntOrNull() ?: 0
            if (idx > 0 && fillRef != null) return resolveColor(fillRef, theme)
        }
        if (lSpPr != null && hasExplicitFill(lSpPr)) {
            if (OfficeEngine.childElements(lSpPr, "noFill").isNotEmpty()) return null
            OfficeEngine.childElements(lSpPr, "solidFill").firstOrNull()?.let { return resolveColor(it, theme) }
        }
        if (mSpPr != null && hasExplicitFill(mSpPr)) {
            if (OfficeEngine.childElements(mSpPr, "noFill").isNotEmpty()) return null
            OfficeEngine.childElements(mSpPr, "solidFill").firstOrNull()?.let { return resolveColor(it, theme) }
        }
        return null
    }

    private fun resolveStroke(
        spPr: Element?,
        lSpPr: Element?,
        styleEl: Element?,
        theme: ThemePalette,
    ): StrokeSpec? {
        val lnEl = spPr?.let { OfficeEngine.childElements(it, "ln").firstOrNull() }
        if (lnEl != null) return parseLineElement(lnEl, theme)
        if (styleEl != null) {
            val lnRef = OfficeEngine.childElements(styleEl, "lnRef").firstOrNull()
            val idx = lnRef?.getAttribute("idx")?.toIntOrNull() ?: 0
            if (idx > 0 && lnRef != null) {
                val col = resolveColor(lnRef, theme) ?: return null
                return StrokeSpec(col, 0.75f, floatArrayOf(), null, null, 0, 1)
            }
        }
        return lSpPr?.let { OfficeEngine.childElements(it, "ln").firstOrNull() }?.let { parseLineElement(it, theme) }
    }

    private fun parseLineElement(ln: Element, theme: ThemePalette): StrokeSpec? {
        if (OfficeEngine.childElements(ln, "noFill").isNotEmpty()) return null
        val wAttr = ln.getAttribute("w").toLongOrNull()
        if (wAttr == 0L) return null
        val widthPt = if (wAttr != null) (wAttr / EMU_PER_PT).coerceAtLeast(0.3f) else 0.75f
        val solid = OfficeEngine.childElements(ln, "solidFill").firstOrNull()
        val color = if (solid != null) (resolveColor(solid, theme) ?: return null) else return null
        val dashVal = OfficeEngine.childElements(ln, "prstDash").firstOrNull()?.getAttribute("val").orEmpty()
        val dash = when (dashVal) {
            "dash", "sysDash" -> floatArrayOf(widthPt * 3.5f, widthPt * 2.2f)
            "lgDash" -> floatArrayOf(widthPt * 6f, widthPt * 2.5f)
            "dot", "sysDot" -> floatArrayOf(widthPt * 1.1f, widthPt * 1.8f)
            "dashDot", "lgDashDot" -> floatArrayOf(widthPt * 4f, widthPt * 2f, widthPt * 1f, widthPt * 2f)
            else -> floatArrayOf()
        }
        val headType = OfficeEngine.childElements(ln, "headEnd").firstOrNull()?.getAttribute("type")?.takeIf { it.isNotEmpty() && it != "none" }
        val tailType = OfficeEngine.childElements(ln, "tailEnd").firstOrNull()?.getAttribute("type")?.takeIf { it.isNotEmpty() && it != "none" }
        val cap = when (ln.getAttribute("cap")) {
            "rnd" -> 1
            "sq" -> 2
            else -> 0
        }
        val join = when {
            OfficeEngine.childElements(ln, "miter").isNotEmpty() -> 0
            OfficeEngine.childElements(ln, "bevel").isNotEmpty() -> 2
            else -> 1
        }
        return StrokeSpec(color, widthPt, dash, headType, tailType, cap, join)
    }

    private fun applyRotation(cs: PDPageContentStream, box: BoxTransform, pageH: Float) {
        if (abs(box.rotDeg) < 0.01f) return
        val cx = box.x + box.w / 2f
        val cy = pageH - (box.y + box.h / 2f)
        val rad = -box.rotDeg * PI / 180.0
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        // Translate to origin, rotate, translate back
        val m = Matrix(c, s, -s, c, cx - c * cx + s * cy, cy - s * cx - c * cy)
        cs.transform(m)
    }

    private fun applyStrokeStyle(cs: PDPageContentStream, stroke: StrokeSpec) {
        applyAlpha(cs, stroke.color.a)
        cs.setStrokingColor(stroke.color.r, stroke.color.g, stroke.color.b)
        cs.setLineWidth(stroke.widthPt)
        cs.setLineCapStyle(stroke.capStyle)
        cs.setLineJoinStyle(stroke.joinStyle)
        cs.setLineDashPattern(stroke.dash, 0f)
    }

    // -----------------------------------------------------------------------
    // Custom Geometry (<a:custGeom>) with Zero-Extent Wire Guard
    // -----------------------------------------------------------------------
    private fun renderCustomGeom(
        cs: PDPageContentStream,
        custGeom: Element,
        box: BoxTransform,
        pageH: Float,
        fillColor: Rgba?,
        stroke: StrokeSpec?,
    ) {
        val pathLst = OfficeEngine.childElements(custGeom, "pathLst").firstOrNull() ?: return
        for (path in OfficeEngine.childElements(pathLst, "path")) {
            val pathW = path.getAttribute("w").toDoubleOrNull()
            val pathH = path.getAttribute("h").toDoubleOrNull()
            val allowFill = path.getAttribute("fill") != "none"
            val allowStroke = path.getAttribute("stroke") != "false" && path.getAttribute("stroke") != "0"

            fun mapPt(rawX: Double, rawY: Double): Pair<Float, Float>? {
                var lx = if (pathW != null && pathW > 0.0) (rawX / pathW).toFloat() * box.w else emuToPt(rawX)
                var ly = if (pathH != null && pathH > 0.0) (rawY / pathH).toFloat() * box.h else emuToPt(rawY)
                if (box.flipH) lx = box.w - lx
                if (box.flipV) ly = box.h - ly
                val px = box.x + lx
                val py = pageH - (box.y + ly)
                if (!px.isFinite() || !py.isFinite()) return null
                return px to py
            }

            fun emitPath(): Boolean {
                var curX = 0f
                var curY = 0f
                var hasAny = false
                for (cmd in OfficeEngine.childElements(path)) {
                    when (OfficeEngine.localName(cmd)) {
                        "moveTo" -> {
                            val pt = OfficeEngine.childElements(cmd, "pt").firstOrNull() ?: continue
                            val m = mapPt(pt.getAttribute("x").toDoubleOrNull() ?: continue, pt.getAttribute("y").toDoubleOrNull() ?: continue) ?: continue
                            cs.moveTo(m.first, m.second)
                            curX = m.first; curY = m.second; hasAny = true
                        }
                        "lnTo" -> {
                            val pt = OfficeEngine.childElements(cmd, "pt").firstOrNull() ?: continue
                            val m = mapPt(pt.getAttribute("x").toDoubleOrNull() ?: continue, pt.getAttribute("y").toDoubleOrNull() ?: continue) ?: continue
                            if (!hasAny) { cs.moveTo(m.first, m.second); hasAny = true }
                            else cs.lineTo(m.first, m.second)
                            curX = m.first; curY = m.second
                        }
                        "cubicBezTo" -> {
                            val pts = OfficeEngine.childElements(cmd, "pt")
                            if (pts.size < 3) continue
                            val p1 = mapPt(pts[0].getAttribute("x").toDoubleOrNull() ?: continue, pts[0].getAttribute("y").toDoubleOrNull() ?: continue) ?: continue
                            val p2 = mapPt(pts[1].getAttribute("x").toDoubleOrNull() ?: continue, pts[1].getAttribute("y").toDoubleOrNull() ?: continue) ?: continue
                            val p3 = mapPt(pts[2].getAttribute("x").toDoubleOrNull() ?: continue, pts[2].getAttribute("y").toDoubleOrNull() ?: continue) ?: continue
                            if (!hasAny) { cs.moveTo(p1.first, p1.second); hasAny = true }
                            cs.curveTo(p1.first, p1.second, p2.first, p2.second, p3.first, p3.second)
                            curX = p3.first; curY = p3.second
                        }
                        "quadBezTo" -> {
                            val pts = OfficeEngine.childElements(cmd, "pt")
                            if (pts.size < 2) continue
                            val qp = mapPt(pts[0].getAttribute("x").toDoubleOrNull() ?: continue, pts[0].getAttribute("y").toDoubleOrNull() ?: continue) ?: continue
                            val ep = mapPt(pts[1].getAttribute("x").toDoubleOrNull() ?: continue, pts[1].getAttribute("y").toDoubleOrNull() ?: continue) ?: continue
                            val c1x = curX + (2f / 3f) * (qp.first - curX)
                            val c1y = curY + (2f / 3f) * (qp.second - curY)
                            val c2x = ep.first + (2f / 3f) * (qp.first - ep.first)
                            val c2y = ep.second + (2f / 3f) * (qp.second - ep.second)
                            cs.curveTo(c1x, c1y, c2x, c2y, ep.first, ep.second)
                            curX = ep.first; curY = ep.second
                        }
                        "arcTo" -> {
                            val wR = cmd.getAttribute("wR").toDoubleOrNull() ?: continue
                            val hR = cmd.getAttribute("hR").toDoubleOrNull() ?: continue
                            val stRad = (cmd.getAttribute("stAng").toDoubleOrNull() ?: 0.0) / 60000.0 * PI / 180.0
                            val swRad = (cmd.getAttribute("swAng").toDoubleOrNull() ?: 0.0) / 60000.0 * PI / 180.0
                            val rx = if (pathW != null && pathW > 0.0) (wR / pathW).toFloat() * box.w else emuToPt(wR)
                            val ry = if (pathH != null && pathH > 0.0) (hR / pathH).toFloat() * box.h else emuToPt(hR)
                            val cx = curX - rx * cos(stRad).toFloat()
                            val cy = curY + ry * sin(stRad).toFloat()
                            val segs = maxOf(6, (abs(swRad) / (PI / 12.0)).toInt())
                            for (i in 1..segs) {
                                val ang = stRad + swRad * i / segs
                                val ax = cx + rx * cos(ang).toFloat()
                                val ay = cy - ry * sin(ang).toFloat()
                                if (ax.isFinite() && ay.isFinite()) {
                                    cs.lineTo(ax, ay)
                                    curX = ax; curY = ay
                                }
                            }
                        }
                        "close" -> if (hasAny) cs.closePath()
                    }
                }
                return hasAny
            }

            if (fillColor != null && allowFill) {
                cs.saveGraphicsState()
                applyAlpha(cs, fillColor.a)
                cs.setNonStrokingColor(fillColor.r, fillColor.g, fillColor.b)
                if (emitPath()) cs.fill()
                cs.restoreGraphicsState()
            }
            if (stroke != null && allowStroke) {
                cs.saveGraphicsState()
                applyStrokeStyle(cs, stroke)
                if (emitPath()) cs.stroke()
                cs.restoreGraphicsState()
            }
        }
    }

    // -----------------------------------------------------------------------
    // Preset Geometries (<a:prstGeom>)
    // -----------------------------------------------------------------------
    private fun renderPresetGeom(
        cs: PDPageContentStream,
        prst: String,
        prstGeom: Element?,
        box: BoxTransform,
        pageH: Float,
        fillColor: Rgba?,
        stroke: StrokeSpec?,
    ) {
        val px = box.x
        val py = pageH - box.y - box.h
        val pw = box.w
        val ph = box.h

        // Connectors / Lines
        if (prst == "line" || prst == "straightConnector1" || prst == "bentConnector2" || prst == "bentConnector3" || prst == "curvedConnector3") {
            if (stroke == null) return
            val x0 = if (box.flipH) px + pw else px
            val y0 = if (box.flipV) py else py + ph
            val x1 = if (box.flipH) px else px + pw
            val y1 = if (box.flipV) py + ph else py
            cs.saveGraphicsState()
            applyStrokeStyle(cs, stroke)
            cs.moveTo(x0, y0)
            var prevX = x0; var prevY = y0
            var nextFromX = x1; var nextFromY = y1
            when (prst) {
                "bentConnector2" -> {
                    cs.lineTo(x1, y0)
                    cs.lineTo(x1, y1)
                    prevX = x1; prevY = y0
                    nextFromX = x1; nextFromY = y0
                }
                "bentConnector3" -> {
                    val adj1 = readAdjVal(prstGeom, "adj1", 50000f) / 100000f
                    val mx = x0 + (x1 - x0) * adj1
                    cs.lineTo(mx, y0)
                    cs.lineTo(mx, y1)
                    cs.lineTo(x1, y1)
                    prevX = mx; prevY = y1
                    nextFromX = mx; nextFromY = y0
                }
                "curvedConnector3" -> {
                    val mx = (x0 + x1) / 2f
                    cs.curveTo(mx, y0, mx, y1, x1, y1)
                    prevX = mx; prevY = y1
                    nextFromX = mx; nextFromY = y0
                }
                else -> cs.lineTo(x1, y1)
            }
            cs.stroke()
            if (stroke.headEnd != null) drawArrowHead(cs, nextFromX, nextFromY, x0, y0, stroke)
            if (stroke.tailEnd != null) drawArrowHead(cs, prevX, prevY, x1, y1, stroke)
            cs.restoreGraphicsState()
            return
        }

        fun emitShape() {
            when (prst) {
                "roundRect" -> {
                    val adj = readAdjVal(prstGeom, "adj", 16667f) / 100000f
                    val r = (adj * minOf(pw, ph)).coerceIn(0f, minOf(pw, ph) / 2f)
                    val k = BEZIER_CIRCLE * r
                    cs.moveTo(px + r, py + ph)
                    cs.lineTo(px + pw - r, py + ph)
                    cs.curveTo(px + pw - r + k, py + ph, px + pw, py + ph - r + k, px + pw, py + ph - r)
                    cs.lineTo(px + pw, py + r)
                    cs.curveTo(px + pw, py + r - k, px + pw - r + k, py, px + pw - r, py)
                    cs.lineTo(px + r, py)
                    cs.curveTo(px + r - k, py, px, py + r - k, px, py + r)
                    cs.lineTo(px, py + ph - r)
                    cs.curveTo(px, py + ph - r + k, px + r - k, py + ph, px + r, py + ph)
                    cs.closePath()
                }
                "ellipse" -> {
                    val rx = pw / 2f
                    val ry = ph / 2f
                    val cx = px + rx
                    val cy = py + ry
                    val kx = BEZIER_CIRCLE * rx
                    val ky = BEZIER_CIRCLE * ry
                    cs.moveTo(cx, cy + ry)
                    cs.curveTo(cx + kx, cy + ry, cx + rx, cy + ky, cx + rx, cy)
                    cs.curveTo(cx + rx, cy - ky, cx + kx, cy - ry, cx, cy - ry)
                    cs.curveTo(cx - kx, cy - ry, cx - rx, cy - ky, cx - rx, cy)
                    cs.curveTo(cx - rx, cy + ky, cx - kx, cy + ry, cx, cy + ry)
                    cs.closePath()
                }
                "triangle" -> {
                    cs.moveTo(px + pw / 2f, py + ph)
                    cs.lineTo(px + pw, py)
                    cs.lineTo(px, py)
                    cs.closePath()
                }
                "rtTriangle" -> {
                    cs.moveTo(px, py + ph)
                    cs.lineTo(px + pw, py)
                    cs.lineTo(px, py)
                    cs.closePath()
                }
                "diamond" -> {
                    cs.moveTo(px + pw / 2f, py + ph)
                    cs.lineTo(px + pw, py + ph / 2f)
                    cs.lineTo(px + pw / 2f, py)
                    cs.lineTo(px, py + ph / 2f)
                    cs.closePath()
                }
                "parallelogram" -> {
                    val sk = minOf(pw * 0.25f, ph * 0.35f)
                    cs.moveTo(px + sk, py + ph)
                    cs.lineTo(px + pw, py + ph)
                    cs.lineTo(px + pw - sk, py)
                    cs.lineTo(px, py)
                    cs.closePath()
                }
                "hexagon" -> {
                    val dx = minOf(pw * 0.25f, ph * 0.5f)
                    cs.moveTo(px + dx, py + ph)
                    cs.lineTo(px + pw - dx, py + ph)
                    cs.lineTo(px + pw, py + ph / 2f)
                    cs.lineTo(px + pw - dx, py)
                    cs.lineTo(px + dx, py)
                    cs.lineTo(px, py + ph / 2f)
                    cs.closePath()
                }
                "rightArrow" -> {
                    val hw = minOf(pw * 0.45f, ph * 0.6f)
                    val sy = ph * 0.25f
                    cs.moveTo(px, py + ph - sy)
                    cs.lineTo(px + pw - hw, py + ph - sy)
                    cs.lineTo(px + pw - hw, py + ph)
                    cs.lineTo(px + pw, py + ph / 2f)
                    cs.lineTo(px + pw - hw, py)
                    cs.lineTo(px + pw - hw, py + sy)
                    cs.lineTo(px, py + sy)
                    cs.closePath()
                }
                "leftArrow" -> {
                    val hw = minOf(pw * 0.45f, ph * 0.6f)
                    val sy = ph * 0.25f
                    cs.moveTo(px + pw, py + ph - sy)
                    cs.lineTo(px + hw, py + ph - sy)
                    cs.lineTo(px + hw, py + ph)
                    cs.lineTo(px, py + ph / 2f)
                    cs.lineTo(px + hw, py)
                    cs.lineTo(px + hw, py + sy)
                    cs.lineTo(px + pw, py + sy)
                    cs.closePath()
                }
                "rightBrace" -> {
                    val r = minOf(pw * 0.5f, ph * 0.14f)
                    val xm = px + pw * 0.5f
                    cs.moveTo(px, py + ph)
                    cs.curveTo(xm, py + ph, xm, py + ph - r, xm, py + ph - r)
                    cs.lineTo(xm, py + ph / 2f + r)
                    cs.curveTo(xm, py + ph / 2f, px + pw, py + ph / 2f, px + pw, py + ph / 2f)
                    cs.curveTo(xm, py + ph / 2f, xm, py + ph / 2f - r, xm, py + ph / 2f - r)
                    cs.lineTo(xm, py + r)
                    cs.curveTo(xm, py, px, py, px, py)
                }
                "leftBrace" -> {
                    val r = minOf(pw * 0.5f, ph * 0.14f)
                    val xm = px + pw * 0.5f
                    cs.moveTo(px + pw, py + ph)
                    cs.curveTo(xm, py + ph, xm, py + ph - r, xm, py + ph - r)
                    cs.lineTo(xm, py + ph / 2f + r)
                    cs.curveTo(xm, py + ph / 2f, px, py + ph / 2f, px, py + ph / 2f)
                    cs.curveTo(xm, py + ph / 2f, xm, py + ph / 2f - r, xm, py + ph / 2f - r)
                    cs.lineTo(xm, py + r)
                    cs.curveTo(xm, py, px + pw, py, px + pw, py)
                }
                else -> cs.addRect(px, py, pw, ph)
            }
        }

        val isOpenShape = prst == "rightBrace" || prst == "leftBrace"
        if (fillColor != null && !isOpenShape && pw > 0f && ph > 0f) {
            cs.saveGraphicsState()
            applyAlpha(cs, fillColor.a)
            cs.setNonStrokingColor(fillColor.r, fillColor.g, fillColor.b)
            emitShape()
            cs.fill()
            cs.restoreGraphicsState()
        }
        if (stroke != null) {
            cs.saveGraphicsState()
            applyStrokeStyle(cs, stroke)
            emitShape()
            cs.stroke()
            cs.restoreGraphicsState()
        }
    }

    private fun readAdjVal(prstGeom: Element?, name: String, defaultVal: Float): Float {
        if (prstGeom == null) return defaultVal
        val avLst = OfficeEngine.childElements(prstGeom, "avLst").firstOrNull() ?: return defaultVal
        val gd = OfficeEngine.childElements(avLst, "gd").firstOrNull { it.getAttribute("name") == name } ?: return defaultVal
        val fmla = gd.getAttribute("fmla")
        return fmla.removePrefix("val").trim().toFloatOrNull() ?: defaultVal
    }

    private fun drawArrowHead(
        cs: PDPageContentStream,
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
        stroke: StrokeSpec,
    ) {
        val dx = toX - fromX
        val dy = toY - fromY
        if (sqrt(dx * dx + dy * dy) < 0.01f) return
        val ang = atan2(dy, dx)
        val size = maxOf(5.5f, stroke.widthPt * 3.8f)
        val spread = 0.44f
        val x1 = toX - size * cos(ang - spread)
        val y1 = toY - size * sin(ang - spread)
        val x2 = toX - size * cos(ang + spread)
        val y2 = toY - size * sin(ang + spread)
        cs.saveGraphicsState()
        applyAlpha(cs, stroke.color.a)
        cs.setNonStrokingColor(stroke.color.r, stroke.color.g, stroke.color.b)
        cs.setLineDashPattern(floatArrayOf(), 0f)
        cs.moveTo(toX, toY)
        cs.lineTo(x1, y1)
        cs.lineTo(x2, y2)
        cs.closePath()
        cs.fill()
        cs.restoreGraphicsState()
    }

    // -----------------------------------------------------------------------
    // Pictures (<p:pic>)
    // -----------------------------------------------------------------------
    private fun renderPicture(cs: PDPageContentStream, ctx: RenderContext, pic: Element, gmap: GroupMap) {
        val phMatch = findPlaceholderMatch(pic, ctx)
        val box = resolveShapeBox(pic, phMatch, gmap) ?: return
        if (box.w <= 0f || box.h <= 0f) return
        val blipFill = OfficeEngine.childElements(pic, "blipFill").firstOrNull() ?: return
        val rid = OfficeEngine.childElements(blipFill, "blip").firstOrNull()?.let { getEmbedRelId(it) }
        val img = loadImage(ctx, rid) ?: return
        cs.saveGraphicsState()
        applyRotation(cs, box, ctx.pageH)
        drawBlipInBox(cs, img, blipFill, box, ctx.pageH)
        cs.restoreGraphicsState()
    }

    private fun drawBlipInBox(
        cs: PDPageContentStream,
        img: PDImageXObject,
        blipFill: Element,
        box: BoxTransform,
        pageH: Float,
    ) {
        val fillRect = OfficeEngine.childElements(blipFill, "stretch").firstOrNull()
            ?.let { OfficeEngine.childElements(it, "fillRect").firstOrNull() }
        val lOff = (fillRect?.getAttribute("l")?.toFloatOrNull() ?: 0f) / 100000f
        val tOff = (fillRect?.getAttribute("t")?.toFloatOrNull() ?: 0f) / 100000f
        val rOff = (fillRect?.getAttribute("r")?.toFloatOrNull() ?: 0f) / 100000f
        val bOff = (fillRect?.getAttribute("b")?.toFloatOrNull() ?: 0f) / 100000f
        val dx = box.x + lOff * box.w
        val dy = box.y + tOff * box.h
        val dw = box.w * (1f - lOff - rOff)
        val dh = box.h * (1f - tOff - bOff)
        if (dw <= 0f || dh <= 0f) return
        cs.drawImage(img, dx, pageH - dy - dh, dw, dh)
    }

    // -----------------------------------------------------------------------
    // Tables (<p:graphicFrame> -> <a:tbl>)
    // -----------------------------------------------------------------------
    private fun renderGraphicFrame(cs: PDPageContentStream, ctx: RenderContext, frame: Element, gmap: GroupMap) {
        val tbl = findDescendant(frame, "tbl") ?: return
        val xfrm = OfficeEngine.childElements(frame, "xfrm").firstOrNull() ?: return
        val off = OfficeEngine.childElements(xfrm, "off").firstOrNull() ?: return
        val ext = OfficeEngine.childElements(xfrm, "ext").firstOrNull() ?: return
        val rawBox = BoxTransform(
            emuToPt(off.getAttribute("x").toLongOrNull() ?: 0L),
            emuToPt(off.getAttribute("y").toLongOrNull() ?: 0L),
            emuToPt(ext.getAttribute("cx").toLongOrNull() ?: 0L),
            emuToPt(ext.getAttribute("cy").toLongOrNull() ?: 0L),
        )
        val box = gmap.map(rawBox)
        if (box.w <= 0f || box.h <= 0f) return

        val tblPr = OfficeEngine.childElements(tbl, "tblPr").firstOrNull()
        val firstRowStyle = tblPr?.getAttribute("firstRow") == "1" || tblPr?.getAttribute("firstRow") == "true"
        val bandRowStyle = tblPr?.getAttribute("bandRow") == "1" || tblPr?.getAttribute("bandRow") == "true"

        val gridCols = OfficeEngine.childElements(tbl, "tblGrid").firstOrNull()
            ?.let { OfficeEngine.childElements(it, "gridCol") }.orEmpty()
        val rows = OfficeEngine.childElements(tbl, "tr")
        if (rows.isEmpty()) return

        val nCols = if (gridCols.isNotEmpty()) gridCols.size else rows.maxOf { OfficeEngine.childElements(it, "tc").size }.coerceAtLeast(1)
        val colWidths = FloatArray(nCols) { c ->
            if (c < gridCols.size) emuToPt(gridCols[c].getAttribute("w").toLongOrNull() ?: 0L)
            else box.w / nCols
        }
        val sumW = colWidths.sum()
        if (sumW > 0f && abs(sumW - box.w) > 1f) {
            val scale = box.w / sumW
            for (i in colWidths.indices) colWidths[i] *= scale
        }

        val rowHeights = FloatArray(rows.size) { r ->
            val h = emuToPt(rows[r].getAttribute("h").toLongOrNull() ?: 0L)
            if (h > 0f) h else box.h / rows.size
        }

        val colStarts = FloatArray(nCols)
        var accX = box.x
        for (c in 0 until nCols) { colStarts[c] = accX; accX += colWidths[c] }
        val rowStarts = FloatArray(rows.size)
        var accY = box.y
        for (r in rows.indices) { rowStarts[r] = accY; accY += rowHeights[r] }

        // Check whether any cell defines explicit borders
        var hasAnyExplicitBorder = false
        for (tr in rows) {
            for (tc in OfficeEngine.childElements(tr, "tc")) {
                val tcPr = OfficeEngine.childElements(tc, "tcPr").firstOrNull() ?: continue
                if (listOf("lnL", "lnR", "lnT", "lnB").any { OfficeEngine.childElements(tcPr, it).isNotEmpty() }) {
                    hasAnyExplicitBorder = true
                    break
                }
            }
            if (hasAnyExplicitBorder) break
        }

        data class CellRenderInfo(
            val tc: Element,
            val tcPr: Element?,
            val cx: Float,
            val cy: Float,
            val cw: Float,
            val ch: Float,
            val fill: Rgba?,
        )

        val cellsToDraw = mutableListOf<CellRenderInfo>()
        rows.forEachIndexed { rIdx, tr ->
            val tcs = OfficeEngine.childElements(tr, "tc")
            tcs.forEachIndexed { cIdx, tc ->
                if (cIdx >= nCols) return@forEachIndexed
                if (tc.getAttribute("hMerge") == "1" || tc.getAttribute("vMerge") == "1") return@forEachIndexed
                val gridSpan = (tc.getAttribute("gridSpan").toIntOrNull() ?: 1).coerceAtLeast(1)
                val rowSpan = (tc.getAttribute("rowSpan").toIntOrNull() ?: 1).coerceAtLeast(1)
                val endC = (cIdx + gridSpan).coerceAtMost(nCols)
                val endR = (rIdx + rowSpan).coerceAtMost(rows.size)
                var cw = 0f
                for (cc in cIdx until endC) cw += colWidths[cc]
                var ch = 0f
                for (rr in rIdx until endR) ch += rowHeights[rr]

                val tcPr = OfficeEngine.childElements(tc, "tcPr").firstOrNull()
                val explicitSolid = tcPr?.let { OfficeEngine.childElements(it, "solidFill").firstOrNull() }
                val explicitNoFill = tcPr?.let { OfficeEngine.childElements(it, "noFill").isNotEmpty() } == true
                val fill = when {
                    explicitSolid != null -> resolveColor(explicitSolid, ctx.theme)
                    explicitNoFill -> null
                    firstRowStyle && rIdx == 0 -> ctx.theme.resolveScheme("accent1")
                    bandRowStyle && rIdx % 2 == 1 -> hexToRgba("F1F5F9")
                    else -> null
                }
                cellsToDraw += CellRenderInfo(tc, tcPr, colStarts[cIdx], rowStarts[rIdx], cw, ch, fill)
            }
        }

        // Pass 1: Fills & Text
        for (cell in cellsToDraw) {
            if (cell.fill != null) {
                fillRectWithAlpha(cs, cell.cx, ctx.pageH - cell.cy - cell.ch, cell.cw, cell.ch, cell.fill)
            }
            val txBody = OfficeEngine.childElements(cell.tc, "txBody").firstOrNull()
            if (txBody != null) {
                val defaultCol = when {
                    cell.fill != null && cell.fill.a > 0.4f && cell.fill.luminance() < 0.40f -> Rgba(1f, 1f, 1f)
                    firstRowStyle && cell.cy == box.y -> Rgba(1f, 1f, 1f)
                    else -> Rgba(0.09f, 0.13f, 0.17f)
                }
                drawTextBody(
                    cs = cs,
                    ctx = ctx,
                    txBody = txBody,
                    box = BoxTransform(cell.cx, cell.cy, cell.cw, cell.ch),
                    phMatch = null,
                    tcPr = cell.tcPr,
                    defaultTextColor = defaultCol,
                    isTableCell = true,
                )
            }
        }

        // Pass 2: Borders drawn on top so fills never obscure edges
        val fallbackBorder = StrokeSpec(hexToRgba("CBD5E1"), 0.5f, floatArrayOf(), null, null, 0, 0)
        for (cell in cellsToDraw) {
            val pdfX = cell.cx
            val pdfY = ctx.pageH - cell.cy - cell.ch
            val pdfTop = pdfY + cell.ch
            val pdfRight = pdfX + cell.cw
            if (!hasAnyExplicitBorder) {
                cs.saveGraphicsState()
                applyStrokeStyle(cs, fallbackBorder)
                cs.addRect(pdfX, pdfY, cell.cw, cell.ch)
                cs.stroke()
                cs.restoreGraphicsState()
            } else if (cell.tcPr != null) {
                drawBorderEdge(cs, cell.tcPr, "lnL", ctx.theme, pdfX, pdfY, pdfX, pdfTop)
                drawBorderEdge(cs, cell.tcPr, "lnR", ctx.theme, pdfRight, pdfY, pdfRight, pdfTop)
                drawBorderEdge(cs, cell.tcPr, "lnT", ctx.theme, pdfX, pdfTop, pdfRight, pdfTop)
                drawBorderEdge(cs, cell.tcPr, "lnB", ctx.theme, pdfX, pdfY, pdfRight, pdfY)
            }
        }
    }

    private fun drawBorderEdge(
        cs: PDPageContentStream,
        tcPr: Element,
        tag: String,
        theme: ThemePalette,
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
    ) {
        val ln = OfficeEngine.childElements(tcPr, tag).firstOrNull() ?: return
        val spec = parseLineElement(ln, theme) ?: return
        cs.saveGraphicsState()
        applyStrokeStyle(cs, spec)
        cs.moveTo(x0, y0)
        cs.lineTo(x1, y1)
        cs.stroke()
        cs.restoreGraphicsState()
    }

    // -----------------------------------------------------------------------
    // Rich Text Layout & Rendering (Zero Truncation, Full Cascade)
    // -----------------------------------------------------------------------
    private fun drawTextBody(
        cs: PDPageContentStream,
        ctx: RenderContext,
        txBody: Element,
        box: BoxTransform,
        phMatch: PlaceholderMatch?,
        tcPr: Element?,
        defaultTextColor: Rgba,
        isTableCell: Boolean,
    ) {
        val bodyPr = OfficeEngine.childElements(txBody, "bodyPr").firstOrNull()
        val lBodyPr = phMatch?.layoutSp?.let { OfficeEngine.childElements(it, "txBody").firstOrNull() }
            ?.let { OfficeEngine.childElements(it, "bodyPr").firstOrNull() }
        val mBodyPr = phMatch?.masterSp?.let { OfficeEngine.childElements(it, "txBody").firstOrNull() }
            ?.let { OfficeEngine.childElements(it, "bodyPr").firstOrNull() }

        fun bodyAttr(name: String): String? =
            bodyPr?.getAttribute(name)?.takeIf { it.isNotEmpty() }
                ?: lBodyPr?.getAttribute(name)?.takeIf { it.isNotEmpty() }
                ?: mBodyPr?.getAttribute(name)?.takeIf { it.isNotEmpty() }

        val wrap = bodyAttr("wrap") ?: "square"
        val lIns = tcPr?.getAttribute("marL")?.toLongOrNull()?.let { emuToPt(it) }
            ?: bodyAttr("lIns")?.toLongOrNull()?.let { emuToPt(it) }
            ?: if (isTableCell) 5.5f else 7.2f
        val rIns = tcPr?.getAttribute("marR")?.toLongOrNull()?.let { emuToPt(it) }
            ?: bodyAttr("rIns")?.toLongOrNull()?.let { emuToPt(it) }
            ?: if (isTableCell) 5.5f else 7.2f
        val tIns = tcPr?.getAttribute("marT")?.toLongOrNull()?.let { emuToPt(it) }
            ?: bodyAttr("tIns")?.toLongOrNull()?.let { emuToPt(it) }
            ?: if (isTableCell) 2.8f else 3.6f
        val bIns = tcPr?.getAttribute("marB")?.toLongOrNull()?.let { emuToPt(it) }
            ?: bodyAttr("bIns")?.toLongOrNull()?.let { emuToPt(it) }
            ?: if (isTableCell) 2.8f else 3.6f
        val anchor = tcPr?.getAttribute("anchor")?.takeIf { it.isNotEmpty() }
            ?: bodyAttr("anchor")
            ?: if (isTableCell) "ctr" else "t"

        val normAutofit = bodyPr?.let { OfficeEngine.childElements(it, "normAutofit").firstOrNull() }
        val explicitFontScale = normAutofit?.getAttribute("fontScale")?.toFloatOrNull()?.let { it / 100000f } ?: 1f

        val innerLeft = box.x + lIns
        val innerTop = box.y + tIns
        val innerW = (box.w - lIns - rIns).coerceAtLeast(1f)
        val innerH = (box.h - tIns - bIns).coerceAtLeast(1f)

        val spLstStyle = OfficeEngine.childElements(txBody, "lstStyle").firstOrNull()
        val lLstStyle = phMatch?.layoutSp?.let { OfficeEngine.childElements(it, "txBody").firstOrNull() }
            ?.let { OfficeEngine.childElements(it, "lstStyle").firstOrNull() }
        val mLstStyle = phMatch?.masterSp?.let { OfficeEngine.childElements(it, "txBody").firstOrNull() }
            ?.let { OfficeEngine.childElements(it, "lstStyle").firstOrNull() }
        val masterTxStyles = ctx.masterRoot?.let { OfficeEngine.childElements(it, "txStyles").firstOrNull() }
        val masterStyleBucket = if (phMatch != null && masterTxStyles != null) {
            when (phMatch.phType) {
                "title", "ctrTitle" -> OfficeEngine.childElements(masterTxStyles, "titleStyle").firstOrNull()
                "body", "subTitle", "obj" -> OfficeEngine.childElements(masterTxStyles, "bodyStyle").firstOrNull()
                else -> OfficeEngine.childElements(masterTxStyles, "otherStyle").firstOrNull()
            }
        } else null

        val pEls = OfficeEngine.childElements(txBody, "p")
        if (pEls.isEmpty()) return

        val paragraphs = pEls.map { pEl ->
            val pPr = OfficeEngine.childElements(pEl, "pPr").firstOrNull()
            val lvl = (pPr?.getAttribute("lvl")?.toIntOrNull() ?: 0).coerceIn(0, 8)
            val lvlTag = "lvl${lvl + 1}pPr"

            // Ordered cascade of pPr elements (highest priority first)
            val pPrChain = buildList<Element> {
                pPr?.let { add(it) }
                for (st in listOfNotNull(spLstStyle, lLstStyle, mLstStyle, masterStyleBucket)) {
                    OfficeEngine.childElements(st, lvlTag).firstOrNull()?.let { add(it) }
                    OfficeEngine.childElements(st, "defPPr").firstOrNull()?.let { add(it) }
                }
            }
            val rPrDefaults = pPrChain.mapNotNull { OfficeEngine.childElements(it, "defRPr").firstOrNull() }

            val algn = pPrChain.firstNotNullOfOrNull { it.getAttribute("algn").takeIf { v -> v.isNotEmpty() } } ?: "l"
            val marLPt = pPrChain.firstNotNullOfOrNull { it.getAttribute("marL").toLongOrNull()?.let { v -> emuToPt(v) } } ?: 0f
            val indentPt = pPrChain.firstNotNullOfOrNull { it.getAttribute("indent").toLongOrNull()?.let { v -> emuToPt(v) } } ?: 0f

            var lineSpcMult = 1.18f
            var lineSpcPts: Float? = null
            for (pe in pPrChain) {
                val ls = OfficeEngine.childElements(pe, "lnSpc").firstOrNull() ?: continue
                OfficeEngine.childElements(ls, "spcPct").firstOrNull()?.getAttribute("val")?.toFloatOrNull()?.let {
                    lineSpcMult = (it / 100000f * 1.12f).coerceAtLeast(0.95f)
                    break
                }
                OfficeEngine.childElements(ls, "spcPts").firstOrNull()?.getAttribute("val")?.toFloatOrNull()?.let {
                    lineSpcPts = it / 100f
                    break
                }
            }

            fun spacingPt(tag: String): Float {
                for (pe in pPrChain) {
                    val sp = OfficeEngine.childElements(pe, tag).firstOrNull() ?: continue
                    OfficeEngine.childElements(sp, "spcPts").firstOrNull()?.getAttribute("val")?.toFloatOrNull()?.let { return it / 100f }
                    OfficeEngine.childElements(sp, "spcPct").firstOrNull()?.getAttribute("val")?.toFloatOrNull()?.let { return (it / 100000f) * 14f }
                }
                return 0f
            }

            val spcBefPt = spacingPt("spcBef")
            val spcAftPt = spacingPt("spcAft")

            var bulletChar: String? = null
            for (pe in pPrChain) {
                if (OfficeEngine.childElements(pe, "buNone").isNotEmpty()) { bulletChar = null; break }
                val bc = OfficeEngine.childElements(pe, "buChar").firstOrNull()?.getAttribute("char")
                if (!bc.isNullOrEmpty()) { bulletChar = "$bc "; break }
                if (OfficeEngine.childElements(pe, "buAutoNum").isNotEmpty()) { bulletChar = "• "; break }
            }

            fun resolveRunProps(rPr: Element?): Triple<Float, Boolean, Rgba> {
                val all = if (rPr != null) listOf(rPr) + rPrDefaults else rPrDefaults
                val sz = all.firstNotNullOfOrNull { it.getAttribute("sz").toFloatOrNull()?.let { v -> v / 100f } }
                    ?: if (isTableCell) 12f else 18f
                val bold = all.firstNotNullOfOrNull { el ->
                    when (el.getAttribute("b")) {
                        "1", "true" -> true
                        "0", "false" -> false
                        else -> null
                    }
                } ?: false
                val col = all.firstNotNullOfOrNull { el ->
                    OfficeEngine.childElements(el, "solidFill").firstOrNull()?.let { resolveColor(it, ctx.theme) }
                } ?: defaultTextColor
                return Triple(sz, bold, col)
            }

            fun resolveRunTypeface(rPr: Element?): String? {
                val all = if (rPr != null) listOf(rPr) + rPrDefaults else rPrDefaults
                return all.firstNotNullOfOrNull { el ->
                    OfficeEngine.childElements(el, "latin").firstOrNull()?.getAttribute("typeface")?.takeIf { it.isNotEmpty() }
                }
            }

            val runs = mutableListOf<TextRunData>()
            var hasVisibleText = false
            for (ch in OfficeEngine.childElements(pEl)) {
                when (OfficeEngine.localName(ch)) {
                    "r" -> {
                        val rPr = OfficeEngine.childElements(ch, "rPr").firstOrNull()
                        if (rPr != null && OfficeEngine.childElements(rPr, "noFill").isNotEmpty()) continue
                        val txt = OfficeEngine.childElements(ch, "t").joinToString("") { it.textContent.orEmpty() }
                        if (txt.isEmpty()) continue
                        val (sz, bold, col) = resolveRunProps(rPr)
                        val tf = resolveRunTypeface(rPr)
                        val italic = rPr?.getAttribute("i") == "1" || rPr?.getAttribute("i") == "true"
                        val baseline = rPr?.getAttribute("baseline")?.toIntOrNull() ?: 0
                        if (txt.isNotBlank()) hasVisibleText = true
                        runs += TextRunData(txt, sz, bold, italic, col, tf, baseline)
                    }
                    "fld" -> {
                        val rPr = OfficeEngine.childElements(ch, "rPr").firstOrNull()
                        val fldType = ch.getAttribute("type")
                        var txt = OfficeEngine.childElements(ch, "t").joinToString("") { it.textContent.orEmpty() }
                        if (fldType.contains("slidenum", ignoreCase = true) || txt == "‹#›") txt = ctx.slideNumber.toString()
                        if (txt.isEmpty()) continue
                        val (sz, bold, col) = resolveRunProps(rPr)
                        val tf = resolveRunTypeface(rPr)
                        if (txt.isNotBlank()) hasVisibleText = true
                        runs += TextRunData(txt, sz, bold, false, col, tf, 0)
                    }
                    "br" -> {
                        val (sz, bold, col) = resolveRunProps(OfficeEngine.childElements(ch, "rPr").firstOrNull())
                        runs += TextRunData("", sz, bold, false, col, null, 0, isBreak = true)
                    }
                    "m" -> {
                        // Office math fallback (<a14:m><m:oMath>...)
                        val mathTxt = collectMathText(ch)
                        if (mathTxt.isNotEmpty()) {
                            val (sz, bold, col) = resolveRunProps(null)
                            if (mathTxt.isNotBlank()) hasVisibleText = true
                            runs += TextRunData(mathTxt, sz, bold, false, col, "serif", 0)
                        }
                    }
                }
            }

            val (defSz, _, _) = resolveRunProps(null)
            ParagraphData(
                runs = runs,
                algn = algn,
                lineSpcMult = lineSpcMult,
                lineSpcPts = lineSpcPts,
                spcBefPt = spcBefPt,
                spcAftPt = spcAftPt,
                marLPt = marLPt,
                indentPt = indentPt,
                firstLineBullet = if (hasVisibleText) bulletChar else null,
                defaultSizePt = defSz,
            )
        }

        if (paragraphs.all { it.runs.isEmpty() }) return

        // Layout + gentle autofit if explicit normAutofit or wrapped text overflows a non-tiny box
        var scale = explicitFontScale.coerceIn(0.50f, 1.0f)
        var lines = layoutParagraphs(paragraphs, ctx.fonts, innerW, wrap != "none", scale)
        var blockH = computeBlockHeight(lines)
        if ((normAutofit != null || (wrap != "none" && innerH > 36f)) && blockH > innerH * 1.14f) {
            var attempts = 0
            while (blockH > innerH * 1.04f && scale > 0.58f && attempts < 8) {
                scale = (scale * 0.90f).coerceAtLeast(0.58f)
                lines = layoutParagraphs(paragraphs, ctx.fonts, innerW, wrap != "none", scale)
                blockH = computeBlockHeight(lines)
                attempts++
            }
        }
        if (lines.isEmpty()) return

        val firstSz = lines.first().maxBaseSize
        val startCapTop = when (anchor) {
            "ctr" -> innerTop + (innerH - blockH) / 2f
            "b" -> innerTop + innerH - blockH
            else -> innerTop + 0.08f * firstSz
        }

        var curBaselineTop = startCapTop + 0.74f * firstSz
        lines.forEachIndexed { idx, line ->
            if (idx > 0) {
                val prev = lines[idx - 1]
                val step = line.lineSpcPts ?: (maxOf(prev.maxBaseSize, line.maxBaseSize) * line.lineSpcMult)
                curBaselineTop += step + prev.extraAftPt + line.extraBefPt
            }
            val lineW = line.totalWidth
            val startX = when (line.algn) {
                "ctr" -> innerLeft + (innerW - lineW) / 2f
                "r" -> innerLeft + innerW - lineW
                else -> innerLeft + line.indentLeftPt
            }
            var segX = startX
            for (seg in line.segments) {
                if (seg.safeText.isNotEmpty()) {
                    cs.saveGraphicsState()
                    applyAlpha(cs, seg.color.a)
                    cs.setNonStrokingColor(seg.color.r, seg.color.g, seg.color.b)
                    cs.beginText()
                    cs.setFont(seg.font, seg.drawSize)
                    cs.newLineAtOffset(segX, ctx.pageH - curBaselineTop + seg.yShiftPt)
                    cs.showText(seg.safeText)
                    cs.endText()
                    cs.restoreGraphicsState()
                }
                segX += seg.widthPt
            }
        }
    }

    private fun collectMathText(node: Node): String {
        val sb = StringBuilder()
        fun walk(n: Node) {
            if (n is Element && OfficeEngine.localName(n) == "t") {
                sb.append(n.textContent.orEmpty())
                return
            }
            var c = n.firstChild
            while (c != null) { walk(c); c = c.nextSibling }
        }
        walk(node)
        return sb.toString()
    }

    private fun layoutParagraphs(
        paragraphs: List<ParagraphData>,
        fonts: FontBank,
        innerW: Float,
        shouldWrap: Boolean,
        fontScale: Float,
    ): List<VisualLine> {
        val result = mutableListOf<VisualLine>()

        fun measure(text: String, font: PDType0Font, size: Float): Float =
            if (text.isEmpty()) 0f else try { font.getStringWidth(text) / 1000f * size } catch (_: Exception) { text.length * size * 0.55f }

        paragraphs.forEachIndexed { pIdx, para ->
            val pRuns = if (para.firstLineBullet != null && para.runs.isNotEmpty()) {
                val r0 = para.runs.first()
                listOf(r0.copy(text = para.firstLineBullet)) + para.runs
            } else para.runs

            val baseIndent = if (para.firstLineBullet != null) maxOf(0f, para.marLPt + para.indentPt) else maxOf(0f, para.marLPt)
            val contIndent = maxOf(0f, para.marLPt)

            if (pRuns.isEmpty()) {
                val sz = para.defaultSizePt * fontScale
                result += VisualLine(emptyList(), para.algn, baseIndent, sz, para.lineSpcMult, para.lineSpcPts?.times(fontScale), 0f, 0f)
                return@forEachIndexed
            }

            var curSegs = mutableListOf<LayoutSegment>()
            var curW = 0f
            var curMaxSz = para.defaultSizePt * fontScale
            var isFirstLineOfPara = true

            fun flushLine(isLastOfPara: Boolean) {
                // Trim trailing pure whitespace on wrapped lines
                while (curSegs.isNotEmpty() && curSegs.last().safeText.isBlank()) {
                    val last = curSegs.removeAt(curSegs.lastIndex)
                    curW -= last.widthPt
                }
                result += VisualLine(
                    segments = curSegs,
                    algn = para.algn,
                    indentLeftPt = if (isFirstLineOfPara) baseIndent else contIndent,
                    maxBaseSize = curMaxSz,
                    lineSpcMult = para.lineSpcMult,
                    lineSpcPts = para.lineSpcPts?.times(fontScale),
                    extraBefPt = if (isFirstLineOfPara && pIdx > 0) para.spcBefPt * fontScale else 0f,
                    extraAftPt = if (isLastOfPara) para.spcAftPt * fontScale else 0f,
                )
                curSegs = mutableListOf()
                curW = 0f
                curMaxSz = para.defaultSizePt * fontScale
                isFirstLineOfPara = false
            }

            fun availW(): Float = (innerW - (if (isFirstLineOfPara) baseIndent else contIndent)).coerceAtLeast(8f)

            for (run in pRuns) {
                if (run.isBreak) {
                    flushLine(isLastOfPara = false)
                    continue
                }
                val font = fonts.pick(run.typeface, run.bold)
                val baseSz = run.fontSizePt * fontScale
                val drawSz = if (run.baselinePct != 0) baseSz * 0.68f else baseSz
                val yShift = if (run.baselinePct != 0) (run.baselinePct / 100000f) * baseSz * 0.75f else 0f
                val safeRunText = OfficeEngine.sanitizeForFont(run.text, font)
                if (safeRunText.isEmpty()) continue

                if (!shouldWrap) {
                    val w = measure(safeRunText, font, drawSz)
                    curSegs += LayoutSegment(safeRunText, font, drawSz, baseSz, run.color, w, yShift)
                    curW += w
                    if (baseSz > curMaxSz) curMaxSz = baseSz
                } else {
                    // Split preserving whitespace tokens for exact cross-run word spacing
                    val tokens = Regex("\\S+|\\s+").findAll(safeRunText).map { it.value }.toList()
                    for (tok in tokens) {
                        val isWs = tok.isBlank()
                        if (isWs && curSegs.isEmpty()) continue
                        val tw = measure(tok, font, drawSz)
                        if (!isWs && curSegs.isNotEmpty() && curW + tw > availW() + 0.6f) {
                            flushLine(isLastOfPara = false)
                        }
                        if (!isWs && curSegs.isEmpty() && tw > availW() + 1f && tok.length > 1) {
                            // Split single extra-long word character by character
                            var chunk = StringBuilder()
                            var cw = 0f
                            for (ch in tok) {
                                val chS = ch.toString()
                                val chw = measure(chS, font, drawSz)
                                if (chunk.isNotEmpty() && cw + chw > availW()) {
                                    curSegs += LayoutSegment(chunk.toString(), font, drawSz, baseSz, run.color, cw, yShift)
                                    curW += cw
                                    if (baseSz > curMaxSz) curMaxSz = baseSz
                                    flushLine(isLastOfPara = false)
                                    chunk = StringBuilder(chS)
                                    cw = chw
                                } else {
                                    chunk.append(ch)
                                    cw += chw
                                }
                            }
                            if (chunk.isNotEmpty()) {
                                curSegs += LayoutSegment(chunk.toString(), font, drawSz, baseSz, run.color, cw, yShift)
                                curW += cw
                                if (baseSz > curMaxSz) curMaxSz = baseSz
                            }
                        } else {
                            curSegs += LayoutSegment(tok, font, drawSz, baseSz, run.color, tw, yShift)
                            curW += tw
                            if (baseSz > curMaxSz) curMaxSz = baseSz
                        }
                    }
                }
            }
            flushLine(isLastOfPara = true)
        }
        return result
    }

    private fun computeBlockHeight(lines: List<VisualLine>): Float {
        if (lines.isEmpty()) return 0f
        var h = 0.74f * lines.first().maxBaseSize + 0.14f * lines.last().maxBaseSize
        for (i in 1 until lines.size) {
            val prev = lines[i - 1]
            val cur = lines[i]
            val step = cur.lineSpcPts ?: (maxOf(prev.maxBaseSize, cur.maxBaseSize) * cur.lineSpcMult)
            h += step + prev.extraAftPt + cur.extraBefPt
        }
        return h
    }
}

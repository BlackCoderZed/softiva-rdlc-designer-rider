package dev.rdlc.visual

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.awt.geom.Rectangle2D
import java.io.StringReader
import java.io.StringWriter
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

enum class RdlcSection(val title: String) {
    PAGE_HEADER("Page Header"), BODY("Body"), PAGE_FOOTER("Page Footer")
}

data class RdlcField(val label: String, val expression: String, val dataset: String? = null) {
    override fun toString() = label
    fun standalone() = if (dataset == null) expression else "=First(${expression.drop(1)}, \"$dataset\")"
}

// Identity must stay stable while items are members of the selection set.
class RdlcItem internal constructor(
    internal val element: Element,
    val type: String,
    val section: RdlcSection,
    var sectionOffset: Double,
    val parent: RdlcItem? = null
) {
    var id: String
        get() = element.getAttribute("Name")
        set(value) = element.setAttribute("Name", value)
    val text = if (type == "TextBox") RdlcText(element) else null
    var table = if (element.localName == "Tablix") RdlcTable(element) else null
    val cells get() = table?.cells.orEmpty()
    val columnWidths get() = table?.widths.orEmpty()
    val rowHeights get() = table?.heights.orEmpty()
    val style get() = text?.style ?: baseStyle
    private val baseStyle = element.readStyle()
    var value: String
        get() = text?.value ?: element.text(if (type == "Subreport") "ReportName" else "Value").orEmpty()
        set(value) {
            when (type) {
                "TextBox" -> text!!.value = value
                "Subreport" -> element.put("ReportName", value)
                "Image" -> element.put("Value", value)
            }
        }
    val bounds = Rectangle2D.Double(
        element.measure("Left"), element.measure("Top") + sectionOffset,
        element.measure("Width").takeIf { it > 0 } ?: columnWidths.sum(),
        element.measure("Height").takeIf { it > 0 } ?: rowHeights.sum()
    )
    private var saved = localBounds()
    private fun localBounds() = Rectangle2D.Double(bounds.x, bounds.y - sectionOffset, bounds.width, bounds.height)
    val absoluteX: Double get() = bounds.x + (parent?.absoluteX ?: 0.0)
    val absoluteY: Double get() = bounds.y + (parent?.absoluteY ?: 0.0)
    fun absoluteBounds() = Rectangle2D.Double(absoluteX, absoluteY, bounds.width, bounds.height)
    fun flush() {
        val b = localBounds()
        if (b.x != saved.x) element.putSize("Left", b.x)
        if (kotlin.math.abs(b.y - saved.y) > 0.00001) element.putSize("Top", b.y)
        if (b.width != saved.width) {
            element.putSize("Width", b.width)
            table?.resize(true, b.width)
        }
        if (b.height != saved.height) {
            element.putSize("Height", b.height)
            table?.resize(false, b.height)
        }
        saved = b
    }
}

class RdlcModel {
    val items = mutableListOf<RdlcItem>()
    val data = linkedMapOf<String, List<RdlcField>>()
    val datasets = mutableListOf<String>()
    var reportWidth = 816.0
        private set
    var reportHeight = 1056.0
        private set
    var headerHeight = 0.0
        private set
    var footerHeight = 0.0
        private set
    val bodyOffset get() = headerHeight
    var footerOffset = 1056.0
        private set
    val designHeight get() = footerOffset + footerHeight
    val namespaceUri get() = document?.documentElement?.namespaceURI
    private var document: Document? = null
    internal val report get() = checkNotNull(document).documentElement
    private lateinit var root: Element
    private lateinit var body: Element
    private lateinit var page: Element
    private var declaration = ""
    var error: String? = null
        private set
    val valid get() = document != null && error == null
    val legacy get() = valid && root.legacy
    var sectionIndex = 0
        private set
    var sectionCount = 0
        private set

    fun load(xml: String, compact: Boolean = false, index: Int = 0) {
        items.clear()
        data.clear()
        datasets.clear()
        document = null
        error = null
        sectionCount = 0
        reportWidth = 816.0
        reportHeight = 1056.0
        headerHeight = 0.0
        footerHeight = 0.0
        footerOffset = reportHeight
        try {
            val factory = DocumentBuilderFactory.newDefaultInstance().apply {
                isNamespaceAware = true
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                setFeature("http://xml.org/sax/features/external-general-entities", false)
                setFeature("http://xml.org/sax/features/external-parameter-entities", false)
                setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
                setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
            }
            val source = xml.removePrefix("\uFEFF")
            declaration = Regex("""^<\?xml\s[^?]*\?>\s*""").find(source)?.value.orEmpty()
            val doc = factory.newDocumentBuilder().apply { setErrorHandler(DefaultHandler()) }
                .parse(InputSource(StringReader(source)))
            val report = doc.documentElement
            require(report.localName == "Report") { "Expected an RDLC Report element." }
            val sections = report.child("ReportSections")?.children("ReportSection")
            sectionCount = sections?.size ?: 1
            sectionIndex = index.coerceIn(0, (sectionCount - 1).coerceAtLeast(0))
            root = sections?.getOrNull(sectionIndex) ?: report
            body = requireNotNull(root.child("Body")) { "Report body is missing." }
            page = root.child("Page") ?: root
            document = doc
            val header = page.child("PageHeader")
            val footer = page.child("PageFooter")
            headerHeight = header?.measure("Height") ?: 0.0
            footerHeight = footer?.measure("Height") ?: 0.0
            val printable = page.measure("PageWidth") - page.measure("LeftMargin") - page.measure("RightMargin")
            reportWidth = listOf(root.measure("Width"), body.measure("Width"), printable, 816.0).first { it > 0 }
            reportHeight = page.measure("PageHeight").takeIf { it > 0 } ?: 1056.0
            loadItems(header, RdlcSection.PAGE_HEADER, 0.0)
            loadItems(body, RdlcSection.BODY, bodyOffset)
            val bodyHeight = maxOf(body.measure("Height"), items.filter { it.parent == null && it.section == RdlcSection.BODY }
                .maxOfOrNull { it.bounds.maxY - bodyOffset } ?: 0.0)
            footerOffset = maxOf(headerHeight + bodyHeight, if (compact) headerHeight + 24 else reportHeight - footerHeight)
            loadItems(footer, RdlcSection.PAGE_FOOTER, footerOffset)
            report.child("DataSets")?.children("DataSet")?.forEach { set ->
                val name = set.getAttribute("Name")
                datasets.add(name)
                data["DataSet · $name"] = set.child("Fields")?.children("Field").orEmpty().map {
                    val field = it.getAttribute("Name")
                    RdlcField(field, "=Fields!$field.Value", name)
                }
            }
            data["Parameters"] = report.child("ReportParameters")?.children("ReportParameter").orEmpty().map {
                val name = it.getAttribute("Name")
                RdlcField(name, "=Parameters!$name.Value")
            }
            data["Built-in Fields"] = listOf("PageNumber", "TotalPages", "ExecutionTime", "ReportName").map {
                RdlcField(it, "=Globals!$it")
            }
        } catch (e: Exception) {
            error = e.message ?: "Could not parse this report."
            document = null
            items.clear()
        }
    }

    private fun loadItems(container: Element?, section: RdlcSection, offset: Double, parent: RdlcItem? = null) {
        container?.child("ReportItems")?.children()?.forEach { el ->
            val type = when (el.localName) {
                "Textbox" -> "TextBox"
                "Tablix", "Table" -> "Table"
                "Rectangle", "Image", "Line", "Subreport", "Chart", "GaugePanel", "Map", "CustomReportItem" -> el.localName
                else -> return@forEach
            }
            val item = RdlcItem(el, type, section, offset, parent)
            items.add(item)
            if (type == "Rectangle") loadItems(el, section, 0.0, item)
        }
    }

    fun start(section: RdlcSection) = when (section) {
        RdlcSection.PAGE_HEADER -> 0.0
        RdlcSection.BODY -> bodyOffset
        RdlcSection.PAGE_FOOTER -> footerOffset
    }
    fun end(section: RdlcSection) = when (section) {
        RdlcSection.PAGE_HEADER -> bodyOffset
        RdlcSection.BODY -> footerOffset
        RdlcSection.PAGE_FOOTER -> designHeight
    }
    fun sectionAt(y: Double) = when {
        y < bodyOffset -> RdlcSection.PAGE_HEADER
        y >= footerOffset && footerHeight > 0 -> RdlcSection.PAGE_FOOTER
        else -> RdlcSection.BODY
    }

    internal fun band(section: RdlcSection) = when (section) {
        RdlcSection.BODY -> body
        else -> {
            val target = if (page === root && !legacy) root.ensure("Page").also { page = it } else page
            val key = if (section == RdlcSection.PAGE_HEADER) "PageHeader" else "PageFooter"
            target.child(key) ?: target.append(key).apply {
                put("PrintOnFirstPage","true")
                put("PrintOnLastPage","true")
            }
        }
    }

    fun resizeBand(section: RdlcSection, height: Double) {
        val minHeight = items.filter { it.section == section && it.parent == null }
            .maxOfOrNull { it.bounds.maxY - it.sectionOffset } ?: 0.0
        val size = maxOf(height, minHeight, 8.0)
        band(section).putSize("Height", size)
        when (section) {
            RdlcSection.PAGE_HEADER -> {
                footerOffset += size - headerHeight
                headerHeight = size
            }
            RdlcSection.BODY -> footerOffset = bodyOffset + size
            RdlcSection.PAGE_FOOTER -> footerHeight = size
        }
        items.filter { it.parent == null }.forEach {
            val offset = start(it.section)
            it.bounds.y += offset - it.sectionOffset
            it.sectionOffset = offset
        }
    }
    fun resizeWidth(width: Double) {
        reportWidth = maxOf(width, items.filter { it.parent == null }.maxOfOrNull { it.bounds.maxX } ?: 0.0, 8.0)
        root.putSize("Width", reportWidth)
    }
    fun maxX(item: RdlcItem) = item.parent?.bounds?.width ?: reportWidth
    fun maxY(item: RdlcItem) = item.parent?.bounds?.height ?: end(item.section)
    fun constrain(item: RdlcItem) {
        val b = item.bounds
        b.x = b.x.coerceIn(0.0, (maxX(item) - b.width).coerceAtLeast(0.0))
        b.y = b.y.coerceIn(item.sectionOffset, (maxY(item) - b.height).coerceAtLeast(item.sectionOffset))
    }

    private fun names(exclude: Element? = null): Set<String> {
        val nodes = document!!.getElementsByTagName("*")
        return buildSet {
            for (i in 0 until nodes.length) {
                val node = nodes.item(i) as Element
                if (node !== exclude && node.hasAttribute("Name")) add(node.getAttribute("Name").lowercase())
            }
        }
    }
    internal fun uniqueName(type: String): String {
        val taken = names()
        return generateSequence(1) { it + 1 }.map { "$type$it" }.first { it.lowercase() !in taken }
    }
    fun rename(item: RdlcItem, name: String): Boolean {
        if (name == item.id) return true
        if (!name.matches(Regex("""\p{L}[\p{L}\p{N}_]*""")) || name.lowercase() in names(item.element)) return false
        val old = item.id
        item.id = name
        if (old.isNotEmpty()) {
            val reference = Regex("""(?i)\bReportItems!\Q$old\E(?=\.)""")
            val nodes = document!!.getElementsByTagName("*")
            for (i in 0 until nodes.length) {
                val node = nodes.item(i) as Element
                if (node.namespaceURI != namespaceUri || node.childNodes.length != 1 || node.firstChild is Element) continue
                val raw = node.textContent
                if (node.localName in listOf("ToggleItem", "RepeatWith", "LinkToChild") && raw == old) node.textContent = name
                else if (raw.startsWith("=") && reference.containsMatchIn(raw)) node.textContent = reference.replace(raw, "ReportItems!$name")
            }
        }
        return true
    }
    internal fun paste(source: Element, section: RdlcSection, distance: Double): RdlcItem {
        val el = cloneItem(source, section, distance)
        val item = RdlcItem(el, when (el.localName) {
            "Textbox" -> "TextBox"
            "Tablix" -> "Table"
            else -> el.localName
        }, section, start(section))
        items.add(item)
        if (item.type == "Rectangle") loadItems(el, section, 0.0, item)
        if (item.bounds.maxX > reportWidth) resizeWidth(item.bounds.maxX)
        if (item.bounds.maxY > end(section)) resizeBand(section, item.bounds.maxY - item.sectionOffset)
        return item
    }

    fun remove(item: RdlcItem) {
        item.element.parentNode?.removeChild(item.element)
        items.removeAll { candidate -> generateSequence(candidate) { it.parent }.any { it === item } }
    }

    fun addItem(type: String, x: Double, y: Double, section: RdlcSection = RdlcSection.BODY,
                width: Double? = null, height: Double? = null): RdlcItem {
        require(valid)
        require(type in bodyTools || type in listOf("TextBox", "Line", "Rectangle", "Image"))
        require(type !in bodyTools || section == RdlcSection.BODY)
        require(type !in tabularTools || !legacy)
        val container = band(section).ensure("ReportItems")
        val name = uniqueName(type)
        val w = (width ?: when (type) { "Chart", "Map", "Matrix", "List", "Table" -> 288.0; "GaugePanel" -> 200.0; "Image" -> 96.0; else -> 120.0 }).coerceIn(1.0, reportWidth.coerceAtLeast(1.0))
        val h = height ?: when (type) { "Table", "Matrix" -> 48.0; "Chart", "Map", "GaugePanel" -> 144.0; "Line" -> 0.0; "Rectangle", "Image" -> 72.0; else -> 24.0 }
        val el = if (type == "TextBox") container.newTextbox(name, "Text") else
            container.append(if (type in tabularTools) "Tablix" else type).apply { setAttribute("Name", name) }
        when (type) {
            "Table" -> createTable(el, w, h)
            "Matrix", "List" -> createRegion(el, w, h, type == "Matrix")
            "Chart" -> createChart(el)
            "Map" -> el.append("MapViewport").put("MapCoordinateSystem", "Geographic")
            "GaugePanel" -> Meter.read(el).copy(source = datasets.firstOrNull().orEmpty()).write(el)
            "Image" -> {
                el.put("Source", "External")
                el.put("Value", "")
                el.put("Sizing", "FitProportional")
            }
            "Subreport" -> el.put("ReportName", "Subreport")
            "Line" -> if (legacy) el.ensure("Style").ensure("BorderStyle").put("Default", "Solid")
                else el.ensure("Style").ensure("Border").put("Style", "Solid")
        }
        if (y + h > end(section) - start(section)) resizeBand(section, y + h)
        el.putSize("Left", x.coerceIn(0.0, (reportWidth - w).coerceAtLeast(0.0)))
        el.putSize("Top", y.coerceAtLeast(0.0))
        el.putSize("Width", w)
        el.putSize("Height", h)
        return RdlcItem(el, if (type in tabularTools) "Table" else type, section, start(section)).also { items.add(it) }
    }

    fun toXml(): String? {
        val doc = document ?: return null
        items.forEach { it.flush() }
        val writer = StringWriter()
        // Keep existing whitespace nodes. Re-indenting the entire DOM grows blank lines on each edit.
        TransformerFactory.newDefaultInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes")
            setOutputProperty(OutputKeys.INDENT, "no")
        }.transform(DOMSource(doc), StreamResult(writer))
        return declaration + writer.toString().replace("\r\n", "\n")
    }

    companion object {
        private val measure = Regex("""([+-]?(?:\d+\.?\d*|\.\d+))\s*(in|cm|mm|pt|pc|px)?""", RegexOption.IGNORE_CASE)
        fun parseMeasure(text: String?): Double? {
            val match = measure.matchEntire(text?.trim() ?: return null) ?: return null
            val scale = when (match.groupValues[2].lowercase()) {
                "in" -> 96.0
                "cm" -> 96.0 / 2.54
                "mm" -> 96.0 / 25.4
                "pt" -> 96.0 / 72
                "pc" -> 16.0
                else -> 1.0
            }
            return (match.groupValues[1].toDouble() * scale).takeIf { it.isFinite() && it <= 1_000_000.0 }
        }
        fun measurePixels(text: String?) = parseMeasure(text) ?: 0.0
        fun pixelsToInches(pixels: Double) = String.format(java.util.Locale.ROOT, "%.3fin", pixels / 96.0)
    }
}

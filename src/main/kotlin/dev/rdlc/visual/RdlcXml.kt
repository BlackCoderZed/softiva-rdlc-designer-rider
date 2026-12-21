package dev.rdlc.visual

import org.w3c.dom.Element
import java.awt.Color

// Only follow report-definition children. Designer metadata may have the same local name.
internal fun Element.children(name: String? = null): List<Element> = buildList {
    var node = firstChild
    while (node != null) {
        if (node is Element && node.namespaceURI == namespaceURI && (name == null || node.localName == name)) add(node)
        node = node.nextSibling
    }
}

internal fun Element.child(name: String) = children(name).firstOrNull()
internal fun Element.text(name: String) = child(name)?.textContent
internal fun Element.measure(name: String) = RdlcModel.measurePixels(text(name))
internal fun Element.append(name: String): Element {
    val tag = prefix?.let { "$it:$name" } ?: name
    return ownerDocument.createElementNS(namespaceURI, tag).also { appendChild(it) }
}
internal fun Element.ensure(name: String) = child(name) ?: append(name)
internal fun Element.put(name: String, value: String) {
    val node = ensure(name)
    if (node.textContent != value) node.textContent = value
}
internal fun Element.putSize(name: String, pixels: Double) {
    if (child(name) == null || kotlin.math.abs(measure(name) - pixels) > 0.00001) {
        put(name, java.math.BigDecimal.valueOf(pixels / 96).setScale(6, java.math.RoundingMode.HALF_UP)
            .stripTrailingZeros().toPlainString() + "in")
    }
}
internal val Element.legacy get() = namespaceURI?.let { "/2005/" in it || "/2003/" in it } == true

internal fun Element.newTextbox(name: String, value: String): Element = append("Textbox").apply {
    setAttribute("Name", name)
    put("CanGrow", "true")
    if (legacy) put("Value", value)
    else append("Paragraphs").append("Paragraph").append("TextRuns").append("TextRun").put("Value", value)
}

data class RdlcStyle(
    val background: Color? = null,
    val border: Color? = null,
    val fontFamily: String? = null,
    val fontSize: Double? = null,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val textAlign: String = "Left",
    val verticalAlign: String = "Top",
    val color: Color = Color.BLACK,
    val underline: Boolean = false,
    val paddingLeft: Int = 2,
    val paddingRight: Int = 2,
    val paddingTop: Int = 1,
    val paddingBottom: Int = 1
)

private fun color(text: String?): Color? = when (val value = text?.trim()?.lowercase()) {
    null, "transparent" -> null
    "white" -> Color.WHITE
    "black" -> Color.BLACK
    "lightgrey", "lightgray" -> Color.LIGHT_GRAY
    "gray", "grey" -> Color.GRAY
    "darkgray", "darkgrey" -> Color.DARK_GRAY
    "red" -> Color.RED
    "blue" -> Color.BLUE
    "green" -> Color(0x008000)
    "yellow" -> Color.YELLOW
    "navy" -> Color(0x000080)
    "silver" -> Color(0xc0c0c0)
    "maroon" -> Color(0x800000)
    "orange" -> Color(0xffa500)
    else -> value.takeIf { it.startsWith('#') }?.drop(1)?.toIntOrNull(16)?.let(::Color)
}

internal fun Element.readStyle(): RdlcStyle {
    val box = child("Style")
    val paragraph = child("Paragraphs")?.child("Paragraph")
    val run = paragraph?.child("TextRuns")?.child("TextRun")?.child("Style")
    val border = box?.child("Border")
    fun font(key: String) = run?.text(key) ?: box?.text(key)
    fun padding(key: String, default: Int) = box?.text("Padding$key")?.let { RdlcModel.measurePixels(it).toInt() } ?: default
    return RdlcStyle(
        background = color(box?.text("BackgroundColor")),
        border = if (border?.text("Style").equals("None", true)) null
            else color(border?.text("Color") ?: box?.child("BorderColor")?.text("Default"))
                ?: if (border?.text("Style") != null) Color.BLACK else null,
        fontFamily = font("FontFamily"),
        fontSize = font("FontSize")?.let(RdlcModel::measurePixels)?.takeIf { it > 0 },
        bold = font("FontWeight").equals("Bold", true) || (font("FontWeight")?.toIntOrNull() ?: 0) >= 600,
        italic = font("FontStyle").equals("Italic", true),
        underline = font("TextDecoration").equals("Underline", true),
        color = color(font("Color")) ?: Color.BLACK,
        textAlign = paragraph?.child("Style")?.text("TextAlign") ?: box?.text("TextAlign") ?: "Left",
        verticalAlign = box?.text("VerticalAlign") ?: "Top",
        paddingLeft = padding("Left", 2), paddingRight = padding("Right", 2),
        paddingTop = padding("Top", 1), paddingBottom = padding("Bottom", 1)
    )
}

private val fieldPattern = Regex("""=Fields!(\w+)\.Value""", RegexOption.IGNORE_CASE)
private val paramPattern = Regex("""=Parameters!(\w+)\.Value""", RegexOption.IGNORE_CASE)
private val aggregatePattern = Regex("""=(First|Sum|Count|Avg|Min|Max)\(Fields!(\w+)\.Value(?:,\s*"[^"]*")?\)""", RegexOption.IGNORE_CASE)
private val globalPattern = Regex("""=Globals!(\w+)""", RegexOption.IGNORE_CASE)

internal fun designText(value: String): String {
    if (!value.startsWith("=")) return value
    val text = value.trim()
    fieldPattern.matchEntire(text)?.let { return "[${it.groupValues[1]}]" }
    paramPattern.matchEntire(text)?.let { return "[@${it.groupValues[1]}]" }
    aggregatePattern.matchEntire(text)?.let { return "[${it.groupValues[1]}(${it.groupValues[2]})]" }
    globalPattern.matchEntire(text)?.let { return "[&${it.groupValues[1]}]" }
    return "«Expr»"
}

// A textbox can contain multiple separately formatted runs. Never flatten them on save.
class RdlcText(internal val element: Element) {
    private val paragraphs = element.child("Paragraphs")?.children("Paragraph").orEmpty()
    private val groups = paragraphs.map { it.child("TextRuns")?.children("TextRun").orEmpty() }
    private var runs = groups.flatten().ifEmpty { listOf(element) }
    val editable get() = runs.size == 1 && paragraphs.size <= 1
    var style = element.readStyle()
        private set
    var value: String
        get() = if (editable) runs.first().text("Value").orEmpty() else join { it }
        set(value) {
            if (!editable) return
            val target = if (runs.first() === element && !element.legacy && element.child("Value") == null)
                element.ensure("Paragraphs").ensure("Paragraph").ensure("TextRuns").ensure("TextRun")
            else runs.first()
            target.put("Value", value)
            if (target !== runs.first()) runs = listOf(target)
        }
    private fun join(transform: (String) -> String) = groups.joinToString("\n") { group ->
        group.joinToString("") { transform(it.text("Value").orEmpty()) }
    }
    val display get() = if (editable) designText(value) else join(::designText)
    fun rawFormat() = runs.first().child("Style")?.text("Format").orEmpty()
    fun border(value: String) {
        val box = element.ensure("Style")
        if (element.legacy) box.ensure("BorderStyle").put("Default", value)
        else box.ensure("Border").put("Style", value)
        style = element.readStyle()
    }
    fun format(key: String, value: String) {
        val targets = when (key) {
            "BackgroundColor", "VerticalAlign" -> listOf(element)
            "TextAlign" -> paragraphs.ifEmpty { listOf(element) }
            else -> runs
        }
        targets.forEach { it.ensure("Style").put(key, value) }
        style = element.readStyle()
    }
}

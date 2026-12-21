package dev.rdlc.visual

import dev.rdlc.visual.RdlcCanvas.Companion.PAGE_X
import dev.rdlc.visual.RdlcCanvas.Companion.PAGE_Y
import java.awt.*
import java.awt.geom.Rectangle2D
import kotlin.math.roundToInt

internal class RdlcPainter(private val canvas: RdlcCanvas) {
    private val model get() = canvas.model
    private val zoom get() = canvas.zoom
    private val images = java.util.WeakHashMap<RdlcItem, Pair<String, java.awt.image.BufferedImage?>>()
    private val accent = Color(0x0877C9)
    private val edge = Color(0xADB5BE)

    fun paint(g: Graphics2D, marquee: Rectangle2D?) {
        if (!model.valid) return
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        if (canvas.preview) {
            g.scale(zoom, zoom)
            g.color = Color.WHITE
            g.fill(Rectangle2D.Double(0.0,0.0,model.reportWidth,model.designHeight))
            paintItems(g)
            return
        }
        g.translate(PAGE_X, PAGE_Y)
        val w = (model.reportWidth * zoom).roundToInt()
        val h = (model.designHeight * zoom).roundToInt()
        g.color = Color(0, 0, 0, 40)
        g.fillRect(4, 4, w, h)
        g.color = Color.WHITE
        g.fillRect(0, 0, w, h)
        g.color = Color(0xEFF2F5)
        g.fillRect(-22, -24, w+22, 24)
        g.fillRect(-22, 0, 22, h)
        g.color = Color(0x5B6572)
        g.font = Font(Font.DIALOG, Font.PLAIN, 10)
        val step = 12 * zoom
        for (i in 0..(w / step).toInt()) {
            val x = (i * step).roundToInt()
            g.drawLine(x, if (i % 8 == 0) -10 else -4, x, 0)
            if (i % 8 == 0) g.drawString((i / 8).toString(), x+2, -11)
        }
        for (i in 0..(h / step).toInt()) {
            val y = (i * step).roundToInt()
            g.drawLine(if (i % 8 == 0) -7 else -3, y, 0, y)
            if (i % 8 == 0) g.drawString((i / 8).toString(), -21, y+10)
        }
        for (section in RdlcSection.entries) {
            val y = (model.start(section) * zoom).roundToInt()
            if (model.end(section) <= model.start(section)) continue
            g.color = canvas.foreground
            g.drawString(section.title, -PAGE_X + 4, y + 12)
            g.color = edge
            g.drawLine(-22, y, w, y)
        }
        g.drawRect(0, 0, w, h)
        g.scale(zoom, zoom)
        if (canvas.grid) {
            val clip = g.clipBounds ?: Rectangle(0, 0, w, h)
            g.color = Color(0xCCD5DF)
            val spacing = if (zoom < .7) 12 else 6
            for (x in maxOf(0, clip.x / spacing * spacing)..minOf(model.reportWidth.toInt(), clip.x + clip.width) step spacing)
                for (y in maxOf(0, clip.y / spacing * spacing)..minOf(model.designHeight.toInt(), clip.y + clip.height) step spacing)
                    g.fillRect(x, y, 1, 1)
        }
        paintItems(g)
        g.stroke = BasicStroke((1.5 / zoom).toFloat())
        canvas.selectedItems.forEach { item ->
            g.color = accent
            val b = item.absoluteBounds()
            g.draw(b)
            if (item === canvas.selected) {
                item.table?.layout(b)?.get(canvas.cell)?.let {
                    g.color = Color(8, 119, 201, 30)
                    g.fill(it)
                    g.color = accent
                    g.draw(it)
                }
                canvas.handles(item).values.forEach {
                    g.color = Color.WHITE
                    g.fill(it)
                    g.color = accent
                    g.draw(it)
                }
            }
        }
        if (marquee != null) {
            g.color = Color(8, 119, 201, 30)
            g.fill(marquee)
            g.color = accent
            g.draw(marquee)
        }
    }

    private fun paintItems(g: Graphics2D) {
        model.items.forEach { item ->
            if (canvas.preview && item.element.child("Visibility")?.text("Hidden") == "true") return@forEach
            val b = item.absoluteBounds()
            val bounds = b.bounds
            val layer = g.create() as Graphics2D
            layer.stroke = BasicStroke((1 / zoom).toFloat())
            when (item.type) {
                "Line" -> {
                    layer.color = item.style.border ?: Color.BLACK
                    layer.draw(java.awt.geom.Line2D.Double(b.x, b.y, b.maxX, b.maxY))
                }
                "Map", "GaugePanel" -> {
                    layer.clip(b)
                    val visual = layer.create() as Graphics2D
                    visual.translate(bounds.x,bounds.y)
                    runCatching { VisualPainter.paint(visual,item.element,bounds.width,bounds.height) }.onFailure {
                        drawPlaceholder(layer,item,bounds,Color(0xF7F8FA),item.type)
                    }
                    visual.dispose()
                }
                "Chart", "Image", "Subreport", "CustomReportItem" -> {
                    layer.clip(b)
                    val image = if (item.type == "Image" && item.element.text("Source") == "Embedded") {
                        if (images[item]?.first != item.value) images[item] = item.value to model.image(item.value)
                        images[item]?.second
                    } else null
                    if (image == null) drawPlaceholder(layer, item, bounds, Color(0xF7F8FA), item.type)
                    else {
                        val sizing = item.element.text("Sizing")
                        val scale = if (sizing == "Clip") 1.0 else minOf(b.width / image.width, b.height / image.height)
                        val width = if (sizing == "Fit") bounds.width else (image.width * scale).roundToInt()
                        val height = if (sizing == "Fit") bounds.height else (image.height * scale).roundToInt()
                        layer.drawImage(image, bounds.x, bounds.y, width, height, null)
                    }
                }
                else -> {
                    val cells = item.table?.layout(b).orEmpty()
                    if (cells.isEmpty()) {
                        paintBox(layer, b, if (canvas.preview && item.text != null) item.value else item.text?.display ?: if (item.type == "Table") item.id else "", item.style)
                    } else cells.forEach { (cell, rect) ->
                        paintBox(layer, rect, if (canvas.preview) cell.value else cell.text?.display.orEmpty(), cell.style, true)
                    }
                }
            }
            layer.dispose()
        }
    }

    private fun paintBox(g: Graphics2D, b: Rectangle2D, value: String, style: RdlcStyle, cell: Boolean = false) {
        style.background?.let { g.color = it; g.fill(b) }
        val old = g.stroke
        if (!cell && style.border == null) g.stroke = BasicStroke((1 / zoom).toFloat(), BasicStroke.CAP_BUTT,
            BasicStroke.JOIN_MITER, 10f, floatArrayOf(2f, 2f), 0f)
        g.color = style.border ?: edge
        if (!canvas.preview || style.border != null) g.draw(b)
        g.stroke = old
        if (value.isNotEmpty()) drawStyledText(g, value, b.bounds, style)
    }

    private fun drawPlaceholder(g: Graphics2D, item: RdlcItem, bounds: Rectangle, fill: Color, label: String) {
        g.color = fill
        g.fill(bounds)
        val cx = bounds.x + bounds.width / 2
        val cy = bounds.y + bounds.height / 2
        g.color = Color(150, 155, 163)
        if (label == "Image") {
            val size = minOf(bounds.width, bounds.height, 30)
            g.drawRect(cx - size / 2, cy - size / 2, size, size)
            g.drawLine(cx - size / 2, cy + size / 2, cx + size / 2, cy - size / 2)
        } else if (label == "Chart") {
            g.drawLine(bounds.x + 8, bounds.y + bounds.height - 8, bounds.x + 8, bounds.y + 8)
            g.drawLine(bounds.x + 8, bounds.y + bounds.height - 8, bounds.x + bounds.width - 8, bounds.y + bounds.height - 8)
            g.drawLine(bounds.x + 12, bounds.y + bounds.height - 14, bounds.x + bounds.width / 2, bounds.y + bounds.height / 2)
            g.drawLine(bounds.x + bounds.width / 2, bounds.y + bounds.height / 2, bounds.x + bounds.width - 12, bounds.y + 12)
        }
        drawStyledText(g, designText(item.value).ifBlank { label }, bounds, item.style)
    }

    private fun drawStyledText(g: Graphics2D, rawText: String, bounds: Rectangle, style: RdlcStyle) {
        val fontStyle = (if (style.bold) Font.BOLD else Font.PLAIN) or (if (style.italic) Font.ITALIC else Font.PLAIN)
        val fontSize = (style.fontSize ?: 12.0).toInt().coerceIn(1, 500)
        g.font = Font(style.fontFamily ?: Font.DIALOG, fontStyle, fontSize)
        g.color = style.color
        val textX = bounds.x + style.paddingLeft
        val textY = bounds.y + style.paddingTop
        val textWidth = (bounds.width - style.paddingLeft - style.paddingRight).coerceAtLeast(1)
        val textHeight = (bounds.height - style.paddingTop - style.paddingBottom).coerceAtLeast(1)
        val oldClip = g.clip
        g.clip(Rectangle(textX, textY, textWidth, textHeight))
        val metrics = g.fontMetrics
        val lines = rawText.lines().flatMap { wrapText(it, metrics, textWidth) }
        val lineHeight = metrics.height
        val visibleLines = (textHeight / lineHeight).coerceAtLeast(1).coerceAtMost(lines.size)
        val verticalStart = when (style.verticalAlign.lowercase()) {
            "middle" -> textY + (textHeight - visibleLines * lineHeight) / 2 + metrics.ascent
            "bottom" -> textY + textHeight - visibleLines * lineHeight + metrics.ascent
            else -> textY + metrics.ascent
        }
        lines.take(visibleLines).forEachIndexed { index, line ->
            val lineX = when (style.textAlign.lowercase()) {
                "center" -> bounds.x + (bounds.width - metrics.stringWidth(line)) / 2
                "right" -> bounds.x + bounds.width - style.paddingRight - metrics.stringWidth(line)
                else -> textX
            }
            val baseline = verticalStart + index * lineHeight
            g.drawString(line, lineX, baseline)
            if (style.underline) g.drawLine(lineX, baseline + 1, lineX + metrics.stringWidth(line), baseline + 1)
        }
        g.clip = oldClip
    }

    private fun wrapText(text: String, metrics: FontMetrics, width: Int): List<String> {
        if (text.isBlank()) return listOf("")
        val result = mutableListOf<String>()
        var line = StringBuilder()
        text.split(Regex("\\s+")).forEach { word ->
            val candidate = if (line.isEmpty()) word else "$line $word"
            if (metrics.stringWidth(candidate) <= width) {
                line = StringBuilder(candidate)
            } else {
                if (line.isNotEmpty()) result.add(line.toString())
                if (metrics.stringWidth(word) <= width) {
                    line = StringBuilder(word)
                } else {
                    var part = StringBuilder()
                    word.forEach { character ->
                        if (metrics.stringWidth("$part$character") > width && part.isNotEmpty()) {
                            result.add(part.toString())
                            part = StringBuilder()
                        }
                        part.append(character)
                    }
                    line = part
                }
            }
        }
        if (line.isNotEmpty()) result.add(line.toString())
        return result.ifEmpty { listOf("") }
    }

}

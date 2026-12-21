package dev.rdlc.visual

import org.w3c.dom.Element
import java.awt.geom.Rectangle2D

class RdlcCell internal constructor(val row: Int, val column: Int, internal val element: Element) {
    private val contents = element.child("CellContents")
    val columnSpan = contents?.text("ColSpan")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
    val rowSpan = contents?.text("RowSpan")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
    val text = contents?.child("Textbox")?.let(::RdlcText)
    val style get() = text?.style ?: RdlcStyle()
    var value: String
        get() = text?.value.orEmpty()
        set(value) { text?.value = value }
}

class RdlcTable internal constructor(private val element: Element) {
    private val body = element.child("TablixBody")
    private val columns = body?.child("TablixColumns")?.children("TablixColumn").orEmpty()
    private val rows = body?.child("TablixRows")?.children("TablixRow").orEmpty()
    val widths = columns.map { it.measure("Width").coerceAtLeast(1.0) }.toMutableList()
    val heights = rows.map { it.measure("Height").coerceAtLeast(1.0) }.toMutableList()
    val cells = rows.mapIndexed { r, row ->
        row.child("TablixCells")?.children("TablixCell").orEmpty().mapIndexed { c, el -> RdlcCell(r, c, el) }
    }
    var dataset: String
        get() = element.text("DataSetName").orEmpty()
        set(value) = element.put("DataSetName", value)

    private fun members(horizontal: Boolean) = element.child(if (horizontal) "TablixColumnHierarchy" else "TablixRowHierarchy")
        ?.child("TablixMembers")?.children("TablixMember").orEmpty()

    fun groups(horizontal: Boolean): List<String> {
        fun groupNames(member: Element): List<String> =
            listOfNotNull(member.child("Group")?.getAttribute("Name")) +
                member.child("TablixMembers")?.children("TablixMember").orEmpty().flatMap(::groupNames)
        return members(horizontal).flatMap(::groupNames)
    }

    // Cumulative edges keep the paint and hit-test rectangles identical even at fractional zoom.
    fun layout(bounds: Rectangle2D): Map<RdlcCell, Rectangle2D.Double> {
        if (widths.isEmpty() || heights.isEmpty()) return emptyMap()
        fun edges(sizes: List<Double>, origin: Double, size: Double): List<Double> {
            val scale = size / sizes.sum()
            return sizes.runningFold(origin) { edge, value -> edge + scale * value }
        }
        val xs = edges(widths, bounds.x, bounds.width)
        val ys = edges(heights, bounds.y, bounds.height)
        val covered = IntArray(widths.size)
        return buildMap {
            cells.forEachIndexed { r, row ->
                row.take(widths.size).forEachIndexed { c, cell ->
                    if (covered[c] <= r) {
                        val right = c + minOf(cell.columnSpan, widths.size - c)
                        val bottom = r + minOf(cell.rowSpan, heights.size - r)
                        put(cell, Rectangle2D.Double(xs[c], ys[r], xs[right] - xs[c], ys[bottom] - ys[r]))
                        for (i in c until right) covered[i] = bottom
                    }
                }
            }
        }
    }

    fun resize(horizontal: Boolean, total: Double) {
        val sizes = if (horizontal) widths else heights
        val nodes = if (horizontal) columns else rows
        if (sizes.isEmpty() || total <= 0) return
        val ratio = total / sizes.sum()
        sizes.indices.forEach { i ->
            sizes[i] *= ratio
            nodes[i].putSize(if (horizontal) "Width" else "Height", sizes[i])
        }
    }

    fun setSize(horizontal: Boolean, index: Int, size: Double): Double {
        val sizes = if (horizontal) widths else heights
        val nodes = if (horizontal) columns else rows
        sizes[index] = size
        nodes[index].putSize(if (horizontal) "Width" else "Height", size)
        return sizes.sum()
    }

    fun canChange(horizontal: Boolean, index: Int, delete: Boolean): Boolean {
        val axis = members(horizontal)
        if (axis.size != (if (horizontal) widths.size else heights.size) || index !in axis.indices) return false
        if (axis.any { it.child("TablixMembers") != null || it.child("TablixHeader") != null }) return false
        if (delete && (axis.size == 1 || axis[index].child("Group") != null)) return false
        return cells.all { row -> row.size == widths.size && row.all { it.columnSpan == 1 && it.rowSpan == 1 } }
    }

    // Called as one action. Reparse the table after the DOM and its hierarchy have both changed.
    internal fun change(model: RdlcModel, horizontal: Boolean, index: Int, delete: Boolean) {
        require(canChange(horizontal, index, delete))
        fun modify(node: Element, init: Element.() -> Unit = {}) {
            val parent = node.parentNode as Element
            if (delete) parent.removeChild(node)
            else {
                val next = node.nextSibling
                val added = parent.append(node.localName)
                parent.insertBefore(added, next)
                added.init()
            }
        }
        modify(members(horizontal)[index])
        if (horizontal) {
            modify(columns[index]) { putSize("Width", widths[index]) }
            cells.forEach { row -> modify(row[index].element) { model.fillCell(this, "") } }
        } else {
            modify(rows[index]) {
                putSize("Height", heights[index])
                val row = append("TablixCells")
                repeat(widths.size) { model.fillCell(row.append("TablixCell"), "") }
            }
        }
        val sizes = if (horizontal) widths else heights
        element.putSize(if (horizontal) "Width" else "Height", sizes.sum() + sizes[index] * (if (delete) -1 else 1))
    }
}

private fun RdlcModel.fillCell(cell: Element, value: String) {
    val textbox = cell.append("CellContents").newTextbox(uniqueName("Textbox"), value)
    textbox.ensure("Style").ensure("Border").put("Style", "Solid")
}

internal fun RdlcModel.createTable(element: Element, width: Double, height: Double) {
    val body = element.append("TablixBody")
    val columns = body.append("TablixColumns")
    repeat(3) { columns.append("TablixColumn").putSize("Width", width / 3) }
    val rows = body.append("TablixRows")
    repeat(2) { r ->
        val row = rows.append("TablixRow")
        row.putSize("Height", height / 2)
        val cells = row.append("TablixCells")
        repeat(3) { c -> fillCell(cells.append("TablixCell"), if (r == 0) "Column ${c + 1}" else "") }
    }
    val columnsHierarchy = element.append("TablixColumnHierarchy").append("TablixMembers")
    repeat(3) { columnsHierarchy.append("TablixMember") }
    val rowHierarchy = element.append("TablixRowHierarchy").append("TablixMembers")
    rowHierarchy.append("TablixMember").apply { put("KeepWithGroup", "After"); put("RepeatOnNewPage", "true") }
    rowHierarchy.append("TablixMember").append("Group").setAttribute("Name", uniqueName("Details"))
    datasets.firstOrNull()?.let { element.put("DataSetName", it) }
}

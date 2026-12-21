package dev.rdlc.visual

import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Graphics2D
import java.awt.print.Printable
import java.awt.print.PrinterJob
import javax.swing.*
import javax.swing.table.DefaultTableModel

// Preview uses a copy, with one sample record per dataset. No report code, queries,
// external files or Visual Basic expressions are executed in Rider.
internal fun RdlcModel.sample(values: Map<String, String>) {
    fun resolve(text: String, dataset: String?): String {
        if (!text.startsWith('=')) return text
        val expression = text.trim()
        values[expression]?.let { return it }
        if (dataset != null) values["$dataset/$expression"]?.let { return it }
        if (datasets.size == 1) values["${datasets.first()}/$expression"]?.let { return it }
        return when (expression.lowercase()) {
            "=globals!pagenumber", "=globals!totalpages", "=countrows()" -> "1"
            else -> designText(expression)
        }
    }
    items.forEach { item ->
        item.text?.takeIf { it.editable }?.let { it.value = resolve(it.value, null) }
        item.cells.flatten().forEach { cell ->
            if (cell.text?.editable == true) cell.value = resolve(cell.value, item.table?.dataset)
        }
    }
}

internal fun RdlcDesigner.preview() {
    val xml = model.toXml() ?: return
    val index = model.sectionIndex
    val draft = RdlcModel()
    val paper = RdlcCanvas(draft, preview = true)
    val samples = model.data.values.flatten().filterNot { it.expression.startsWith("=Globals!") }
    val entries = object : DefaultTableModel(arrayOf("Field or parameter", "Sample value"), 0) {
        override fun isCellEditable(row: Int, column: Int) = column == 1
    }
    samples.forEach {
        val name = if (it.dataset == null) "@${it.label}" else "${it.dataset}.${it.label}"
        entries.addRow(arrayOf(name, "[${it.label}]"))
    }
    val table = JTable(entries).apply { putClientProperty("terminateEditOnFocusLost", true) }
    fun refresh() {
        table.cellEditor?.stopCellEditing()
        val values = mutableMapOf<String, String>()
        samples.forEachIndexed { i, field ->
            val value = entries.getValueAt(i, 1)?.toString().orEmpty()
            values[field.standalone()] = value
            if (field.dataset != null) values["${field.dataset}/${field.expression}"] = value
        }
        draft.load(xml, index = index)
        draft.sample(values)
        paper.refreshSize()
    }
    refresh()
    val pane = JScrollPane(paper)
    val content = JPanel(BorderLayout(4,4)).apply {
        preferredSize = Dimension(1040, 630)
        add(JLabel("One sample record per dataset. Complex expressions and data regions are shown as design placeholders."), BorderLayout.NORTH)
        add(JSplitPane(JSplitPane.HORIZONTAL_SPLIT, JScrollPane(table), pane).apply { dividerLocation = 270 })
        add(JPanel().apply {
            add(JButton("Apply samples").apply { addActionListener { refresh() } })
            add(JButton("Fit width").apply { addActionListener { paper.zoom = (pane.viewport.width - 2) / draft.reportWidth } })
            add(JButton("100%").apply { addActionListener { paper.zoom = 1.0 } })
            add(JButton("Print layout…").apply {
                addActionListener {
                    refresh()
                    val job = PrinterJob.getPrinterJob()
                    job.setPrintable { graphics, page, number ->
                        if (number > 0) Printable.NO_SUCH_PAGE else {
                            val g = graphics.create() as Graphics2D
                            val factor = minOf(page.imageableWidth / paper.preferredSize.width,
                                page.imageableHeight / paper.preferredSize.height)
                            g.translate(page.imageableX, page.imageableY)
                            g.scale(factor, factor)
                            paper.printAll(g)
                            g.dispose()
                            Printable.PAGE_EXISTS
                        }
                    }
                    if (job.printDialog()) runCatching { job.print() }.onFailure {
                        JOptionPane.showMessageDialog(this, it.message, "Printing failed", JOptionPane.ERROR_MESSAGE)
                    }
                }
            })
        }, BorderLayout.SOUTH)
    }
    JOptionPane.showMessageDialog(this, content, "Layout preview", JOptionPane.PLAIN_MESSAGE)
}

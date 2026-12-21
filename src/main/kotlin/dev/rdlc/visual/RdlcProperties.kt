package dev.rdlc.visual

import java.awt.*
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import javax.swing.*

class RdlcProperties(private val canvas: RdlcCanvas) : JScrollPane() {
    private val model get() = canvas.model
    private val form = JPanel(GridBagLayout())
    private var row = 0
    private var pending: (() -> Unit)? = null
    private val constraints = GridBagConstraints().apply {
        insets = Insets(2, 5, 2, 5)
        fill = GridBagConstraints.HORIZONTAL
    }
    init {
        border = BorderFactory.createTitledBorder("Properties")
        preferredSize = Dimension(260, 440)
        minimumSize = Dimension(110, 100)
        verticalScrollBar.unitIncrement = 18
        horizontalScrollBarPolicy = HORIZONTAL_SCROLLBAR_NEVER
        setViewportView(JPanel(BorderLayout()).apply { add(form, BorderLayout.NORTH) })
        canvas.beforeAction = { pending?.invoke() }
    }

    private fun addRow(label: String, editor: JComponent? = null) {
        constraints.gridy = row++
        constraints.gridx = 0
        constraints.weightx = 0.0
        constraints.gridwidth = if (editor == null) 2 else 1
        form.add(JLabel(label).apply {
            if (editor == null) font = font.deriveFont(Font.BOLD)
            toolTipText = label
        }, constraints)
        if (editor != null) {
            constraints.gridx = 1
            constraints.weightx = 1.0
            editor.minimumSize = Dimension(32, editor.preferredSize.height)
            editor.preferredSize = Dimension(122, editor.preferredSize.height)
            form.add(editor, constraints)
        }
    }

    private fun field(label: String, initial: String, apply: (String) -> Boolean) {
        val input = JTextField(initial)
        fun submit() {
            pending = null
            if (input.text == initial || !SwingUtilities.isDescendingFrom(input, form)) return
            if (apply(input.text)) canvas.commit()
            else {
                input.text = initial
                canvas.onMessage("Invalid $label. Check the value or choose a unique name.")
            }
        }
        input.addActionListener { submit() }
        input.addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent) { pending = ::submit }
            override fun focusLost(e: FocusEvent) { if (!e.isTemporary) submit() }
        })
        addRow(label, input)
    }
    private fun size(label: String, initial: Double, min: Double = 0.0, change: (Double) -> Unit) {
        field(label, RdlcModel.pixelsToInches(initial)) {
            val value = RdlcModel.parseMeasure(it) ?: return@field false
            if (value < min || value > 96000) return@field false
            change(value)
            true
        }
    }
    private fun choice(label: String, initial: String, values: List<String>, change: (String) -> Unit) {
        val combo = JComboBox(values.toTypedArray())
        combo.selectedItem = initial
        combo.addActionListener {
            val value = combo.selectedItem as? String ?: return@addActionListener
            if (value != initial) { change(value); canvas.commit() }
        }
        addRow(label, combo)
    }

    fun refresh() {
        pending = null
        form.removeAll()
        row = 0
        val item = canvas.selected
        if (model.valid) {
            if (item == null) {
                addRow("Report")
                size("Width", model.reportWidth, 8.0, model::resizeWidth)
                RdlcSection.entries.forEach { section ->
                    size(section.title, model.end(section) - model.start(section), 8.0) { model.resizeBand(section, it) }
                }
            } else itemProperties(item)
        }
        form.revalidate()
        form.repaint()
    }

    private fun itemProperties(item: RdlcItem) {
        val b = item.bounds
        val cell = canvas.cell
        val table = item.table
        addRow("${item.type} · ${item.section.title}")
        field("Name", item.id) { model.rename(item, it.trim()) }
        if (table != null && model.datasets.isNotEmpty()) choice("DataSet", table.dataset, model.datasets) { table.dataset = it }
        if (table != null && cell != null) {
            addRow("Row ${cell.row + 1}   Column ${cell.column + 1}")
            size("Column width", table.widths[cell.column], 1.0) {
                b.width = table.setSize(true, cell.column, it)
                expand(item)
            }
            size("Row height", table.heights[cell.row], 1.0) {
                b.height = table.setSize(false, cell.row, it)
                expand(item)
            }
            addRow("Table", JButton("Select table").apply { addActionListener { canvas.select(item) } })
        }
        canvas.textTarget?.let { text ->
            if (text.editable && !text.value.contains('\n')) field("Value", text.value) { text.value = it; true }
            addRow("Text", JButton("Expression…").apply {
                isEnabled = text.editable
                addActionListener { canvas.expression() }
            })
        }
        if (item.type in listOf("Image", "Subreport")) {
            field(if (item.type == "Image") "Value" else "Report", item.value) { item.value = it; true }
        }
        if (item.type == "Image") {
            choice("Source", item.element.text("Source") ?: "External", listOf("External","Embedded","Database")) {
                item.element.put("Source", it)
            }
            choice("Sizing", item.element.text("Sizing") ?: "AutoSize", listOf("AutoSize","Fit","FitProportional","Clip")) {
                item.element.put("Sizing", it)
            }
            addRow("Image", JButton("Embed…").apply {
                addActionListener {
                    val chooser = JFileChooser()
                    if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION && canvas.selected === item) {
                        runCatching { this@RdlcProperties.model.embedImage(item, chooser.selectedFile) }
                            .onSuccess { canvas.commit() }
                            .onFailure { canvas.onMessage("Use a PNG, JPEG, BMP or GIF up to 10 MB and 16 megapixels.") }
                    }
                }
            })
        }
        if (item.type == "Chart") {
            val series = item.element.child("ChartData")?.child("ChartSeriesCollection")?.child("ChartSeries")
            if (series != null) {
                choice("Series", series.text("Type") ?: "Column", listOf("Column","Bar","Line","Shape","Area","Scatter","Range")) {
                    series.put("Type", it)
                }
                val values = series.child("ChartDataPoints")?.child("ChartDataPoint")?.child("ChartDataPointValues")
                if (values != null) field("Y value", values.text("Y").orEmpty()) { values.put("Y", it); true }
            }
            if (model.datasets.isNotEmpty()) choice("DataSet", item.element.text("DataSetName").orEmpty(), model.datasets) {
                item.element.put("DataSetName", it)
            }
        }
        addRow("Position and size")
        size("Left", b.x) { b.x = it; model.constrain(item) }
        size("Top", b.y - item.sectionOffset) { b.y = it + item.sectionOffset; model.constrain(item) }
        val min = if (item.type == "Line") 0.0 else 1.0
        size("Width", b.width, min) { b.width = it; expand(item) }
        size("Height", b.height, min) { b.height = it; expand(item) }
        field("Hidden", item.element.child("Visibility")?.text("Hidden") ?: "false") {
            if (it.isEmpty()) false else { item.element.ensure("Visibility").put("Hidden", it); true }
        }
        field("ToolTip", item.element.text("ToolTip").orEmpty()) { item.element.put("ToolTip", it); true }
        canvas.textTarget?.let { text ->
            val style = text.style
            addRow("Text format")
            field("Font", style.fontFamily ?: "Arial") { if (it.isBlank()) false else { text.format("FontFamily", it); true } }
            field("Size (pt)", "%.1f".format(java.util.Locale.ROOT, (style.fontSize ?: 13.333) * .75)) {
                val pt = it.removeSuffix("pt").toDoubleOrNull() ?: return@field false
                if (pt !in 1.0..200.0) return@field false
                text.format("FontSize", "${pt}pt")
                true
            }
            val flags = JPanel(GridLayout(1, 3))
            fun toggle(label: String, key: String, on: String, selected: Boolean) {
                flags.add(JToggleButton(label, selected).apply {
                    margin = Insets(0,0,0,0)
                    toolTipText = on
                    addActionListener { text.format(key, if (isSelected) on else if (label == "U") "None" else "Normal"); canvas.commit() }
                })
            }
            toggle("B", "FontWeight", "Bold", style.bold)
            toggle("I", "FontStyle", "Italic", style.italic)
            toggle("U", "TextDecoration", "Underline", style.underline)
            addRow("Style", flags)
            choice("Align", style.textAlign, listOf("General", "Left", "Center", "Right")) { text.format("TextAlign", it) }
            choice("Vertical", style.verticalAlign, listOf("Top", "Middle", "Bottom")) { text.format("VerticalAlign", it) }
            fun color(label: String, key: String, value: Color?) {
                addRow(label, JButton(value?.let { "#%06X".format(it.rgb and 0xffffff) } ?: "Transparent").apply {
                    addActionListener {
                        JColorChooser.showDialog(this, label, value ?: Color.WHITE)?.let {
                            text.format(key, "#%06X".format(it.rgb and 0xffffff))
                            canvas.commit()
                        }
                    }
                })
            }
            color("Color", "Color", style.color)
            color("Fill", "BackgroundColor", style.background)
            field("Format", text.rawFormat()) { text.format("Format", it); true }
            choice("Can grow", text.element.text("CanGrow") ?: "false", listOf("true", "false")) { text.element.put("CanGrow", it) }
            choice("Border", text.element.child("Style")?.child("Border")?.text("Style") ?: "None",
                listOf("None", "Solid", "Dashed", "Dotted", "Double")) { text.border(it) }
        }
    }

    private fun expand(item: RdlcItem) {
        if (item.parent != null) return
        if (item.bounds.maxX > model.reportWidth) model.resizeWidth(item.bounds.maxX)
        if (item.bounds.maxY > model.end(item.section)) model.resizeBand(item.section, item.bounds.maxY - item.sectionOffset)
    }
}

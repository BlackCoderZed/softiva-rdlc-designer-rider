package dev.rdlc.visual

import java.awt.*
import java.awt.datatransfer.StringSelection
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.*
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel

class RdlcDesigner : JPanel(BorderLayout()) {
    internal val previewState = PreviewState()
    val model = RdlcModel()
    val canvas = RdlcCanvas(model)
    private val properties = RdlcProperties(canvas)
    private val status = JLabel(" ")
    private val groups = JLabel()
    private val grouping = JPanel(BorderLayout()).apply {
        add(JButton("Edit groups…").apply { addActionListener { groupDialog() } }, BorderLayout.WEST)
        add(groups)
    }
    private val tree = JTree()
    private val scroll = JScrollPane(canvas)
    private val buttons = linkedMapOf<String?, JToggleButton>()
    private val zoom = JComboBox(arrayOf("Fit width", "25%", "50%", "75%", "100%", "125%", "150%", "200%", "300%"))
    private val sections = JComboBox<String>()
    private var loading = false
    private val create = JButton("Create blank RDLC")
    private val tools = JToolBar()
    private val align = listOf("Left", "Center", "Right", "Top", "Middle", "Bottom", "Same Width", "Same Height")

    init {
        canvas.onMessage = ::message
        canvas.designVisual = { visualDialog() }
        canvas.onSelectionChanged = {
            properties.refresh()
            buttons.forEach { (key, button) -> button.isSelected = canvas.tool == key }
            val table = canvas.selected?.table
            grouping.isVisible = table != null
            if (table != null) groups.text = "  Row Groups   " + table.groups(false).joinToString().ifEmpty { "(Static)" } +
                "       Column Groups   " + table.groups(true).joinToString().ifEmpty { "(Static)" }
            val name = canvas.selected?.id ?: "Report"
            val sheet = if (model.sectionCount > 1) "   ·   Section ${model.sectionIndex + 1} of ${model.sectionCount}" else ""
            message(when {
                !model.valid -> "Fix the XML to resume editing. ${model.error}"
                canvas.tool != null -> "Click or drag on the report to place ${canvas.tool}. Esc cancels."
                else -> "$name$sheet   ·   ${(canvas.zoom * 100).toInt()}%"
            })
        }

        val palette = JPanel(GridLayout(0, 1, 0, 1)).apply {
            border = BorderFactory.createTitledBorder("Toolbox")
            listOf("Pointer" to null, "Text Box" to "TextBox", "Rectangle" to "Rectangle", "Line" to "Line",
                "Image" to "Image", "Table" to "Table", "Matrix" to "Matrix",
                "List" to "List", "Chart" to "Chart", "Gauge" to "GaugePanel", "Map" to "Map", "Subreport" to "Subreport").forEach { (label,type) ->
                val button = JToggleButton(label).apply {
                    horizontalAlignment = SwingConstants.LEFT
                    addActionListener {
                        canvas.clearSelection()
                        canvas.tool = type
                        canvas.requestFocusInWindow()
                    }
                }
                buttons[type] = button
                add(button)
            }
        }
        tree.isRootVisible = false
        tree.showsRootHandles = true
        tree.dragEnabled = !GraphicsEnvironment.isHeadless()
        fun selectedField() = (tree.lastSelectedPathComponent as? DefaultMutableTreeNode)?.userObject as? RdlcField
        tree.transferHandler = object : TransferHandler() {
            override fun getSourceActions(c: JComponent) = COPY
            override fun createTransferable(c: JComponent) = selectedField()?.let { StringSelection(it.standalone()) }
        }
        tree.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2 && tree.getPathForLocation(e.x, e.y) != null) selectedField()?.let { canvas.bindField(it) }
            }
        })
        val dataTools = JPanel(GridLayout(1,2)).apply {
            add(JButton("+ DataSet").apply { addActionListener { if (this@RdlcDesigner.model.valid) dataDialog(false) } })
            add(JButton("+ Parameter").apply { addActionListener { if (this@RdlcDesigner.model.valid) dataDialog(true) } })
        }
        val left = JPanel(BorderLayout()).apply {
            add(palette, BorderLayout.NORTH)
            add(JPanel(GridLayout(0,1)).apply {
                add(JButton("Database query…").apply { addActionListener { if (this@RdlcDesigner.model.valid) queryDialog() } })
                add(dataTools)
            }, BorderLayout.SOUTH)
            add(JScrollPane(tree).apply { border = BorderFactory.createTitledBorder("Report Data") })
            minimumSize = Dimension(80, 100)
            preferredSize = Dimension(188, 420)
        }

        tools.isFloatable = false
        fun button(label: String, action: () -> Unit) {
            tools.add(JButton(label).apply { addActionListener { action() } })
        }
        zoom.selectedItem = "100%"
        zoom.maximumSize = zoom.preferredSize
        zoom.addActionListener { applyZoom() }
        tools.add(zoom)
        tools.add(JCheckBox("Grid").apply { addActionListener { canvas.grid = isSelected; canvas.repaint() } })
        tools.add(JCheckBox("Snap").apply { addActionListener { canvas.snap = isSelected } })
        button("Align ▾") {
            JPopupMenu().apply {
                align.forEach { command ->
                    add(JMenuItem(command).apply {
                        isEnabled = canvas.selectedItems.size > 1
                        addActionListener { canvas.align(command) }
                    })
                }
                show(tools.getComponent(3), 0, tools.height)
            }
        }
        button("Expression…") { canvas.expression() }
        button("Delete") { canvas.deleteSelection() }
        button("Definition…") { definition() }
        sections.addActionListener {
            if (!loading && sections.selectedIndex >= 0 && sections.selectedIndex != model.sectionIndex) {
                model.toXml()?.let { load(it, sections.selectedIndex) }
            }
        }
        tools.add(sections)
        button("Preview…") { preview() }
        create.addActionListener { if (!model.valid && create.isVisible) { load(EMPTY_REPORT); canvas.commit() } }
        tools.add(create)
        val center = JPanel(BorderLayout()).apply {
            add(scroll)
            add(grouping, BorderLayout.SOUTH)
            minimumSize = Dimension(150, 120)
        }
        val work = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, center).apply { dividerLocation = 190 }
        val main = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, work, properties).apply {
            resizeWeight = 1.0
            work.preferredSize = Dimension(650, 440)
        }
        add(tools, BorderLayout.NORTH)
        add(main)
        add(status, BorderLayout.SOUTH)
        scroll.viewport.addChangeListener {
            if (zoom.selectedIndex == 0 && scroll.viewport.width > 0) applyZoom()
        }
    }

    private fun definition() {
        val original = model.toXml() ?: return
        val draft = RdlcModel().apply { load(original) }
        if (!draft.valid) return
        val panel = RdlcDefinition(draft, canvas.cell?.text?.element?.getAttribute("Name") ?: canvas.selected?.id)
        if (JOptionPane.showConfirmDialog(this, panel, "Report definition", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return
        panel.saveValue()
        val xml = draft.toXml() ?: return
        if (xml == original) return
        draft.load(xml)
        if (!draft.valid || model.toXml() != original) {
            message(draft.error ?: "The report changed. Reopen the definition editor.")
            return
        }
        load(xml)
        canvas.commit()
    }

    private fun applyZoom() {
        val factor = if (zoom.selectedIndex == 0) (scroll.viewport.width - RdlcCanvas.PAGE_X - 32) / model.reportWidth
            else zoom.selectedItem.toString().dropLast(1).toDouble() / 100
        if (canvas.zoom != factor.coerceIn(.2, 4.0)) {
            canvas.zoom = factor
            message("${(canvas.zoom * 100).toInt()}%")
        }
    }

    fun message(text: String) {
        status.text = "  " + text.take(160)
        status.toolTipText = text
    }

    fun load(xml: String, index: Int = model.sectionIndex) {
        val name = canvas.selected?.id
        canvas.clearSelection()
        model.load(xml, compact = true, index)
        loading = true
        sections.isVisible = model.sectionCount > 1
        sections.model = DefaultComboBoxModel(Array(model.sectionCount) { "Section ${it + 1}" })
        if (model.sectionCount > 0) sections.selectedIndex = model.sectionIndex
        loading = false
        val root = DefaultMutableTreeNode("Report Data")
        model.data.forEach { (key, fields) ->
            val node = DefaultMutableTreeNode(key)
            fields.forEach { node.add(DefaultMutableTreeNode(it)) }
            root.add(node)
        }
        tree.model = DefaultTreeModel(root)
        if (model.datasets.isNotEmpty()) tree.expandRow(0)
        buttons.forEach { (key, button) -> button.isEnabled = model.valid && (key !in tabularTools || !model.legacy) }
        tools.components.forEach { it.isEnabled = model.valid }
        create.isVisible = xml.isBlank()
        create.isEnabled = create.isVisible
        canvas.refreshSize()
        applyZoom()
        canvas.select(model.items.firstOrNull { it.id == name })
    }
}

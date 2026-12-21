package dev.rdlc.visual

import java.awt.*
import java.awt.datatransfer.DataFlavor
import java.awt.event.*
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import javax.swing.*
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt

class RdlcCanvas(val model: RdlcModel, val preview: Boolean = false) : JPanel(null) {
    var onModelChanged: (() -> Unit)? = null
    var onSelectionChanged: (() -> Unit)? = null
    var beforeAction: () -> Unit = {}
    internal var designVisual: () -> Unit = {}
    var onMessage: (String) -> Unit = {}
    val selectedItems = linkedSetOf<RdlcItem>()
    val selected get() = selectedItems.lastOrNull()
    var cell: RdlcCell? = null
        private set
    val textTarget get() = cell?.text ?: selected?.text
    var tool: String? = null
        set(value) {
            field = value
            cursor = Cursor.getPredefinedCursor(if (value == null) Cursor.DEFAULT_CURSOR else Cursor.CROSSHAIR_CURSOR)
            onSelectionChanged?.invoke()
        }
    var snap = false
    var grid = false
    var zoom = 1.0
        set(value) {
            finishEdit(true)
            field = value.coerceIn(.2, 4.0)
            refreshSize()
        }
    private var editor: JTextArea? = null
    private var anchor: Point2D.Double? = null
    private var originals = emptyMap<RdlcItem, Rectangle2D.Double>()
    private var handle = ""
    private var marquee: Rectangle2D.Double? = null
    private var dragged = false
    private var clipboard = emptyList<Pair<org.w3c.dom.Element, RdlcSection>>()
    private var pasted = 0
    private val painter = RdlcPainter(this)

    init {
        isFocusable = !preview
        toolTipText = ""
        val mouse = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                beforeAction()
                if (!model.valid) return
                finishEdit(true)
                requestFocusInWindow()
                val p = logical(e.point)
                val hit = hit(p)
                if (SwingUtilities.isRightMouseButton(e)) {
                    if (hit !in selectedItems || selectedItems.size == 1) select(hit, cellAt(hit, p))
                    menu().show(this@RdlcCanvas, e.x, e.y)
                    return
                }
                if (!SwingUtilities.isLeftMouseButton(e)) return
                handle = if (tool == null) handleAt(p) else ""
                if (tool != null) {
                    if (!inside(p)) return
                    select(null)
                } else if (handle.isEmpty()) {
                    if ((e.isControlDown || e.isShiftDown) && hit != null) {
                        if (!selectedItems.remove(hit)) selectedItems.add(hit)
                        cell = null
                        updateSelection()
                        return
                    }
                    if (hit == null || hit !in selectedItems || selectedItems.size == 1) select(hit, cellAt(hit, p))
                    if (e.clickCount == 2 && hit != null) {
                        if (hit.type in listOf("Map","GaugePanel")) designVisual() else editText()
                        return
                    }
                }
                anchor = p
                dragged = false
                originals = selectedItems.associateWith { it.bounds.clone() as Rectangle2D.Double }
            }

            override fun mouseMoved(e: MouseEvent) {
                if (tool != null) return
                val p = logical(e.point)
                val h = handleAt(p)
                cursor = Cursor.getPredefinedCursor(when (h) {
                    "n", "s" -> Cursor.N_RESIZE_CURSOR
                    "w", "e" -> Cursor.E_RESIZE_CURSOR
                    "ne", "sw" -> Cursor.NE_RESIZE_CURSOR
                    "se", "nw" -> Cursor.SE_RESIZE_CURSOR
                    else -> if (hit(p) != null) Cursor.MOVE_CURSOR else Cursor.DEFAULT_CURSOR
                })
            }

            override fun mouseDragged(e: MouseEvent) {
                val origin = anchor ?: return
                val p = logical(e.point)
                if (!dragged && origin.distance(p) * zoom < 3) return
                dragged = true
                val dx = p.x - origin.x
                val dy = p.y - origin.y
                val item = selected
                if (item == null) {
                    marquee = Rectangle2D.Double().apply { setFrameFromDiagonal(origin, p) }
                } else if (handle.isNotEmpty()) {
                    val b = originals.getValue(item)
                    val minW = if (item.type == "Line") 0.0 else 6.0
                    val minH = if (item.type == "Line") 0.0 else 4.0
                    val left = if ('w' in handle) snap(b.x + dx).coerceIn(0.0, maxOf(0.0, b.maxX - minW)) else b.x
                    val top = if ('n' in handle) snap(b.y + dy - item.sectionOffset).coerceIn(0.0,
                        maxOf(0.0, b.maxY - minH - item.sectionOffset)) + item.sectionOffset else b.y
                    val right = if ('e' in handle) snap(b.maxX + dx).coerceAtMost(model.maxX(item)).coerceAtLeast(left + minW) else b.maxX
                    val bottom = if ('s' in handle) (snap(b.maxY + dy - item.sectionOffset) + item.sectionOffset)
                        .coerceAtMost(model.maxY(item)).coerceAtLeast(top + minH) else b.maxY
                    item.bounds.setRect(left, top, right - left, bottom - top)
                } else {
                    val b = originals.getValue(item)
                    move(originals, snap(b.x + dx) - b.x, snap(b.y + dy - item.sectionOffset) - (b.y - item.sectionOffset))
                }
                scrollRectToVisible(Rectangle(e.x, e.y, 1, 1))
                repaint()
            }

            override fun mouseReleased(e: MouseEvent) {
                val p = anchor ?: return
                val box = marquee
                val type = tool
                val changed = originals.any { (item, old) -> item.bounds != old }
                resetDrag()
                when {
                    type != null -> {
                        tool = null
                        val draw = box?.takeIf { it.width >= 4 && (it.height >= 4 || type == "Line") }
                        place(type, draw?.x ?: p.x, draw?.y ?: p.y, draw?.width, draw?.height)
                    }
                    box != null -> {
                        selectedItems.addAll(model.items.filter { box.contains(it.absoluteBounds()) })
                        updateSelection()
                    }
                    changed -> commit()
                }
            }
        }
        if (!preview) addMouseListener(mouse)
        if (!preview) addMouseMotionListener(mouse)
        bind("ESCAPE") { clearSelection() }
        bind("ctrl C") { copyItems() }
        bind("ctrl X") { if (copyItems()) deleteSelection() }
        bind("ctrl V") { pasteItems() }
        bind("ctrl D") { if (copyItems()) pasteItems() }
        bind("DELETE") { deleteSelection() }
        bind("F2") { editText() }
        bind("ENTER") { editText() }
        bind("ctrl A") {
            selectedItems.clear()
            selectedItems.addAll(model.items.filter { it.parent == null })
            cell = null
            updateSelection()
        }
        listOf("LEFT" to (-1 to 0), "RIGHT" to (1 to 0), "UP" to (0 to -1), "DOWN" to (0 to 1)).forEach { (key, d) ->
            bind(key) { moveSelection(d.first.toDouble(), d.second.toDouble()) }
            bind("shift $key") { moveSelection(d.first * 10.0, d.second * 10.0) }
        }
        if (!preview) transferHandler = object : TransferHandler() {
            override fun canImport(s: TransferSupport) = model.valid && s.isDrop && s.isDataFlavorSupported(DataFlavor.stringFlavor)
            override fun importData(s: TransferSupport): Boolean {
                if (!canImport(s)) return false
                val token = s.transferable.getTransferData(DataFlavor.stringFlavor) as String
                val p = logical(s.dropLocation.dropPoint)
                if (!inside(p)) return false
                val field = model.data.values.flatten().firstOrNull { it.standalone() == token } ?: return false
                val item = hit(p)
                select(item, cellAt(item, p))
                return bindField(field, p)
            }
        }
    }

    fun bind(key: String, run: () -> Unit) {
        getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(key), key)
        actionMap.put(key, object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent?) = run()
        })
    }

    private fun logical(p: Point) = Point2D.Double((p.x - PAGE_X) / zoom, (p.y - PAGE_Y) / zoom)
    private fun inside(p: Point2D) = p.x in 0.0..model.reportWidth && p.y in 0.0..model.designHeight
    private fun snap(v: Double) = if (snap) round(v / 6) * 6 else v
    private fun hit(p: Point2D) = model.items.lastOrNull {
        val b = it.absoluteBounds()
        if (it.type == "Line") java.awt.geom.Line2D.ptSegDist(b.x, b.y, b.maxX, b.maxY, p.x, p.y) <= 4 / zoom
        else b.contains(p)
    }
    private fun cellAt(item: RdlcItem?, p: Point2D) =
        item?.table?.layout(item.absoluteBounds())?.entries?.firstOrNull { it.value.contains(p) }?.key

    override fun getToolTipText(event: MouseEvent): String? {
        val p = logical(event.point)
        val item = hit(p) ?: return null
        return cellAt(item, p)?.value ?: item.value.ifBlank { item.id }
    }

    internal fun handles(item: RdlcItem): Map<String, Rectangle2D.Double> {
        val b = item.absoluteBounds()
        val d = 4 / zoom
        fun square(x: Double, y: Double) = Rectangle2D.Double(x - d, y - d, 2 * d, 2 * d)
        return linkedMapOf("se" to square(b.maxX, b.maxY), "nw" to square(b.x, b.y),
            "ne" to square(b.maxX, b.y), "sw" to square(b.x, b.maxY),
            "n" to square(b.centerX, b.y), "s" to square(b.centerX, b.maxY),
            "w" to square(b.x, b.centerY), "e" to square(b.maxX, b.centerY))
    }
    private fun handleAt(p: Point2D) = selected?.let { handles(it).entries.firstOrNull { e -> e.value.contains(p) }?.key }.orEmpty()

    fun refreshSize() {
        preferredSize = Dimension((model.reportWidth * zoom).roundToInt() + (if (preview) 0 else PAGE_X + 30),
            (model.designHeight * zoom).roundToInt() + (if (preview) 0 else PAGE_Y + 40))
        revalidate()
        repaint()
    }

    private fun resetDrag() {
        anchor = null
        originals = emptyMap()
        marquee = null
        handle = ""
        repaint()
    }

    fun clearSelection() {
        finishEdit(false)
        originals.forEach { (item, b) -> item.bounds.setRect(b) }
        resetDrag()
        tool = null
        select(null)
    }

    fun select(item: RdlcItem?, target: RdlcCell? = null) {
        selectedItems.clear()
        if (item != null) selectedItems.add(item)
        cell = target
        updateSelection()
    }
    private fun updateSelection() {
        onSelectionChanged?.invoke()
        repaint()
    }
    fun commit() {
        onModelChanged?.invoke()
        refreshSize()
        updateSelection()
    }

    fun place(type: String, x: Double, y: Double, w: Double? = null, h: Double? = null, value: String? = null) {
        if (!model.valid) return
        val section = model.sectionAt(y)
        if (section != RdlcSection.BODY && type in bodyTools) {
            onMessage("Place this item in the report body.")
            return
        }
        if (type in tabularTools && model.legacy) {
            onMessage("New tables require a 2008 or newer report.")
            return
        }
        val item = model.addItem(type, snap(x), snap(y - model.start(section)), section, w, h)
        if (value != null) item.value = value
        select(item)
        commit()
    }

    fun bindField(field: RdlcField, point: Point2D? = null): Boolean {
        if (!model.valid) return false
        val target = textTarget
        val table = selected?.table
        if (target == null) {
            if (cell != null) return false
            val p = point ?: Point2D.Double(12.0, model.bodyOffset + 6.0)
            place("TextBox", p.x, p.y, value = field.standalone())
        } else {
            if (!target.editable) return false
            if (table != null && field.dataset != null) {
                if (table.dataset.isNotEmpty() && table.dataset != field.dataset) {
                    onMessage("Choose a field from ${table.dataset} or change the table dataset.")
                    return false
                }
                table.dataset = field.dataset
            }
            target.value = if (cell == null) field.standalone() else field.expression
            commit()
        }
        return true
    }

    fun copyItems(): Boolean {
        if (selected == null) return false
        clipboard = selectedItems.filter { it.parent == null }.map { it.element.cloneNode(true) as org.w3c.dom.Element to it.section }
        if (clipboard.isEmpty()) return false
        pasted = 0
        cell = null
        updateSelection()
        return true
    }
    fun pasteItems() {
        if (!model.valid || clipboard.isEmpty() || clipboard.any { it.first.namespaceURI != model.namespaceUri }) return
        pasted++
        selectedItems.clear()
        cell = null
        clipboard.forEach { (el, section) -> selectedItems.add(model.paste(el, section, pasted * 12.0)) }
        commit()
    }

    fun deleteSelection() {
        if (selected == null) return
        if (cell != null) {
            val text = textTarget?.takeIf { it.editable } ?: return
            text.value = ""
        } else {
            selectedItems.forEach { model.remove(it) }
            select(null)
        }
        commit()
    }

    private fun move(source: Map<RdlcItem, Rectangle2D.Double>, dx: Double, dy: Double) {
        val roots = source.filterKeys { item -> generateSequence(item.parent) { it.parent }.none { it in source } }
        if (roots.isEmpty()) return
        val x = dx.coerceIn(roots.values.maxOf { -it.x }.coerceAtMost(0.0),
            roots.minOf { (i,b) -> model.maxX(i) - b.maxX }.coerceAtLeast(0.0))
        val y = dy.coerceIn(roots.maxOf { (i,b) -> i.sectionOffset - b.y }.coerceAtMost(0.0),
            roots.minOf { (i,b) -> model.maxY(i) - b.maxY }.coerceAtLeast(0.0))
        roots.forEach { (i,b) -> i.bounds.setRect(b.x + x, b.y + y, b.width, b.height) }
    }

    fun moveSelection(dx: Double, dy: Double) {
        if (selected == null) return
        val origin = selectedItems.associateWith { it.bounds.clone() as Rectangle2D.Double }
        move(origin, dx, dy)
        if (origin.any { (i,b) -> i.bounds != b }) commit()
    }
    fun align(action: String) {
        val ref = selected ?: return
        if (selectedItems.size < 2) return
        val r = ref.bounds
        selectedItems.filter { it !== ref && it.section == ref.section && it.parent === ref.parent }.forEach { item ->
            val b = item.bounds
            when (action) {
                "Left" -> b.x = r.x
                "Center" -> b.x = r.centerX - b.width / 2
                "Right" -> b.x = r.maxX - b.width
                "Top" -> b.y = r.y
                "Middle" -> b.y = r.centerY - b.height / 2
                "Bottom" -> b.y = r.maxY - b.height
                "Same Width" -> b.width = r.width
                "Same Height" -> b.height = r.height
            }
            model.constrain(item)
        }
        commit()
    }

    fun editText() {
        val target = textTarget ?: return
        if (!target.editable) {
            onMessage("This box has multiple text runs. Edit its individual runs in XML.")
            return
        }
        val item = selected ?: return
        val b = item.table?.layout(item.absoluteBounds())?.get(cell) ?: item.absoluteBounds()
        val area = JTextArea(target.value).apply {
            lineWrap = true
            border = BorderFactory.createLineBorder(Color(0x0078D4), 2)
            setBounds(PAGE_X + (b.x * zoom).toInt(), PAGE_Y + (b.y * zoom).toInt(),
                maxOf(150, (b.width * zoom).toInt()), maxOf(44, (b.height * zoom).toInt()))
            addFocusListener(object : FocusAdapter() {
                override fun focusLost(e: FocusEvent) { if (editor === e.component) finishEdit(true) }
            })
            fun key(name: String, save: Boolean) {
                inputMap.put(KeyStroke.getKeyStroke(name), name)
                actionMap.put(name, object : AbstractAction() {
                    override fun actionPerformed(e: ActionEvent?) {
                        finishEdit(save)
                        this@RdlcCanvas.requestFocusInWindow()
                    }
                })
            }
            key("ENTER", true)
            key("ESCAPE", false)
            inputMap.put(KeyStroke.getKeyStroke("shift ENTER"), "insert-break")
        }
        editor = area
        add(area)
        scrollRectToVisible(area.bounds)
        area.requestFocusInWindow()
        area.selectAll()
        repaint()
    }
    fun finishEdit(save: Boolean) {
        val area = editor ?: return
        editor = null
        remove(area)
        repaint()
        val target = textTarget ?: return
        if (save && area.text != target.value) {
            target.value = area.text
            commit()
        }
    }

    fun expression() {
        val target = textTarget?.takeIf { it.editable } ?: return
        val area = JTextArea(target.value, 7, 48).apply { lineWrap = true }
        val fields = JComboBox(model.data.values.flatten().toTypedArray())
        val row = JPanel(BorderLayout()).apply {
            add(fields)
            add(JButton("Insert").apply {
                addActionListener {
                    val field = fields.selectedItem as? RdlcField ?: return@addActionListener
                    val expr = if (cell == null) field.standalone() else field.expression
                    area.replaceSelection(if (area.text.isBlank()) expr else expr.drop(1))
                    area.requestFocusInWindow()
                }
            }, BorderLayout.EAST)
        }
        val panel = JPanel(BorderLayout(4, 4)).apply { add(row, BorderLayout.NORTH); add(JScrollPane(area)) }
        if (JOptionPane.showConfirmDialog(this, panel, "Expression", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION && target === textTarget && target.value != area.text) {
            target.value = area.text
            commit()
        }
    }

    fun changeTable(horizontal: Boolean, delete: Boolean) {
        val item = selected ?: return
        val table = item.table ?: return
        val c = cell ?: return
        val index = if (horizontal) c.column else c.row
        if (!table.canChange(horizontal, index, delete)) return
        table.change(model, horizontal, index, delete)
        val next = RdlcTable(item.element)
        item.table = next
        if (horizontal) item.bounds.width = next.widths.sum() else item.bounds.height = next.heights.sum()
        if (item.parent == null) {
            if (item.bounds.maxX > model.reportWidth) model.resizeWidth(item.bounds.maxX)
            if (item.bounds.maxY > model.end(item.section)) model.resizeBand(item.section, item.bounds.maxY - item.sectionOffset)
        }
        select(item)
        commit()
    }
    private fun menu() = JPopupMenu().apply {
        fun entry(label: String, enabled: Boolean = true, action: () -> Unit) {
            add(JMenuItem(label).apply { isEnabled = enabled; addActionListener { action() } })
        }
        if (textTarget != null) {
            entry("Edit text", textTarget?.editable == true) { editText() }
            entry("Expression…", textTarget?.editable == true) { expression() }
        }
        val item = selected
        if (item?.type in listOf("GaugePanel","Map")) entry("Design " + item!!.type + "…") { designVisual() }
        if (!model.legacy && (textTarget != null || item?.type == "Image")) entry("Drillthrough…") { drillDialog() }
        val table = item?.table
        val c = cell
        if (table != null && c != null) {
            entry("Select table") { select(item) }
            addSeparator()
            for (col in listOf(false, true)) {
                val index = if (col) c.column else c.row
                entry(if (col) "Insert column right" else "Insert row below", table.canChange(col, index, false)) {
                    changeTable(col, false)
                }
                entry(if (col) "Delete column" else "Delete row", table.canChange(col, index, true)) {
                    changeTable(col, true)
                }
            }
            addSeparator()
        }
        if (item != null && item.parent == null) {
            entry(if (c == null) "Copy" else "Copy table") { copyItems() }
            entry("Duplicate") { if (copyItems()) pasteItems() }
        }
        if (clipboard.isNotEmpty()) entry("Paste") { pasteItems() }
        if (item != null) entry(if (c != null) "Clear cell" else "Delete selection") { deleteSelection() }
        else {
            if (model.headerHeight == 0.0) entry("Add page header") { model.resizeBand(RdlcSection.PAGE_HEADER, 48.0); commit() }
            if (model.footerHeight == 0.0) entry("Add page footer") { model.resizeBand(RdlcSection.PAGE_FOOTER, 48.0); commit() }
            entry("Insert text box") { tool = "TextBox" }
        }
    }

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        val copy = g.create() as Graphics2D
        try { painter.paint(copy, marquee) } finally { copy.dispose() }
    }

    companion object {
        const val PAGE_X = 96
        const val PAGE_Y = 36
    }
}

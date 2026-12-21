package dev.rdlc.visual

import org.w3c.dom.Element
import java.awt.*
import javax.swing.*
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

private fun row(vararg components: Any) = JPanel(FlowLayout(FlowLayout.LEADING,5,2)).apply {
    components.forEach { add(if (it is Component) it else JLabel(it.toString())) }
}
private fun colorButton(field: JTextField) = JButton("Pick…").apply {
    addActionListener {
        val color = JColorChooser.showDialog(this,"Color",runCatching { Color.decode(field.text) }.getOrNull())
        if (color != null) field.text = "#%06X".format(color.rgb and 0xFFFFFF)
    }
}
private fun watch(components: List<JComponent>, change: () -> Unit) {
    components.forEach { c -> when (c) {
        is JComboBox<*> -> c.addActionListener { change() }
        is JCheckBox -> c.addActionListener { change() }
        is javax.swing.text.JTextComponent -> c.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = change()
            override fun removeUpdate(e: DocumentEvent) = change()
            override fun changedUpdate(e: DocumentEvent) = change()
        })
    } }
}

private class Drawing(private val draw: (Graphics2D,Int,Int) -> Unit) : JPanel() {
    init { preferredSize = Dimension(380,235) }
    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        val layer = g.create() as Graphics2D
        layer.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON)
        try { draw(layer,width,height) }
        catch (e: Exception) { layer.drawString(e.message ?: "Check values",10,24) }
        finally { layer.dispose() }
    }
}
internal class MeterEditor(model: RdlcModel, start: Meter) : JPanel(BorderLayout(8,4)) {
    private val kind = JComboBox(arrayOf("Radial","Linear")).apply { selectedItem = start.kind }
    private val pointer = JComboBox<String>()
    private val source = JComboBox((listOf("")+model.datasets).toTypedArray()).apply { selectedItem = start.source }
    private val field = JComboBox<String>()
    private val aggregate = JComboBox(arrayOf("Sum","Avg","First","Min","Max","Count"))
    private val expression = JTextField(start.expr,29)
    private val min = JTextField(start.min.toString(),6)
    private val max = JTextField(start.max.toString(),6)
    private val step = JTextField(start.step.toString(),6)
    private val threshold = JTextField(start.threshold?.toString().orEmpty(),6)
    private val color = JTextField(start.ink,8)
    fun meter() = Meter(kind.selectedItem.toString(),source.selectedItem.toString(),expression.text.trim(),
        min.text.toDouble(),max.text.toDouble(),step.text.toDouble(),color.text.trim(),
        threshold.text.trim().takeIf { it.isNotEmpty() }?.toDouble(),pointer.selectedItem.toString())
    init {
        fun refresh() {
            pointer.model = DefaultComboBoxModel(if (kind.selectedIndex==0) arrayOf("Needle","Bar","Marker") else arrayOf("Bar","Marker"))
        }
        fun fields() {
            field.model = DefaultComboBoxModel(model.data["DataSet · " + source.selectedItem].orEmpty().map { it.label }.toTypedArray())
        }
        fields()
        refresh()
        pointer.selectedItem = start.pointer
        kind.addActionListener { refresh() }
        source.addActionListener { fields() }
        val insert = JButton("Use field").apply { addActionListener {
            val key = field.selectedItem ?: return@addActionListener
            expression.text = "=" + aggregate.selectedItem + "(Fields!" + key + ".Value)"
        } }
        add(JPanel(GridLayout(0,1)).apply {
            add(row("Gauge",kind,"Pointer",pointer))
            add(row("Dataset",source))
            add(row(aggregate,field,insert))
            add(row("Value",expression))
            add(row("Min",min,"Max",max,"Step",step))
            add(row("High range starts at",threshold,"(optional)"))
            add(row("Color",color,colorButton(color)))
            add(row("Run Report evaluates expressions with your data."))
        },BorderLayout.WEST)
        val drawing = Drawing { g,w,h -> VisualPainter.draw(g,w,h,meter(),null) }
        add(drawing)
        watch(listOf(kind,pointer,expression,min,max,step,threshold,color)) { drawing.repaint() }
    }
}

internal class MapEditor(private val map: Element) : JPanel(BorderLayout(6,6)) {
    private val layers = map.child("MapLayers")?.children().orEmpty().toMutableList()
    private val list = JList<String>()
    private val projection = JComboBox(arrayOf("Equirectangular","Mercator"))
    private val drawing = Drawing { g,w,h ->
        VisualPainter.draw(g,w,h,layers.map(GeoLayer::read),projection.selectedIndex == 1)
    }
    private fun update(i: Int) {
        list.setListData(layers.map { it.getAttribute("Name")+" · "+it.localName.removePrefix("Map").removeSuffix("Layer") }.toTypedArray())
        list.selectedIndex = i.coerceAtMost(layers.lastIndex)
        drawing.repaint()
    }
    private fun move(offset: Int) {
        val i = list.selectedIndex
        if (i in layers.indices && i+offset in layers.indices) {
            java.util.Collections.swap(layers,i,i+offset)
            update(i+offset)
        }
    }
    init {
        projection.selectedItem = map.child("MapViewport")?.text("MapProjection") ?: "Equirectangular"
        projection.addActionListener { drawing.repaint() }
        list.selectionMode = ListSelectionModel.SINGLE_SELECTION
        fun button(name: String,action: () -> Unit) = JButton(name).apply { addActionListener { action() } }
        add(row("Projection",projection,"   Layers draw from first to last."),BorderLayout.NORTH)
        add(JPanel(BorderLayout()).apply {
            add(JScrollPane(list).apply { preferredSize = Dimension(210,210) })
            add(JPanel(GridLayout(0,2)).apply {
                add(button("Add layer…") { edit(-1) })
                add(button("Edit layer…") { if (list.selectedIndex >= 0) edit(list.selectedIndex) })
                add(button("Up") { move(-1) })
                add(button("Down") { move(1) })
                add(button("Remove") {
                    val i = list.selectedIndex
                    if (i>=0) { layers.removeAt(i); update(i) }
                })
            },BorderLayout.SOUTH)
        },BorderLayout.WEST)
        add(drawing)
        add(JLabel("Embedded geographic shapes   ·   Longitude first   ·   Auto-fit to layer bounds"),BorderLayout.SOUTH)
        update(0)
    }
    private fun edit(i: Int) {
        val start = if (i<0) null else try { GeoLayer.read(layers[i]) } catch (e: Exception) {
            JOptionPane.showMessageDialog(this,e.message ?: "Use Definition to edit this layer.")
            return
        }
        if (i>=0 && (layers[i].descendants("MapFieldDefinition").any { it.text("Name")!="Caption" } ||
            layers[i].children().any { it.localName.endsWith("Rules") || it.localName.contains("Binding") })) {
            JOptionPane.showMessageDialog(this,"Use Definition for layers with custom fields, bindings or rules.")
            return
        }
        val layerName = JTextField(start?.name ?: "Layer"+(layers.size+1),12)
        val shape = JComboBox(Feature.shapes.toTypedArray()).apply { selectedItem = start?.shape ?: "Point" }
        val ink = JTextField(start?.ink ?: TEAL,8)
        val markSize = JTextField((start?.size ?: 8.0).toString(),4)
        val symbol = JComboBox(arrayOf("Circle","Square","Diamond","Triangle")).apply { selectedItem = start?.marker ?: "Circle" }
        val labels = JCheckBox("Labels",start?.labels ?: true)
        val geometry = JTextArea(start?.features?.joinToString("\n") { f ->
            f.label+" | "+f.points.joinToString(" ; ") { it.x.toString()+", "+it.y }
        }.orEmpty(),8,36)
        fun layer(): GeoLayer {
            val features = geometry.text.lines().filter { it.isNotBlank() }.map { line ->
                val vertices = line.substringAfter('|').split(';').map { coord ->
                    val pair = coord.trim().split(Regex("[,\\s]+"))
                    require(pair.size == 2) { "Use longitude, latitude pairs." }
                    Vertex(pair[0].toDouble(),pair[1].toDouble())
                }
                Feature(line.substringBefore('|',"").trim(),vertices)
            }
            return GeoLayer(layerName.text.trim(),shape.selectedItem.toString(),ink.text.trim(),features,markSize.text.toDouble(),symbol.selectedItem.toString(),labels.isSelected)
        }
        val preview = Drawing { g,w,h -> VisualPainter.draw(g,w,h,listOf(layer()),projection.selectedIndex==1) }
        val form = JPanel(BorderLayout(4,4)).apply {
            add(JPanel(GridLayout(0,1)).apply {
                add(row("Layer",layerName,shape,labels))
                add(row("Color",ink,colorButton(ink),"Size (pt)",markSize,symbol))
                add(row("One feature per line. Separate vertices with a semicolon."))
                add(row("Example   Depot | 12.4, 53.1"))
            },BorderLayout.NORTH)
            add(JScrollPane(geometry))
            add(preview,BorderLayout.EAST)
        }
        fun controls() {
            symbol.isEnabled = shape.selectedIndex==0
            markSize.isEnabled = shape.selectedIndex!=2
        }
        controls()
        watch(listOf(geometry,shape,ink,markSize,symbol,labels)) { controls(); preview.repaint() }
        while (JOptionPane.showConfirmDialog(this,form,"Map layer",JOptionPane.OK_CANCEL_OPTION,JOptionPane.PLAIN_MESSAGE)==JOptionPane.OK_OPTION) {
            try {
                val value = layer()
                require(layers.indices.none { it != i && layers[it].getAttribute("Name").equals(value.name,true) }) { "Layer names must be unique." }
                val draft = map.cloneNode(false) as Element
                value.write(draft)
                val node = draft.children().first()
                if (i<0) layers.add(node) else layers[i] = node
                update(if (i<0) layers.lastIndex else i)
                return
            } catch (e: Exception) { JOptionPane.showMessageDialog(this,e.message) }
        }
    }
    fun save() {
        map.ensure("MapViewport").apply {
            put("MapCoordinateSystem","Geographic")
            put("MapProjection",projection.selectedItem.toString())
        }
        map.child("MapLayers")?.let { map.removeChild(it) }
        if (layers.isNotEmpty()) {
            val parent = map.append("MapLayers")
            layers.forEach { parent.appendChild(it) }
        }
    }
}

internal fun RdlcDesigner.visualDialog() {
    val item = canvas.selected ?: return
    val original = model.toXml() ?: return
    val el = item.element.cloneNode(true) as Element
    val panel = if (item.type=="Map") MapEditor(el) else {
        if (el.descendants("RadialGauge").size + el.descendants("LinearGauge").size > 1 ||
            el.descendants("RadialPointer").size + el.descendants("LinearPointer").size > 1)
            return message("Use Definition for panels with multiple gauges or pointers.")
        MeterEditor(model,Meter.read(el))
    }
    while (JOptionPane.showConfirmDialog(this,panel,if (item.type=="Map") "Map designer" else "Gauge designer",
            JOptionPane.OK_CANCEL_OPTION,JOptionPane.PLAIN_MESSAGE)==JOptionPane.OK_OPTION) {
        if (model.toXml()!=original || item.element.ownerDocument !== model.report.ownerDocument)
            return message("Report changed. Reopen the designer.")
        try {
            if (panel is MapEditor) panel.save() else (panel as MeterEditor).meter().write(el)
            item.element.parentNode.replaceChild(el,item.element)
            load(model.toXml()!!)
            canvas.commit()
            return
        } catch (e: IllegalArgumentException) { JOptionPane.showMessageDialog(this,e.message) }
    }
}

package dev.rdlc.visual

import org.w3c.dom.Element
import java.awt.*
import java.awt.geom.Arc2D
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.math.*

internal data class Vertex(val x: Double, val y: Double) {
    init { require(x.isFinite() && y.isFinite() && abs(x) <= 180 && abs(y) <= 90) { "Use longitude −180 to 180 and latitude −90 to 90." } }
}
internal data class Feature(val label: String, val points: List<Vertex>) {
    fun wkb(shape: String): String {
        val type = shapes.indexOf(shape)+1
        require(type in 1..3 && points.size >= type && (type != 1 || points.size == 1)) {
            "Use one pair for a point, two or more for a line and at least three for a polygon."
        }
        val coords = if (type == 3 && points.first() != points.last()) points + points.first() else points
        val buffer = ByteBuffer.allocate(5+4*(type-1)+16*coords.size).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(1).putInt(type)
        if (type == 3) buffer.putInt(1)
        if (type != 1) buffer.putInt(coords.size)
        coords.forEach { buffer.putDouble(it.x).putDouble(it.y) }
        return Base64.getEncoder().encodeToString(buffer.array())
    }
    companion object {
        val shapes = listOf("Point","Line","Polygon")
        fun decode(label: String, shape: String, data: String): Feature {
            val buf = ByteBuffer.wrap(Base64.getMimeDecoder().decode(data))
            buf.order(if (buf.get().toInt()==1) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
            val type = buf.int
            require(type == shapes.indexOf(shape)+1 && (type != 3 || buf.int == 1)) { "Only simple embedded geometries are editable." }
            val count = if (type == 1) 1 else buf.int
            require(count in 1..100000 && buf.remaining() == count*16) { "Invalid map geometry." }
            return Feature(label,List(count) { Vertex(buf.double,buf.double) })
        }
    }
}

internal const val TEAL = "#087F8C"
internal data class GeoLayer(val name: String, val shape: String, val ink: String, val features: List<Feature>,
                             val size: Double = 8.0, val marker: String = "Circle", val labels: Boolean = true) {
    fun write(parent: Element) {
        require(name.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*")) && features.isNotEmpty()) { "Enter a layer name and at least one feature." }
        require(ink.matches(Regex("#[a-fA-F0-9]{6}")) && size in 1.0..72.0) { "Choose a color and a size of 1–72 pt." }
        val kind = "Map$shape"
        val layer = parent.append(kind+"Layer").apply { setAttribute("Name",name) }
        layer.append("MapFieldDefinitions").append("MapFieldDefinition").apply {
            put("Name","Caption")
            put("DataType","String")
        }
        layer.append(if (shape=="Point") "MapMarkerTemplate" else kind+"Template").apply {
            ensure("Style").put("BackgroundColor",ink)
            if (labels) put("Label","#Caption")
            if (shape=="Point") {
                put("Size",size.toString()+"pt")
                append("MapMarker").put("MapMarkerStyle",marker)
            }
            if (shape=="Line") put("Width",size.toString()+"pt")
        }
        val items = layer.append(kind+"s")
        features.forEach { f ->
            val node = items.append(kind)
            node.put("VectorData",f.wkb(shape))
            node.append("MapFields").append("MapField").apply { put("Name","Caption"); put("Value",f.label) }
        }
    }
    companion object {
        fun read(layer: Element): GeoLayer {
            val shape = layer.localName.removePrefix("Map").removeSuffix("Layer")
            val kind = "Map$shape"
            val template = layer.child(if (shape=="Point") "MapMarkerTemplate" else kind+"Template")
            val field = template?.text("Label")?.removePrefix("#") ?: "Caption"
            val items = layer.child(kind+"s")?.children(kind) ?: error("Use Definition for non-embedded layers.")
            val data = items.map { item ->
                val label = item.child("MapFields")?.children("MapField")?.find { it.text("Name") == field }?.text("Value")
                Feature.decode(label.orEmpty(),shape,item.text("VectorData").orEmpty())
            }
            return GeoLayer(layer.getAttribute("Name"),shape,template?.child("Style")?.text("BackgroundColor") ?: TEAL,
                data,template?.text(if (shape=="Point") "Size" else "Width")?.removeSuffix("pt")?.toDoubleOrNull() ?: 8.0,
                template?.child("MapMarker")?.text("MapMarkerStyle") ?: "Circle",template?.child("Label") != null)
        }
    }
}
internal fun Element.layers() = child("MapLayers")?.children().orEmpty().map(GeoLayer::read)

internal data class Meter(val kind: String, val source: String, val expr: String, val min: Double, val max: Double,
                          val step: Double, val ink: String, val threshold: Double?, val pointer: String) {
    fun write(panel: Element) {
        require(min.isFinite() && max.isFinite() && min < max && step.isFinite() && step > 0 && (max-min)/step <= 100) {
            "Set a positive interval with at most 100 divisions and a maximum above the minimum."
        }
        require(threshold == null || threshold in min..max) { "Threshold must lie on the scale." }
        require(ink.matches(Regex("#[a-fA-F0-9]{6}"))) { "Enter a six-digit hex color." }
        require(expr.startsWith("=") || expr.toDoubleOrNull()?.isFinite() == true) { "Enter a number or expression." }
        val old = panel.child("RadialGauges") ?: panel.child("LinearGauges")
        if (old != null && old.localName != kind+"Gauges") panel.removeChild(old)
        if (source.isNotBlank()) panel.put("DataSetName",source) else panel.child("DataSetName")?.let { panel.removeChild(it) }
        fun Element.named(tag: String, name: String) = ensure(tag).apply { if (!hasAttribute("Name")) setAttribute("Name",name) }
        val gauge = panel.ensure(kind+"Gauges").named(kind+"Gauge","Gauge1")
        val scale = gauge.ensure("GaugeScales").named(kind+"Scale","Scale1")
        scale.ensure("MinimumValue").put("Value",min.toString())
        scale.ensure("MaximumValue").put("Value",max.toString())
        scale.put("Interval",step.toString())
        scale.ensure("ScaleLabels").put("ShowEndLabels","true")
        scale.ensure("GaugeMajorTickMarks")
        val needle = scale.ensure("GaugePointers").named(kind+"Pointer","Pointer1")
        needle.put("Type",pointer)
        needle.ensure("GaugeInputValue").put("Value",expr)
        needle.ensure("Style").put("BackgroundColor",ink)
        val ranges = scale.child("ScaleRanges")
        val existing = ranges?.children("ScaleRange")?.find { it.getAttribute("Name")=="HighRange" }
        if (threshold != null) {
            val range = existing ?: scale.ensure("ScaleRanges").append("ScaleRange").apply { setAttribute("Name","HighRange") }
            range.ensure("StartValue").put("Value",threshold.toString())
            range.ensure("EndValue").put("Value",max.toString())
            range.ensure("Style").put("BackgroundColor","#D05E3A")
        } else if (existing != null) {
            ranges.removeChild(existing)
            if (ranges.children().isEmpty()) scale.removeChild(ranges)
        }
    }
    companion object {
        fun read(panel: Element): Meter {
            val kind = if (panel.child("LinearGauges") != null) "Linear" else "Radial"
            val gauge = panel.child(kind+"Gauges")?.child(kind+"Gauge")
            val scale = gauge?.child("GaugeScales")?.child(kind+"Scale")
            val ptr = scale?.child("GaugePointers")?.child(kind+"Pointer")
            val threshold = scale?.child("ScaleRanges")?.children("ScaleRange")?.find { it.getAttribute("Name")=="HighRange" }
                ?.child("StartValue")?.text("Value")?.toDoubleOrNull()
            return Meter(kind,panel.text("DataSetName").orEmpty(),ptr?.child("GaugeInputValue")?.text("Value") ?: "65",
                scale?.child("MinimumValue")?.text("Value")?.toDoubleOrNull() ?: 0.0,
                scale?.child("MaximumValue")?.text("Value")?.toDoubleOrNull() ?: 100.0,
                scale?.text("Interval")?.toDoubleOrNull() ?: 20.0, ptr?.child("Style")?.text("BackgroundColor") ?: TEAL,
                threshold,ptr?.text("Type") ?: if (kind=="Radial") "Needle" else "Bar")
        }
    }
}

internal object VisualPainter {
    private val dark = Color(0x193449)
    private val track = Color(0xDCE6EA)
    private val alert = Color(0xD05E3A)
    private fun Graphics2D.label(text: String, x: Double, y: Double) {
        color = dark
        drawString(text,(x-fontMetrics.stringWidth(text)/2).toFloat(),(y+fontMetrics.ascent*.35).toFloat())
    }
    fun draw(g: Graphics2D, width: Int, height: Int, layers: List<GeoLayer>, mercator: Boolean) {
        g.color = Color(0xF1F6F8)
        g.fillRect(0,0,width,height)
        val all = layers.flatMap { it.features }.flatMap { it.points }
        if (all.isEmpty()) { g.label("Double-click to add a layer",width*.5,height*.5); return }
        fun project(y: Double) = if (mercator) Math.toDegrees(asinh(tan(Math.toRadians(y.coerceIn(-85.0,85.0))))) else y
        val left = all.minOf { it.x }
        val right = all.maxOf { it.x }
        val top = project(all.maxOf { it.y })
        val bottom = project(all.minOf { it.y })
        val k = min(width*.76/max(.001,right-left),height*.68/max(.001,top-bottom))
        fun x(p: Vertex) = width*.5 + k*(p.x-(left+right)*.5)
        fun y(p: Vertex) = height*.5 - k*(project(p.y)-(top+bottom)*.5)
        g.color = track
        for (i in 1..7) g.drawLine(i*width/8,0,i*width/8,height)
        for (i in 1..3) g.drawLine(0,i*height/4,width,i*height/4)
        layers.forEach { layer ->
            val ink = Color.decode(layer.ink)
            val d = (layer.size*96/72).roundToInt().coerceIn(2,96)
            layer.features.forEach { f ->
                val path = Path2D.Double()
                f.points.forEachIndexed { i,p -> if (i==0) path.moveTo(x(p),y(p)) else path.lineTo(x(p),y(p)) }
                val b = path.bounds2D
                val cx = b.centerX.roundToInt()
                val cy = b.centerY.roundToInt()
                g.color = ink
                when (layer.shape) {
                    "Point" -> when (layer.marker) {
                        "Square" -> g.fillRect(cx-d/2,cy-d/2,d,d)
                        "Diamond" -> g.fillPolygon(intArrayOf(cx,cx+d/2,cx,cx-d/2),intArrayOf(cy-d/2,cy,cy+d/2,cy),4)
                        "Triangle" -> g.fillPolygon(intArrayOf(cx,cx+d/2,cx-d/2),intArrayOf(cy-d/2,cy+d/2,cy+d/2),3)
                        else -> g.fillOval(cx-d/2,cy-d/2,d,d)
                    }
                    "Line" -> { g.stroke = BasicStroke(d.toFloat(),BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND); g.draw(path) }
                    "Polygon" -> { path.closePath(); g.fill(path); g.stroke = BasicStroke(1f); g.color = ink.darker(); g.draw(path) }
                }
                if (layer.labels) g.label(f.label,b.centerX,b.centerY + if (layer.shape=="Polygon") 0.0 else d*.5+9)
            }
        }
    }

    fun draw(g: Graphics2D,w: Int,h: Int,m: Meter,measured: Double?) {
        g.color = Color.WHITE
        g.fillRect(0,0,w,h)
        val actual = measured ?: m.expr.toDoubleOrNull()
        val value = actual ?: m.min + .65*(m.max-m.min)
        val ink = Color.decode(m.ink)
        fun ratio(v: Double) = ((v-m.min)/(m.max-m.min)).coerceIn(0.0,1.0)
        val amount = ratio(value)
        fun fmt(v: Double) = java.math.BigDecimal.valueOf(v).stripTrailingZeros().toPlainString()
        val radial = m.kind == "Radial"
        val r = min(w*.36,h*.39)
        val center = w*.5
        val cy = h*.54
        val thick = if (radial) r*.16 else h*.13
        fun bar(start: Double,end: Double,c: Color) {
            g.color = c
            g.stroke = BasicStroke(thick.toFloat())
            if (radial) g.draw(Arc2D.Double(center-r,cy-r,2*r,2*r,225-270*start,-270*(end-start),Arc2D.OPEN))
            else g.drawLine((w*(.1+.8*start)).toInt(),(h*.56).toInt(),(w*(.1+.8*end)).toInt(),(h*.56).toInt())
        }
        bar(0.0,1.0,track)
        m.threshold?.let { bar(ratio(it),1.0,alert) }
        if (m.pointer=="Bar") bar(0.0,amount,ink)
        fun angle(f: Double) = Math.toRadians(135+270*f)
        val ticks = ((m.max-m.min)/m.step).toInt().coerceIn(1,100)
        g.font = Font("SansSerif",Font.PLAIN,(min(w,h)*.075).toInt().coerceIn(8,14))
        for (i in 0..ticks) {
            val tick = m.min+i*m.step
            val f = ratio(tick)
            if (i % max(1,ceil(ticks/6.0).toInt()) != 0 && i!=ticks) continue
            if (radial) g.label(fmt(tick),center+cos(angle(f))*r*1.27,cy+sin(angle(f))*r*1.24)
            else g.label(fmt(tick),w*(.1+.8*f),h*.76)
        }
        if (m.pointer!="Bar") {
            g.color = ink
            g.stroke = BasicStroke(max(2f,(r*.045).toFloat()),BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND)
            val x = if (radial) (center+r*cos(angle(amount))).toInt() else (w*(.1+.8*amount)).toInt()
            val y = if (radial) (cy+r*sin(angle(amount))).toInt() else (h*.56).toInt()
            val d = max(7,(r*.16).toInt())
            if (m.pointer=="Needle") {
                g.drawLine(center.toInt(),cy.toInt(),x,y)
                g.fillOval(center.toInt()-d/2,cy.toInt()-d/2,d,d)
            } else g.fillOval(x-d/2,y-d/2,d,d)
        }
        g.font = Font("SansSerif",Font.BOLD,(min(w,h)*.135).toInt().coerceIn(10,30))
        g.label(actual?.let(::fmt) ?: designText(m.expr),center,if (radial) h*.86 else h*.26)
    }
    fun paint(g: Graphics2D,el: Element,w: Int,h: Int,value: Double? = null) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON)
        g.font = Font("SansSerif",Font.PLAIN,12)
        if (el.localName=="Map") draw(g,w,h,el.layers(),el.child("MapViewport")?.text("MapProjection")=="Mercator")
        else draw(g,w,h,Meter.read(el),value)
    }
}

// Keep native RDL in the document. Linux ReportViewer does not provide System.Drawing for these items.
internal fun RdlcModel.replaceVisual(el: Element, value: Double?) {
    val w = el.measure("Width").roundToInt().coerceIn(16,1500)
    val h = el.measure("Height").roundToInt().coerceIn(16,1500)
    val bitmap = BufferedImage(2*w,2*h,BufferedImage.TYPE_INT_RGB)
    val g = bitmap.createGraphics()
    try { g.scale(2.0,2.0); VisualPainter.paint(g,el,w,h,value) } finally { g.dispose() }
    val output = ByteArrayOutputStream()
    ImageIO.write(bitmap,"png",output)
    val name = uniqueName("Visual")
    report.ensure("EmbeddedImages").append("EmbeddedImage").apply {
        setAttribute("Name",name)
        put("MIMEType","image/png")
        put("ImageData",Base64.getEncoder().encodeToString(output.toByteArray()))
    }
    val image = el.parentNode as Element
    val replacement = image.append("Image")
    replacement.setAttribute("Name",el.getAttribute("Name"))
    replacement.put("Source","Embedded")
    replacement.put("Value",name)
    replacement.put("Sizing","Fit")
    el.children().filter { it.localName in listOf("Top","Left","Height","Width","Visibility","ZIndex","ActionInfo","ToolTip","Bookmark","Style") }
        .forEach { replacement.appendChild(it.cloneNode(true)) }
    image.replaceChild(replacement,el)
}

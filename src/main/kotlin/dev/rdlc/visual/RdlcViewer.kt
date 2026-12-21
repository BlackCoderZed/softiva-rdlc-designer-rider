package dev.rdlc.visual

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.extensions.PluginId
import org.w3c.dom.Element
import java.awt.*
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.image.BufferedImage
import java.awt.print.Printable
import java.awt.print.PrinterJob
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import javax.swing.*
import kotlin.math.roundToInt

internal fun pluginRoot() = PluginManagerCore.getPlugin(PluginId.getId("dev.rdlc.visual-designer"))?.pluginPath

internal class PreviewState {
    val queries = mutableMapOf<String,QuerySetup>()
    val data = mutableMapOf<String, String>()
    val parameters = mutableMapOf<String, String>()
    val reports = mutableMapOf<String, String>()
    val images = mutableMapOf<String,ByteArray>()
}

internal fun sampleData(set: Element): String {
    val fields = set.child("Fields")?.children("Field").orEmpty().filter { it.child("Value") == null }
        .distinctBy { it.text("DataField") ?: it.getAttribute("Name") }
    fun name(f: Element) = f.text("DataField") ?: f.getAttribute("Name")
    fun quote(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
    val header = fields.joinToString(",") { quote(name(it)) }
    return (listOf(header) + (1..4).map { row ->
        fields.joinToString(",") { f ->
            val type = f.getElementsByTagNameNS("*", "TypeName").item(0)?.textContent
            val value = when (type) {
                "System.Int16", "System.Int32", "System.Int64", "System.Byte" -> row.toString()
                "System.Single", "System.Double", "System.Decimal" -> "${row * 25}.50"
                "System.DateTime" -> "2026-01-0$row"
                "System.Boolean" -> (row % 2 == 1).toString()
                "System.Guid" -> "00000000-0000-0000-0000-00000000000$row"
                "System.Byte[]" -> ""
                else -> if (type == null && Regex("(?i)amount|price|total|count|qty|quantity|balance").containsMatchIn(name(f)))
                    (row * 5).toString() else "${name(f)} ${(row + 1) / 2}"
            }
            quote(value)
        }
    }).joinToString("\n")
}

internal fun RdlcDesigner.preview() {
    canvas.finishEdit(true)
    val xml = model.toXml() ?: return
    val path = pluginRoot()
        ?: return message("Rider could not locate the plugin directory.")
    val viewer = RdlcViewer(model, xml, previewState, RdlcExecution(path.resolve("renderer")))
    val dialog = JDialog(SwingUtilities.getWindowAncestor(this), "RDLC Preview", Dialog.ModalityType.APPLICATION_MODAL)
    dialog.defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
    dialog.contentPane = viewer
    val screen = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
    dialog.setSize(minOf(1320, screen.width - 40), minOf(900, screen.height - 50))
    dialog.setLocationRelativeTo(this)
    try { dialog.isVisible = true } finally { viewer.close() }
}

internal class RdlcViewer(private val model: RdlcModel, private val xml: String, private val state: PreviewState,
                          private val engine: RdlcExecution, private val depth: Int = 0) : JPanel(BorderLayout(6,6)) {
    private val fields = linkedMapOf<String,JTextArea>()
    private val params = linkedMapOf<String,Pair<JTextField,Boolean>>()
    private val images = state.images.toMutableMap()
    private val children = linkedMapOf<String,String>()
    private val tabs = JTabbedPane(JTabbedPane.TOP, JTabbedPane.SCROLL_TAB_LAYOUT)
    private val status = JTextArea(2,60).apply { isEditable = false; lineWrap = true; wrapStyleWord = true }
    private val pageView = JLabel("", SwingConstants.CENTER).apply { verticalAlignment = SwingConstants.TOP }
    private val scroll = JScrollPane(pageView)
    private val pages = JLabel(" 0 / 0 ")
    private val scale = JComboBox(arrayOf("Fit width","Fit page","50%","75%","100%","150%","200%"))
    private val compatibility = PreviewCompatibility(xml)
    private val mode = JComboBox(arrayOf("Strict ReportViewer", "Adapt · single page", "Adapt · first page", "Adapt · middle page", "Adapt · last page"))
    private val run = JButton("Run Report")
    private val stop = JButton("Cancel")
    private val previous = JButton("Previous")
    private val next = JButton("Next")
    private val save = JButton("Export…")
    private val format = JComboBox(Export.entries.toTypedArray())
    private val print = JButton("Print…")
    private var pdf = byteArrayOf()
    private var image: BufferedImage? = null
    private var page = 0
    private var count = 0
    private var worker: SwingWorker<*,*>? = null
    private var rendered: ReportInput? = null
    private var closed = false
    private var warnings = ""
    private var hits = emptyList<DrillHit>()
    private val targets = mutableMapOf<String,Pair<String,PreviewState>>()
    private var annotated = false
    private val drill = JButton("Drillthrough ▾")

    private fun hit(e: MouseEvent): DrillHit? {
        val icon = pageView.icon ?: return null
        val x = (e.x - (pageView.width-icon.iconWidth)/2.0)/icon.iconWidth
        val y = e.y.toDouble()/icon.iconHeight
        return hits.find { it.page == page && it.area.contains(x,y) }
    }

    private fun follow(action: DrillAction) {
        if (worker != null || depth >= 8) return
        val target = action.target
        if (target !in targets) {
            val choose = JFileChooser().apply { dialogTitle = "Choose the local RDLC for " + target.take(100) }
            if (choose.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return
            try {
                val file = choose.selectedFile
                require(file.length() in 1..16000000) { "Select an RDLC file smaller than 16 MB." }
                val content = file.readText().removePrefix("﻿")
                val child = RdlcModel().apply { load(content) }
                require(child.valid) { child.error.orEmpty() }
                targets[target] = content to PreviewState()
            } catch (e: Exception) { status.text = e.message; return }
        }
        val (content,inputs) = targets.getValue(target)
        val child = RdlcModel().apply { load(content) }
        val keys = child.data["Parameters"].orEmpty().map { it.label }
        val missing = action.args.keys - keys.toSet()
        if (missing.isNotEmpty()) {
            targets.remove(target)
            status.text = "Target lacks parameters " + missing.joinToString() + ". Click again to choose another file."
            return
        }
        inputs.data.putAll(rendered!!.datasets.filterKeys { it in child.datasets })
        inputs.parameters.clear()
        inputs.parameters.putAll(action.args)
        val view = RdlcViewer(child,content,inputs,engine,depth+1)
        val dialog = JDialog(SwingUtilities.getWindowAncestor(this),"Drillthrough · " + target,Dialog.ModalityType.APPLICATION_MODAL)
        dialog.defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
        dialog.contentPane = JPanel(BorderLayout()).apply {
            add(JPanel(FlowLayout(FlowLayout.LEADING)).apply {
                add(JButton("← Back").apply { addActionListener { dialog.dispose() } })
                add(JLabel("Check inputs and run the detail report."))
            },BorderLayout.NORTH)
            add(view)
        }
        if (action.args.isNotEmpty()) view.tabs.indexOfTab("Parameters").takeIf { it >= 0 }?.let { view.tabs.selectedIndex = it }
        dialog.size = size
        dialog.setLocationRelativeTo(this)
        try { dialog.isVisible = true } finally { view.close() }
    }

    init {
        border = BorderFactory.createEmptyBorder(8,8,8,8)
        add(JPanel(FlowLayout(FlowLayout.LEADING,4,0)).apply {
            listOf(run,stop,previous,pages,next,scale,format,save,print,drill).forEach { add(it) }
        }, BorderLayout.NORTH)
        val inputs = JPanel(BorderLayout()).apply {
            add(tabs)
            if (compatibility.needed) add(JPanel(GridLayout(0,1)).apply {
                add(JLabel("Template compatibility"))
                add(mode)
                add(JLabel("Adapt simulates body visibility and"))
                add(JLabel("matches adjacent repeating rows."))
                toolTipText = compatibility.summary
            },BorderLayout.SOUTH)
        }
        add(JSplitPane(JSplitPane.HORIZONTAL_SPLIT, inputs, scroll).apply {
            dividerLocation = 335
            resizeWeight = 0.0
            isOneTouchExpandable = true
        })
        add(JScrollPane(status), BorderLayout.SOUTH)
        addDatasets(model)
        val parameters = model.report.child("ReportParameters")?.children("ReportParameter").orEmpty()
        if (parameters.isNotEmpty()) {
            val editor = JPanel(GridLayout(0,1,2,3))
            parameters.forEach { p ->
                val key = p.getAttribute("Name")
                val multi = p.text("MultiValue").toBoolean()
                val input = JTextField(state.parameters[key].orEmpty())
                val prompt = p.text("Prompt")?.takeIf { it.isNotBlank() && !it.startsWith("=") } ?: key
                val defaultValue = p.child("DefaultValue")?.child("Values")?.text("Value")
                editor.add(JLabel("$prompt (${p.text("DataType")})" + if (multi) " · separate with |" else ""))
                val index = params.size
                if (p.text("DataType") == "String" && !multi) {
                    editor.add(JPanel(BorderLayout()).apply {
                        add(input)
                        add(JButton("Image…").apply {
                            toolTipText = "Supply this parameter with a local image file for this run."
                            addActionListener {
                                val chooser = JFileChooser()
                                if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
                                    runCatching {
                                        val file = chooser.selectedFile
                                        val ext = file.extension.lowercase()
                                        require(ext in listOf("png","jpg","jpeg","gif","bmp") && file.length() in 1..10000000) {
                                            "Use a PNG, JPEG, BMP or GIF no larger than 10 MB."
                                        }
                                        val path = "asset$index.$ext"
                                        images[path] = file.readBytes()
                                        input.text = "file:///input/$path"
                                    }.onFailure { status.text = it.message }
                                }
                            }
                        },BorderLayout.EAST)
                    })
                } else editor.add(input)
                input.toolTipText = defaultValue?.let { "Default: $it" } ?: key
                params[key] = input to multi
            }
            editor.add(JLabel("Leave blank for report defaults."))
            tabs.addTab("Parameters", JScrollPane(JPanel(BorderLayout()).apply { add(editor,BorderLayout.NORTH) }))
        }
        val subs = model.report.getElementsByTagNameNS(model.namespaceUri,"Subreport")
        if (subs.length > 0) {
            val list = JPanel(GridLayout(0,1,4,4))
            for (i in 0 until subs.length) {
                val name = (subs.item(i) as Element).text("ReportName") ?: continue
                val choose = JButton("Load $name…")
                fun attach(content: String) {
                    val sub = RdlcModel().apply { load(content) }
                    require(sub.valid) { sub.error.orEmpty() }
                    children[name] = content
                    addDatasets(sub)
                    choose.text = "$name (loaded)"
                }
                state.reports[name]?.let(::attach)
                choose.addActionListener { loadFile { attach(it) } }
                list.add(choose)
            }
            tabs.addTab("Subreports",JPanel(BorderLayout()).apply { add(list,BorderLayout.NORTH) })
        }
        if (tabs.tabCount == 0) tabs.addTab("Inputs", JLabel("  No data inputs required."))
        val mouse = object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) {
                val chosen = hit(e)
                pageView.cursor = Cursor.getPredefinedCursor(if (chosen != null) Cursor.HAND_CURSOR else Cursor.DEFAULT_CURSOR)
                pageView.toolTipText = chosen?.let { "Open " + it.action.target }
            }
            override fun mouseClicked(e: MouseEvent) {
                if (SwingUtilities.isLeftMouseButton(e)) hit(e)?.let { follow(it.action) }
            }
        }
        pageView.addMouseListener(mouse)
        pageView.addMouseMotionListener(mouse)
        drill.addActionListener {
            JPopupMenu().apply {
                hits.filter { it.page == page }.map { it.action }.distinct().forEach { action ->
                    add(JMenuItem(("Open " + action.target + "  " + action.args.values.joinToString()).take(100)).apply {
                        addActionListener { follow(action) }
                    })
                }
                addSeparator()
                add(JMenuItem("Forget target files").apply { addActionListener { targets.clear() } })
                show(drill,0,drill.height)
            }
        }
        run.addActionListener { execute() }
        stop.addActionListener { worker?.cancel(true) }
        previous.addActionListener { go(page-1) }
        next.addActionListener { go(page+1) }
        save.addActionListener { export() }
        print.addActionListener { printPages() }
        scale.addActionListener { resizeImage() }
        scroll.viewport.addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent?) { resizeImage() }
        })
        status.text = "Run Report executes this RDLC locally using the displayed inputs. Generated rows are examples. The renderer runs offline. Query connects separately."
        update()
    }

    private fun loadFile(consume: (String) -> Unit) {
        val chooser = JFileChooser()
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return
        runCatching {
            require(chooser.selectedFile.length() <= 16000000) { "Select a file smaller than 16 MB." }
            consume(chooser.selectedFile.readText().removePrefix("\uFEFF"))
        }.onFailure { status.text = it.message }
    }

    private fun addDatasets(source: RdlcModel) {
        source.report.child("DataSets")?.children("DataSet")?.forEach { set ->
            val key = set.getAttribute("Name")
            if (key in fields) return@forEach
            val area = JTextArea(state.data[key] ?: sampleData(set)).apply {
                font = Font(Font.MONOSPACED,Font.PLAIN,12)
                tabSize = 4
            }
            fields[key] = area
            tabs.addTab(key,JPanel(BorderLayout()).apply {
                add(JPanel(FlowLayout(FlowLayout.LEADING)).apply {
                    add(JButton("Import…").apply { addActionListener { loadFile { area.text = it } } })
                    add(JButton("Query…").apply {
                        addActionListener {
                            val sql = set.child("Query")?.text("CommandText").orEmpty()
                            val initial = state.queries[key] ?: QuerySetup(ConnectionSpec(Provider.SQLite,""),sql.takeUnless { it.startsWith("/*") }.orEmpty())
                            RdlcQueryDialog(engine.engine.resolveSibling("drivers"),initial,key) { _,config,rows ->
                                val names = rows.columns.map { it.label.lowercase() }
                                val missing = set.child("Fields")?.children("Field").orEmpty().mapNotNull { f ->
                                    f.text("DataField")?.takeUnless { it.lowercase() in names || f.getAttribute("Name").lowercase() in names }
                                }
                                require(missing.isEmpty()) { "Missing columns " + missing.joinToString() }
                                state.queries[key] = config
                                area.text = rows.json()
                            }.open(this@RdlcViewer)
                        }
                    })
                    add(JButton("Sample").apply { addActionListener { area.text = sampleData(set) } })
                },BorderLayout.NORTH)
                add(JScrollPane(area))
                add(JLabel(" CSV or TSV with headers, or a JSON array"),BorderLayout.SOUTH)
            })
        }
    }

    private fun input(): ReportInput {
        val values = params.mapValues { it.value.first.text }.filterValues { it.isNotEmpty() }
        val source = when (mode.selectedIndex) {
            0 -> xml
            1 -> compatibility.adjusted(true,true)
            2 -> compatibility.adjusted(true,false)
            3 -> compatibility.adjusted(false,false)
            else -> compatibility.adjusted(false,true)
        }
        return ReportInput(source, fields.mapValues { it.value.text }, values.mapValues { (k,v) ->
            if (params.getValue(k).second) v.split('|') else listOf(v)
        }, children.toMap(), images.filterKeys { "file:///input/$it" in values.values })
    }

    fun close() {
        closed = true
        worker?.cancel(true)
        state.data.putAll(fields.mapValues { it.value.text })
        state.parameters.putAll(params.mapValues { it.value.first.text })
        state.reports.putAll(children)
        state.images.clear()
        state.images.putAll(images.filterKeys { "file:///input/$it" in state.parameters.values })
    }

    private fun update() {
        val idle = worker == null
        drill.isVisible = hits.any { it.page == page }
        drill.isEnabled = idle && depth < 8
        run.isEnabled = idle
        stop.isEnabled = !idle
        previous.isEnabled = idle && page > 1
        next.isEnabled = idle && page < count
        save.isEnabled = idle && page > 0
        print.isEnabled = save.isEnabled
        pages.text = " $page / $count "
    }

    private fun <T> task(label: String, action: () -> T, success: (T) -> Unit) {
        if (worker != null) return
        status.text = label
        worker = object : SwingWorker<T,Unit>() {
            override fun doInBackground() = action()
            override fun done() {
                if (closed) return
                worker = null
                try { success(get()) }
                catch (_: CancellationException) { status.text = "Cancelled." }
                catch (e: Exception) { status.text = (e.cause ?: e).message ?: "Rendering failed." }
                status.caretPosition = 0
                update()
            }
        }
        update()
        worker!!.execute()
    }

    fun execute() {
        val input = input()
        hits = emptyList()
        page = 0
        count = 0
        image = null
        pageView.icon = null
        pdf = byteArrayOf()
        rendered = null
        task("Processing the report…", {
            val preview = DrillLinks.preview(input.xml)
            val result = engine.render(input.copy(xml = preview))
            val links = if (preview != input.xml) DrillLinks.hits(result.bytes) else emptyList()
            Triple(result,engine.pageCount(result.bytes),engine.page(result.bytes,1)) to (links to (preview != input.xml))
        }) { output ->
            val (result,n,first) = output.first
            hits = output.second.first
            annotated = output.second.second
            rendered = input
            pdf = result.bytes
            warnings = (if (input.xml == xml) "" else "Adapted copy. ${compatibility.summary} ") + result.warnings
            count = n
            showPage(1,first)
        }
    }
    private fun go(n: Int) {
        if (n in 1..count) task("Drawing page $n…", { engine.page(pdf,n) }) { showPage(n,it) }
    }
    private fun showPage(n: Int, raster: BufferedImage) {
        image = raster
        page = n
        resizeImage()
        scroll.viewport.viewPosition = Point()
        status.text = "Rendered $count page(s). Print and export use the last run. $warnings"
    }
    private fun resizeImage() {
        val bitmap = image ?: return
        val size = scroll.viewport.extentSize
        val widthScale = (size.width - 12.0) / bitmap.width
        val ratio = when (scale.selectedIndex) {
            0 -> widthScale
            1 -> minOf(widthScale, (size.height - 12.0) / bitmap.height)
            else -> scale.selectedItem.toString().dropLast(1).toDouble() / 100
        }.coerceIn(.05, 3.0)
        pageView.icon = object : Icon {
            override fun getIconWidth() = (bitmap.width * ratio).roundToInt()
            override fun getIconHeight() = (bitmap.height * ratio).roundToInt()
            override fun paintIcon(c: Component, g: Graphics, x: Int, y: Int) {
                val copy = g.create() as Graphics2D
                copy.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                copy.drawImage(bitmap, x, y, iconWidth, iconHeight, null)
                copy.color = Color(25,130,220,185)
                copy.stroke = BasicStroke(1.5f)
                hits.filter { it.page == page }.forEach { link ->
                    val a = link.area
                    val base = y + (a.maxY * iconHeight).toInt()-2
                    copy.drawLine(x+(a.x*iconWidth).toInt(),base,x+(a.maxX*iconWidth).toInt(),base)
                }
                copy.dispose()
            }
        }
    }
    private fun export() {
        val snapshot = rendered ?: return
        val type = format.selectedItem as Export
        val chooser = JFileChooser().apply { selectedFile = File("report.${type.suffix}") }
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return
        val file = chooser.selectedFile
        if (file.exists() && JOptionPane.showConfirmDialog(this, "Replace ${file.name}?", "Export", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return
        task("Exporting $type…", {
            val bytes = if (type == Export.PDF && !annotated) pdf else engine.render(snapshot,type).bytes
            Files.write(file.toPath(), bytes)
        }) { status.text = "Saved $it" }
    }
    private fun printPages() {
        val job = PrinterJob.getPrinterJob()
        val bytes = pdf
        val total = count
        job.setPrintable { graphics, paper, i ->
            if (i !in 0 until total) Printable.NO_SUCH_PAGE else {
                val raster = engine.page(bytes,i+1,2450)
                val factor = minOf(paper.imageableWidth / raster.width,paper.imageableHeight / raster.height)
                val g = graphics.create() as Graphics2D
                g.translate(paper.imageableX,paper.imageableY)
                g.scale(factor,factor)
                g.drawImage(raster,0,0,null)
                g.dispose()
                Printable.PAGE_EXISTS
            }
        }
        if (job.printDialog()) task("Printing…", { job.print() }) { status.text = "Sent to printer." }
    }
}

package dev.rdlc.visual

import org.w3c.dom.Element
import java.awt.*
import java.awt.geom.Rectangle2D
import java.util.Base64
import javax.swing.*

internal data class DrillAction(val target: String, val args: Map<String,String>) {
    fun write(box: Element) {
        val info = box.child("ActionInfo")
        val actions = info?.child("Actions")
        val existing = actions?.children("Action").orEmpty()
        val old = existing.firstOrNull { it.child("Drillthrough") != null }
        require(existing.isEmpty() || old != null) { "This item already has a different action. Use Definition to edit it." }
        if (target.isBlank()) {
            if (old != null) {
                actions!!.removeChild(old)
                if (existing.size == 1) box.removeChild(info)
            }
            return
        }
        require(args.keys.all { it.matches(Regex("[\\p{L}][\\p{L}\\p{N}_]*")) }) { "Invalid target parameter name." }
        val action = old ?: box.ensure("ActionInfo").ensure("Actions").append("Action")
        val drill = action.ensure("Drillthrough")
        drill.put("ReportName",target)
        val params = drill.child("Parameters")
        params?.children("Parameter")?.filter { it.getAttribute("Name") !in args }?.forEach { params.removeChild(it) }
        if (args.isEmpty() && params != null) drill.removeChild(params)
        args.forEach { (key,v) ->
            val param = params?.children("Parameter")?.find { it.getAttribute("Name") == key }
                ?: drill.ensure("Parameters").append("Parameter").apply { setAttribute("Name",key) }
            param.put("Value",v)
        }
    }
    companion object {
        fun read(node: Element) = DrillAction(node.text("ReportName").orEmpty(),
            node.child("Parameters")?.children("Parameter").orEmpty().associate { it.getAttribute("Name") to it.text("Value").orEmpty() })
    }
}

internal fun RdlcCanvas.drillDialog() {
    val box = textTarget?.element ?: selected?.element ?: return
    val run = box.child("Paragraphs")?.child("Paragraph")?.child("TextRuns")?.child("TextRun")
    val source = if (box.child("ActionInfo") == null && run?.child("ActionInfo") != null) run else box
    val current = source.child("ActionInfo")?.child("Actions")?.children("Action")?.firstNotNullOfOrNull { it.child("Drillthrough") }
        ?.let(DrillAction::read)
    val target = JTextField(current?.target.orEmpty(),26)
    val mapping = JTextArea(current?.args?.entries?.joinToString("\n") { it.key+" : "+it.value }.orEmpty(),6,35)
    val fields = JComboBox(model.data.values.flatten().map { it.expression }.toTypedArray())
    val form = JPanel(BorderLayout(4,4)).apply {
        add(JPanel(BorderLayout()).apply {
            add(JLabel("Target report   "),BorderLayout.WEST)
            add(target)
            add(JButton("Choose…").apply { addActionListener {
                val chooser = JFileChooser()
                if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) target.text = chooser.selectedFile.nameWithoutExtension
            } },BorderLayout.EAST)
        },BorderLayout.NORTH)
        add(JScrollPane(mapping).apply { border = BorderFactory.createTitledBorder("Parameter mappings, e.g. Product : =Fields!Product.Value") })
        add(JPanel(GridLayout(0,1)).apply {
            add(JPanel(BorderLayout()).apply {
                add(fields)
                add(JButton("Insert value").apply { addActionListener { fields.selectedItem?.let { mapping.replaceSelection(it.toString()) } } },BorderLayout.EAST)
            })
            add(JLabel("Leave the target blank to remove the drillthrough action."))
        },BorderLayout.SOUTH)
    }
    while (JOptionPane.showConfirmDialog(this,form,"Drillthrough",JOptionPane.OK_CANCEL_OPTION,JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
        if (box.ownerDocument !== model.report.ownerDocument) return onMessage("Report changed. Reopen the action.")
        try {
            val args = linkedMapOf<String,String>()
            if (target.text.isNotBlank()) mapping.text.lines().filter { it.isNotBlank() }.forEach {
                val key = it.substringBefore(':').trim()
                require(':' in it && key !in args) { "Enter one unique name and value per line, separated by a colon." }
                args[key] = it.substringAfter(':').trim()
            }
            DrillAction(target.text.trim(),args).write(source)
            commit()
            return
        } catch (e: IllegalArgumentException) { JOptionPane.showMessageDialog(this,e.message) }
    }
}

internal data class DrillHit(val page: Int, val area: Rectangle2D.Double, val action: DrillAction)
internal fun Element.descendants(name: String): List<Element> {
    val list = getElementsByTagNameNS(namespaceURI,name)
    return List(list.length) { list.item(it) as Element }
}

// ReportViewer evaluates expressions in the row's own scope. Its PDF writer emits URI
// annotations with page coordinates. Only an in-memory preview copy uses this transport.
internal object DrillLinks {
    private const val PREFIX = "https://rdlc.invalid/drill?"
    private fun encode(s: String): String = Base64.getEncoder().encodeToString(s.toByteArray())
    private fun decode(s: String) = Base64.getDecoder().decode(s).decodeToString()
    private fun vb(value: String): String = if (!value.startsWith("=")) "\"" + encode(value) + "\"" else
        "System.Convert.ToBase64String(System.Text.Encoding.UTF8.GetBytes(System.Convert.ToString(" + value.drop(1) + ")))"

    fun preview(xml: String): String {
        if ("Drillthrough" !in xml) return xml
        val copy = RdlcModel().apply { load(xml) }
        if (!copy.valid) return xml
        copy.report.descendants("Drillthrough").forEach { node ->
            val action = node.parentNode as Element
            val expression = buildString {
                append("=\"").append(PREFIX).append("\" & ").append(vb(node.text("ReportName").orEmpty()))
                for (p in node.child("Parameters")?.children("Parameter").orEmpty()) {
                    val omit = p.text("Omit").orEmpty()
                    if (omit.equals("true",true)) continue
                    val key = encode(p.getAttribute("Name"))
                    if (omit.startsWith("=")) append(" & IIf(").append(omit.drop(1)).append(", \"\", ")
                    else append(" & ")
                    append("\"&").append(key).append(":\" & ").append(vb(p.text("Value").orEmpty()))
                    if (omit.startsWith("=")) append(")")
                }
            }
            action.removeChild(node)
            action.put("Hyperlink",expression)
        }
        return copy.toXml()!!
    }

    // Match only the specific uncompressed object layout written by the bundled PDFWriter.
    private val link = Regex("""(?m)^(\d+) 0 obj\r?\n<< /Border \[0 0 0] /Subtype /Link /A << /URI \(https://rdlc\.invalid/drill\?([A-Za-z0-9+/=:&]+)\) [^\r\n]*?/Rect \[([\d. \-]+)]""")
    private val page = Regex("""(?m)^<< /Type /Page /Parent \d+ 0 R /MediaBox \[0 0 ([\d.]+) ([\d.]+)] ([^\r\n]*)""")
    private val ref = Regex("""(\d+) 0 R""")
    fun hits(pdf: ByteArray): List<DrillHit> {
        val text = pdf.toString(Charsets.ISO_8859_1)
        val objects = link.findAll(text).associateBy { it.groupValues[1] }
        return buildList {
            page.findAll(text).forEachIndexed { index, match ->
                val (_,w,h,other) = match.groupValues
                val ids = other.substringAfter("/Annots [","").substringBefore(']')
                ref.findAll(ids).forEach { id ->
                    val obj = objects[id.groupValues[1]] ?: return@forEach
                    runCatching {
                        val parts = obj.groupValues[2].split('&')
                        val action = DrillAction(decode(parts.first()),parts.drop(1).associate {
                            decode(it.substringBefore(':')) to decode(it.substringAfter(':'))
                        })
                        val (l,b,r,t) = obj.groupValues[3].trim().split(Regex(" +")).map { it.toDouble() }
                        add(DrillHit(index+1,Rectangle2D.Double(l/w.toDouble(),1-t/h.toDouble(),(r-l)/w.toDouble(),(t-b)/h.toDouble()),action))
                    }
                }
            }
        }
    }
}

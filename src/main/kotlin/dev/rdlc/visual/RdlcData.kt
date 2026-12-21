package dev.rdlc.visual

import java.awt.GridLayout
import java.util.Base64
import javax.swing.*

internal const val EMPTY_REPORT = """<?xml version="1.0" encoding="utf-8"?>
<Report xmlns="http://schemas.microsoft.com/sqlserver/reporting/2016/01/reportdefinition" xmlns:rd="http://schemas.microsoft.com/SQLServer/reporting/reportdesigner">
  <ReportSections>
    <ReportSection>
      <Body>
        <ReportItems/>
        <Height>3in</Height>
      </Body>
      <Width>6.5in</Width>
      <Page>
        <PageHeight>11in</PageHeight>
        <PageWidth>8.5in</PageWidth>
        <LeftMargin>1in</LeftMargin>
        <RightMargin>1in</RightMargin>
        <TopMargin>1in</TopMargin>
        <BottomMargin>1in</BottomMargin>
      </Page>
    </ReportSection>
  </ReportSections>
</Report>"""

internal fun RdlcModel.addDataset(name: String, fields: List<String>) {
    require(name.validIdentifier() && fields.isNotEmpty() && fields.all { it.validIdentifier() })
    require(fields.distinctBy { it.lowercase() }.size == fields.size && datasets.none { it.equals(name, true) })
    val sources = report.ensure("DataSources")
    val source = sources.children("DataSource").firstOrNull {
        it.child("ConnectionProperties")?.text("DataProvider") == "System.Data.DataSet"
    } ?: sources.append("DataSource").apply {
        setAttribute("Name", uniqueName("LocalData"))
        val connection = append("ConnectionProperties")
        connection.put("DataProvider", "System.Data.DataSet")
        connection.put("ConnectString", "/* Local Connection */")
    }
    val set = report.ensure("DataSets").append("DataSet")
    set.setAttribute("Name", name)
    val query = set.append("Query")
    query.put("DataSourceName", source.getAttribute("Name"))
    query.put("CommandText", "/* Local Query */")
    val list = set.append("Fields")
    fields.forEach { field ->
        list.append("Field").apply { setAttribute("Name", field); put("DataField", field) }
    }
}

private fun String.validIdentifier() = matches(Regex("""\p{L}[\p{L}\p{N}_]*"""))

internal fun RdlcModel.addParameter(name: String, type: String, prompt: String, defaultValue: String) {
    require(name.validIdentifier() && report.child("ReportParameters")?.children("ReportParameter").orEmpty()
        .none { it.getAttribute("Name").equals(name, true) })
    val parameter = report.ensure("ReportParameters").append("ReportParameter")
    parameter.setAttribute("Name", name)
    parameter.put("DataType", type)
    parameter.put("Prompt", prompt.ifBlank { name })
    if (defaultValue.isNotEmpty()) parameter.append("DefaultValue").append("Values").put("Value", defaultValue)
    report.child("ReportParametersLayout")?.child("GridLayoutDefinition")?.let { grid ->
        val total = grid.text("NumberOfRows")?.toIntOrNull() ?: 0
        grid.put("NumberOfRows", (total + 1).toString())
        grid.ensure("CellDefinitions").append("CellDefinition").apply {
            put("ColumnIndex", "0")
            put("RowIndex", total.toString())
            put("ParameterName", name)
        }
    }
}

internal fun RdlcDesigner.dataDialog(parameter: Boolean) {
    val name = JTextField(21)
    val prompt = JTextField()
    val default = JTextField()
    val type = JComboBox(arrayOf("String","Integer","Float","Boolean","DateTime"))
    val fields = JTextArea(5, 18)
    val form = JPanel(GridLayout(0,2,6,4)).apply {
        add(JLabel("Name"))
        add(name)
        if (parameter) {
            add(JLabel("Type")); add(type)
            add(JLabel("Prompt")); add(prompt)
            add(JLabel("Default value")); add(default)
        } else {
            add(JLabel("Fields, one per line"))
            add(JScrollPane(fields))
        }
    }
    val original = model.toXml() ?: return
    while (JOptionPane.showConfirmDialog(this, form, if (parameter) "New report parameter" else "New local dataset",
            JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
        if (model.toXml() != original) return message("Report changed. Reopen the dialog.")
        try {
            if (parameter) model.addParameter(name.text.trim(), type.selectedItem.toString(), prompt.text, default.text)
            else model.addDataset(name.text.trim(), fields.text.lines().map { it.trim() }.filter { it.isNotEmpty() })
            load(model.toXml()!!)
            canvas.commit()
            return
        } catch (_: IllegalArgumentException) {
            JOptionPane.showMessageDialog(this, "Use unique names starting with a letter. A dataset needs at least one field.")
        }
    }
}

internal fun RdlcModel.embedImage(item: RdlcItem, file: java.io.File) {
    require(file.length() in 1..10_000_000)
    val bytes = file.readBytes()
    val format = javax.imageio.ImageIO.createImageInputStream(bytes.inputStream()).use { stream ->
        val reader = javax.imageio.ImageIO.getImageReaders(stream).asSequence().firstOrNull() ?: error("Unsupported image")
        try {
            reader.input = stream
            require(reader.getWidth(0).toLong() * reader.getHeight(0) <= 16_000_000)
            reader.formatName.lowercase()
        } finally { reader.dispose() }
    }
    require(format in listOf("png","jpeg","gif","bmp"))
    val name = uniqueName("EmbeddedImage")
    report.ensure("EmbeddedImages").append("EmbeddedImage").apply {
        setAttribute("Name", name)
        put("MIMEType", "image/$format")
        put("ImageData", Base64.getEncoder().encodeToString(bytes))
    }
    item.element.put("Source","Embedded")
    item.value = name
}

internal fun RdlcModel.image(name: String): java.awt.image.BufferedImage? {
    val data = report.child("EmbeddedImages")?.children("EmbeddedImage")?.firstOrNull {
        it.getAttribute("Name") == name
    }?.text("ImageData") ?: return null
    if (data.length > 15_000_000) return null
    return runCatching {
        val bytes = Base64.getMimeDecoder().decode(data)
        javax.imageio.ImageIO.createImageInputStream(bytes.inputStream()).use { stream ->
            val reader = javax.imageio.ImageIO.getImageReaders(stream).next()
            try {
                reader.input = stream
                require(reader.getWidth(0).toLong() * reader.getHeight(0) <= 16_000_000)
                reader.read(0)
            } finally { reader.dispose() }
        }
    }.getOrNull()
}

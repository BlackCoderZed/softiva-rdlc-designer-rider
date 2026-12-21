package dev.rdlc.visual

import org.w3c.dom.Element

internal val bodyTools = setOf("Table", "Matrix", "List", "Chart", "Subreport", "GaugePanel", "Map")
internal val tabularTools = setOf("Table", "Matrix", "List")

internal fun RdlcModel.createChart(chart: Element) {
    fun member(axis: String, label: String) = chart.append("Chart${axis}Hierarchy").append("ChartMembers")
        .append("ChartMember").apply { put("Label", label) }
    member("Category", "Category")
    member("Series", "Series")
    val series = chart.append("ChartData").append("ChartSeriesCollection").append("ChartSeries")
    series.setAttribute("Name", "Series1")
    series.put("Type", "Column")
    series.append("ChartDataPoints").append("ChartDataPoint").append("ChartDataPointValues").put("Y", "=CountRows()")
    chart.append("ChartAreas").append("ChartArea").setAttribute("Name", "Default")
    datasets.firstOrNull()?.let { chart.put("DataSetName", it) }
}

internal fun RdlcModel.createRegion(el: Element, width: Double, height: Double, matrix: Boolean) {
    val body = el.append("TablixBody")
    val cols = if (matrix) 2 else 1
    val rows = body.append("TablixRows")
    val columns = body.append("TablixColumns")
    repeat(cols) { columns.append("TablixColumn").putSize("Width", width / cols) }
    repeat(cols) { rowIndex ->
        val row = rows.append("TablixRow")
        row.putSize("Height", height / cols)
        val cells = row.append("TablixCells")
        repeat(cols) { colIndex ->
            val label = if (!matrix) "" else listOf("", "Column group", "Row group", "=CountRows()")[rowIndex * 2 + colIndex]
            cells.append("TablixCell").append("CellContents").newTextbox(uniqueName("Textbox"), label)
        }
    }
    fun hierarchy(axis: String) {
        val members = el.append("Tablix${axis}Hierarchy").append("TablixMembers")
        if (matrix) members.append("TablixMember")
        val leaf = members.append("TablixMember")
        if (matrix || axis == "Row") {
            val group = leaf.append("Group")
            group.setAttribute("Name", uniqueName(if (matrix) axis + "Group" else "Details"))
            if (matrix) group.append("GroupExpressions").put("GroupExpression", "=1")
        }
    }
    hierarchy("Column")
    hierarchy("Row")
    datasets.firstOrNull()?.let { el.put("DataSetName", it) }
}

internal fun RdlcModel.cloneItem(source: Element, section: RdlcSection, distance: Double): Element {
    val clone = report.ownerDocument.importNode(source, true) as Element
    val into = band(section).ensure("ReportItems")
    into.appendChild(clone)
    val mapping = mutableMapOf<String,String>()
    fun rename(element: Element) {
        if (element.hasAttribute("Name") && (element.localName in setOf("Textbox","Line","Image","Rectangle",
                "Chart","Subreport","Tablix","Group","GaugePanel","Map","CustomReportItem"))) {
            val old = element.getAttribute("Name")
            val name = uniqueName(element.localName)
            mapping[old] = name
            element.setAttribute("Name", name)
        }
        element.children().forEach(::rename)
    }
    rename(clone)
    fun refs(element: Element) {
        val children = element.children()
        if (children.isEmpty() && element.childNodes.length == 1 && element.firstChild.nodeType == org.w3c.dom.Node.TEXT_NODE) {
            val raw = element.textContent
            if (raw.startsWith("=")) {
                val expr = Regex("""(?i)\bReportItems!(\w+)(?=\.)""").replace(raw) {
                    mapping[it.groupValues[1]]?.let { name -> "ReportItems!$name" } ?: it.value
                }
                if (raw != expr) element.textContent = expr
            } else if (element.localName in listOf("ToggleItem","RepeatWith","LinkToChild")) {
                mapping[raw]?.let { element.textContent = it }
            }
        } else children.forEach(::refs)
    }
    refs(clone)
    clone.putSize("Left", clone.measure("Left") + distance)
    clone.putSize("Top", clone.measure("Top") + distance)
    return clone
}

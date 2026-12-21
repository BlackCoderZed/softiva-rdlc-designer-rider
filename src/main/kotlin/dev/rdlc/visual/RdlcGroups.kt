package dev.rdlc.visual

import org.w3c.dom.Element

internal data class GroupSort(val expression: String, val direction: String)
internal data class GroupFilter(val expression: String, val operator: String, val values: List<String>)
internal data class GroupOptions(
    val name: String,
    val keys: List<String>,
    val sorting: List<GroupSort> = emptyList(),
    val filters: List<GroupFilter> = emptyList(),
    val pageBreak: String = "None",
    val parent: String = "",
    val hidden: String = "",
    val keepTogether: Boolean = false
)

private fun Element.removeTag(name: String) { child(name)?.let { removeChild(it) } }
private fun Element.optional(key: String, value: String) {
    if (value.isBlank()) removeTag(key) else put(key,value)
}

internal fun Element.groupOptions(): GroupOptions {
    val group = child("Group")
    return GroupOptions(
        group?.getAttribute("Name").orEmpty(),
        group?.child("GroupExpressions")?.children("GroupExpression").orEmpty().map { it.textContent },
        child("SortExpressions")?.children("SortExpression").orEmpty().map {
            GroupSort(it.text("Value").orEmpty(),it.text("Direction") ?: "Ascending")
        },
        group?.child("Filters")?.children("Filter").orEmpty().map {
            GroupFilter(it.text("FilterExpression").orEmpty(),it.text("Operator").orEmpty(),
                it.child("FilterValues")?.children("FilterValue").orEmpty().map { value -> value.textContent })
        },
        group?.child("PageBreak")?.text("BreakLocation") ?: "None",
        group?.text("Parent").orEmpty(), child("Visibility")?.text("Hidden").orEmpty(),
        text("KeepTogether").toBoolean()
    )
}

internal class RdlcGroups(private val model: RdlcModel, internal val item: RdlcItem, val horizontal: Boolean) {
    private val axis = if (horizontal) "Column" else "Row"
    val root = requireNotNull(item.element.child("Tablix${axis}Hierarchy")?.child("TablixMembers")) {
        "The $axis hierarchy is missing."
    }
    private fun flatten(node: Element): List<Element> = node.children("TablixMember").flatMap { member ->
        listOf(member) + member.child("TablixMembers")?.let { flatten(it) }.orEmpty()
    }
    val members get() = flatten(root)
    val leaves get() = members.filter { it.child("TablixMembers") == null }
    private fun checkName(name: String, current: Element? = null) {
        require(name.matches(Regex("""\p{L}[\p{L}\p{N}_]*"""))) { "Choose a name starting with a letter." }
        val all = model.report.getElementsByTagNameNS(model.namespaceUri,"*")
        for (i in 0 until all.length) {
            val el = all.item(i) as Element
            if (el !== current && el.getAttribute("Name").equals(name,true))
                throw IllegalArgumentException("$name is already used in this report.")
        }
    }

    // Wrap existing members, keeping a one-to-one mapping of leaves to body rows/columns.
    fun wrap(member: Element, name: String, key: String, child: Boolean = false): Element {
        require(member in members)
        require(key.isNotBlank()) { "Enter a grouping expression." }
        checkName(name)
        val wrapper: Element
        if (child) {
            val current = member.groupOptions()
            require(current.keys.isNotEmpty()) { "Details must be the innermost member. Add a parent group instead." }
            val list = member.ensure("TablixMembers")
            val previous = list.children("TablixMember")
            wrapper = list.append("TablixMember")
            if (previous.isNotEmpty()) {
                val nested = wrapper.append("TablixMembers")
                previous.forEach { nested.appendChild(it) }
            }
        } else {
            require(member.child("KeepWithGroup") == null && member.child("RepeatOnNewPage") == null) {
                "Select the grouped member or detail row, not its repeating header."
            }
            val container = member.parentNode as Element
            wrapper = container.append("TablixMember")
            container.insertBefore(wrapper, member)
            wrapper.append("TablixMembers").appendChild(member)
        }
        configure(wrapper, GroupOptions(name,listOf(key)))
        return wrapper
    }

    fun configure(member: Element, options: GroupOptions) {
        require(member in members)
        val before = member.groupOptions()
        val existing = member.child("Group")
        if (before.name != options.name) checkName(options.name, existing)
        require(options.name.isNotBlank())
        require(options.keys.none { it.isBlank() } && options.sorting.none { it.expression.isBlank() })
        require(options.parent.isEmpty() || options.keys.size == 1) { "Recursive groups require exactly one group expression." }
        if (options.keys.isEmpty() && before.keys.isNotEmpty()) {
            require(!horizontal && member.child("TablixMembers") == null) { "Only a leaf row can become a details group." }
        }
        if (existing == null) {
            member.removeTag("KeepWithGroup")
            member.removeTag("RepeatOnNewPage")
        }
        val group = member.ensure("Group")
        group.setAttribute("Name", options.name)
        if (before.keys != options.keys) {
            group.removeTag("GroupExpressions")
            options.keys.forEach { group.ensure("GroupExpressions").append("GroupExpression").textContent = it }
        }
        if (before.sorting != options.sorting) {
            member.removeTag("SortExpressions")
            options.sorting.forEach {
                val sort = member.ensure("SortExpressions").append("SortExpression")
                sort.put("Value", it.expression)
                sort.put("Direction", it.direction)
            }
        }
        if (before.filters != options.filters) {
            val previous = group.child("Filters")?.children("Filter").orEmpty()
            group.removeTag("Filters")
            options.filters.forEachIndexed { i, f ->
                val filters = group.ensure("Filters")
                if (before.filters.getOrNull(i) == f) filters.appendChild(previous[i])
                else {
                    val filter = filters.append("Filter")
                    filter.put("FilterExpression", f.expression)
                    filter.put("Operator", f.operator)
                    f.values.forEach { filter.ensure("FilterValues").append("FilterValue").textContent = it }
                }
            }
        }
        if (before.pageBreak != options.pageBreak) {
            if (options.pageBreak == "None") group.removeTag("PageBreak")
            else group.ensure("PageBreak").put("BreakLocation", options.pageBreak)
        }
        if (before.parent != options.parent) group.optional("Parent",options.parent)
        if (before.keepTogether != options.keepTogether) member.put("KeepTogether",options.keepTogether.toString())
        if (before.hidden != options.hidden) {
            val visibility = member.ensure("Visibility")
            visibility.optional("Hidden",options.hidden)
            if (visibility.children().isEmpty()) member.removeChild(visibility)
        }
    }

    fun remove(member: Element) {
        require(member in members && member.child("Group") != null)
        require(member.child("TablixHeader") == null) { "This group has a matrix header. Edit it in Definition." }
        val nodes = member.child("TablixMembers")?.children("TablixMember").orEmpty()
        if (nodes.isEmpty()) {
            member.removeTag("Group")
            member.removeTag("SortExpressions")
            if ((member.parentNode as Element).children("TablixMember").none { it.child("Group") != null }) {
                (member.parentNode as Element).children("TablixMember").forEach {
                    it.removeTag("KeepWithGroup")
                    it.removeTag("RepeatOnNewPage")
                }
            }
        } else {
            val list = member.parentNode as Element
            nodes.forEach { list.insertBefore(it,member) }
            list.removeChild(member)
        }
    }

    // Insert a static member inside a dynamic row group and the matching physical row.
    fun addRow(member: Element, footer: Boolean, expressions: List<String>, repeatHeader: Boolean = false): Element {
        require(!horizontal && member in members && member.groupOptions().keys.isNotEmpty())
        val list = requireNotNull(member.child("TablixMembers")) { "Add a parent group around a detail row first." }
        val descendants = flatten(list).filter { it.child("TablixMembers") == null }
        require(descendants.isNotEmpty() && list.children().any { it.child("Group") != null }) {
            "A header or total needs a nested dynamic group."
        }
        val body = requireNotNull(item.element.child("TablixBody"))
        val rows = requireNotNull(body.child("TablixRows"))
        val all = rows.children("TablixRow")
        require(all.size == leaves.size && expressions.size == item.columnWidths.size)
        require(members.none { it.child("TablixHeader") != null } && item.cells.flatten().none { it.rowSpan > 1 }) {
            "Rows spanning multiple groups require the definition editor."
        }
        val index = if (footer) leaves.indexOf(descendants.last()) + 1 else leaves.indexOf(descendants.first())
        val anchor = all.getOrNull(index)
        val first = list.child("TablixMember")
        val added = list.append("TablixMember")
        if (!footer) list.insertBefore(added,first)
        added.put("KeepWithGroup",if (footer) "Before" else "After")
        if (!footer && repeatHeader) added.put("RepeatOnNewPage","true")
        val row = rows.append("TablixRow")
        rows.insertBefore(row,anchor)
        row.putSize("Height",24.0)
        val cells = row.append("TablixCells")
        expressions.forEach { value ->
            val text = cells.append("TablixCell").append("CellContents").newTextbox(model.uniqueName("Textbox"),value)
            val style = RdlcText(text)
            style.format("FontWeight","Bold")
            style.format("BackgroundColor",if (footer) "#E8EEF5" else "#DBEAFE")
        }
        item.table = RdlcTable(item.element)
        item.bounds.height = item.rowHeights.sum()
        if (item.parent == null && item.bounds.maxY > model.end(item.section))
            model.resizeBand(item.section,item.bounds.maxY - item.sectionOffset)
        return added
    }
}

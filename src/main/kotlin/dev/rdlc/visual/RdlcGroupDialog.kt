package dev.rdlc.visual

import org.w3c.dom.Element
import java.awt.*
import javax.swing.*
import javax.swing.table.DefaultTableModel
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath

private class MemberNode(val member: Element, val number: Int) : DefaultMutableTreeNode() {
    override fun toString(): String {
        val props = member.groupOptions()
        return when {
            props.name.isEmpty() -> "Static $number"
            props.keys.isEmpty() -> "${props.name} (details)"
            else -> props.name + "   " + props.keys.joinToString { designText(it) }
        }
    }
}

private class RuleGrid(columns: Array<String>, rows: List<Array<String>>, private val initial: Array<String>,
                       choices: Array<String>) : JPanel(BorderLayout()) {
    private val data = DefaultTableModel(columns,0)
    private val table = JTable(data)
    init {
        rows.forEach { data.addRow(it) }
        table.putClientProperty("terminateEditOnFocusLost",true)
        table.columnModel.getColumn(1).cellEditor = DefaultCellEditor(JComboBox(choices))
        table.preferredScrollableViewportSize = Dimension(510,120)
        add(JScrollPane(table))
        add(JPanel(FlowLayout(FlowLayout.LEADING)).apply {
            add(JButton("Add").apply { addActionListener { data.addRow(initial) } })
            add(JButton("Remove").apply { addActionListener {
                table.cellEditor?.stopCellEditing()
                table.selectedRows.sortedDescending().forEach { data.removeRow(it) }
            } })
        },BorderLayout.SOUTH)
    }
    fun rows(): List<List<String>> {
        table.cellEditor?.stopCellEditing()
        return (0 until data.rowCount).map { r -> (0 until data.columnCount).map { c -> data.getValueAt(r,c).toString() } }
    }
}

private class GroupForm(val initial: GroupOptions, fields: List<String>) : JTabbedPane() {
    val name = JTextField(initial.name,22)
    val keys = JTextArea(initial.keys.joinToString("\n"),4,38)
    val recursiveParent = JTextField(initial.parent)
    val hidden = JTextField(initial.hidden)
    val keep = JCheckBox("Keep group together",initial.keepTogether)
    val page = JComboBox(arrayOf("None","Between","Start","End","StartAndEnd")).apply { selectedItem = initial.pageBreak }
    val sort = RuleGrid(arrayOf("Expression","Direction"),initial.sorting.map { arrayOf(it.expression,it.direction) },
        arrayOf(initial.keys.firstOrNull() ?: fields.firstOrNull().orEmpty(),"Ascending"),arrayOf("Ascending","Descending"))
    val filters = RuleGrid(arrayOf("Expression","Operator","Values (separate with |)"),
        initial.filters.map { arrayOf(it.expression,it.operator,it.values.joinToString("|")) },
        arrayOf(fields.firstOrNull().orEmpty(),"Equal",""),
        arrayOf("Equal","Like","NotEqual","GreaterThan","GreaterThanOrEqual","LessThan","LessThanOrEqual",
            "TopN","BottomN","TopPercent","BottomPercent","In","Between"))
    init {
        val body = JPanel(GridBagLayout())
        val gbc = GridBagConstraints().apply { fill = GridBagConstraints.HORIZONTAL; insets = Insets(4,5,4,5) }
        fun row(label: String, input: JComponent) {
            gbc.gridy++
            gbc.gridx = 0
            gbc.weightx = 0.0
            body.add(JLabel(label),gbc)
            gbc.gridx = 1
            gbc.weightx = 1.0
            body.add(input,gbc)
        }
        row("Name",name)
        row("Group by",JScrollPane(keys))
        row("",JLabel("One expression per line. Leave empty for a details row."))
        val field = JComboBox(fields.toTypedArray())
        row("Dataset field",JPanel(BorderLayout()).apply {
            add(field)
            add(JButton("Add key").apply { addActionListener {
                val expr = field.selectedItem ?: return@addActionListener
                keys.append((if (keys.text.isBlank()) "" else "\n") + expr)
            } },BorderLayout.EAST)
        })
        row("Recursive parent", recursiveParent)
        row("Hidden",hidden)
        row("Page break",page)
        row("",keep)
        addTab("General",body)
        addTab("Sorting",sort)
        addTab("Filters",filters)
    }
    fun read(): GroupOptions {
        val sorts = sort.rows().map { GroupSort(it[0],it[1]) }
        val rules = filters.rows().mapIndexed { i, row ->
            require(row.first().isNotBlank()) { "A filter expression is required." }
            val prior = initial.filters.getOrNull(i)
            val values = if (prior != null && row[2] == prior.values.joinToString("|")) prior.values
                else if (row[1] in listOf("Between","In")) row[2].split('|') else listOf(row[2])
            require(row[1] != "Between" || values.size == 2) { "Between requires two values separated by |." }
            GroupFilter(row[0],row[1],values)
        }
        return GroupOptions(name.text.trim(),keys.text.lines().filter { it.isNotBlank() },sorts,rules,
            page.selectedItem.toString(),recursiveParent.text,hidden.text,keep.isSelected)
    }
}

internal class RdlcGroupDialog(private val draft: RdlcModel, private val item: RdlcItem) : JPanel(BorderLayout(4,4)) {
    private val axes = listOf(RdlcGroups(draft,item,false),RdlcGroups(draft,item,true))
    private val trees = listOf(JTree(),JTree())
    private val fields = draft.data.values.flatten().filter { it.dataset == item.table?.dataset }.map { it.expression }
    private val message = JLabel("Choose a member. Add a parent around Details to group individual records.")
    init {
        preferredSize = Dimension(850,446)
        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT,axisPanel(0),axisPanel(1)).apply { dividerLocation = 420 }
        add(split)
        add(message,BorderLayout.SOUTH)
        axes.indices.forEach { refresh(it) }
    }

    private fun refresh(i: Int, selected: Element? = null) {
        val tree = trees[i]
        val root = DefaultMutableTreeNode("Members")
        var focus: MemberNode? = null
        var number = 0
        fun fill(list: Element, parent: DefaultMutableTreeNode) {
            list.children("TablixMember").forEach { member ->
                val node = MemberNode(member,++number)
                parent.add(node)
                if (selected === member || (focus == null && member.child("Group") != null)) focus = node
                member.child("TablixMembers")?.let { fill(it,node) }
            }
        }
        fill(axes[i].root,root)
        tree.isRootVisible = false
        tree.showsRootHandles = true
        tree.model = DefaultTreeModel(root)
        var r = 0
        while (r < tree.rowCount) tree.expandRow(r++)
        val path = focus?.let { TreePath(it.path) } ?: tree.getPathForRow(0)
        tree.selectionPath = path
        tree.scrollPathToVisible(path)
    }

    private fun axisPanel(i: Int): JPanel {
        val group = axes[i]
        val buttons = JPanel(GridLayout(0,2,4,4))
        fun action(title: String, change: (Element) -> Element?) {
            buttons.add(JButton(title).apply { addActionListener {
                val member = (trees[i].lastSelectedPathComponent as? MemberNode)?.member ?: return@addActionListener
                try {
                    val result = change(member) ?: return@addActionListener
                    refresh(i,result)
                    message.text = "Changes are staged. Choose OK to apply them together."
                } catch (e: IllegalArgumentException) { message.text = e.message }
            } })
        }
        fun edit(member: Element, operation: String): Element? {
            val current = member.groupOptions()
            val properties = operation == "Properties"
            val options = if (properties && current.name.isNotEmpty()) current else
                GroupOptions(draft.uniqueName(if (i==0) "RowGroup" else "ColumnGroup"),
                    listOf(fields.firstOrNull() ?: "=1"))
            val form = GroupForm(options,fields)
            if (properties && current.name.isNotEmpty()) form.name.isEditable = false
            while (JOptionPane.showConfirmDialog(this,form,operation,JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.PLAIN_MESSAGE) == JOptionPane.OK_OPTION) {
                try {
                    val result = form.read()
                    require(result.keys.isNotEmpty() || i == 0 && properties) { "Enter a grouping expression." }
                    require(result.parent.isEmpty() || result.keys.size == 1) { "Recursive groups require a single expression." }
                    require(result.sorting.none { it.expression.isBlank() }) { "Enter each sort expression." }
                    val target = if (properties) member else group.wrap(member,result.name,result.keys.first(),operation == "Add child")
                    group.configure(target,result)
                    return target
                } catch (e: IllegalArgumentException) { JOptionPane.showMessageDialog(this,e.message) }
            }
            return null
        }
        action("Add parent") { edit(it,"Add parent") }
        action("Add child") { edit(it,"Add child") }
        action("Properties") { edit(it,"Properties") }
        action("Remove group") {
            if (JOptionPane.showConfirmDialog(this,"Remove grouping and keep the body cells?",
                    "Remove group",JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return@action null
            group.remove(it)
            group.root
        }
        if (i == 0) action("Repeat rows…") { member ->
            require(member.child("Group") == null) { "Choose a static header or footer row." }
            val position = JComboBox(arrayOf("None","After","Before")).apply {
                selectedItem = member.text("KeepWithGroup") ?: "None"
            }
            val repeat = JCheckBox("Repeat on new pages",member.text("RepeatOnNewPage").toBoolean())
            val form = JPanel(GridLayout(0,1,3,3)).apply {
                add(JLabel("Keep with the dynamic group after or before this row"))
                add(position)
                add(repeat)
                add(JLabel("Adjacent rows kept with the same group repeat together."))
            }
            if (JOptionPane.showConfirmDialog(this,form,"Static member",JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return@action null
            val keep = position.selectedItem.toString()
            require(!repeat.isSelected || keep != "None") { "Set Keep with group to Before or After to repeat rows." }
            val list = (member.parentNode as Element).children("TablixMember")
            val index = list.indexOf(member)
            if (keep != "None") {
                val step = if (keep == "After") 1 else -1
                var at = index + step
                while (at in list.indices && list[at].text("KeepWithGroup") == keep) at += step
                require(list.getOrNull(at)?.child("Group") != null) { "There is no adjacent dynamic group in this direction." }
            }
            member.put("KeepWithGroup",keep)
            member.put("RepeatOnNewPage",repeat.isSelected.toString())
            if (keep != "None") for (step in listOf(-1,1)) {
                var at = index + step
                while (at in list.indices && list[at].text("KeepWithGroup") == keep) {
                    list[at].put("RepeatOnNewPage",repeat.isSelected.toString())
                    at += step
                }
            }
            member
        }
        if (i == 0) for (footer in listOf(false,true)) {
            action(if (footer) "Add totals…" else "Add header…") { member ->
                val rows = JPanel(GridLayout(0,1,3,3))
                val key = member.groupOptions().keys.firstOrNull().orEmpty()
                val boxes = List(item.columnWidths.size) { c ->
                    val default = when {
                        !footer && c == 0 -> key
                        footer && c == 0 -> "Total"
                        else -> ""
                    }
                    val candidates = if (footer) fields.flatMap { field ->
                        listOf("Sum","Avg","Count","Min","Max").map { fn -> "=$fn(${field.removePrefix("=")})" }
                    } else fields
                    JComboBox((listOf(default,"") + candidates).distinct().toTypedArray()).apply {
                        isEditable = true
                        val box = this
                        rows.add(JPanel(BorderLayout()).apply {
                            add(JLabel("Column ${c+1}   "),BorderLayout.WEST)
                            add(box,BorderLayout.CENTER)
                        })
                    }
                }
                val repeat = JCheckBox("Repeat header on new pages",true)
                if (!footer) rows.add(repeat)
                val form = JScrollPane(rows).apply { preferredSize = Dimension(480,minOf(410,rows.preferredSize.height+15)) }
                if (JOptionPane.showConfirmDialog(this,form,"Group row",JOptionPane.OK_CANCEL_OPTION,
                        JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return@action null
                group.addRow(member,footer,boxes.map { it.editor.item.toString() },repeat.isSelected)
                member
            }
        }
        return JPanel(BorderLayout(4,4)).apply {
            border = BorderFactory.createTitledBorder(if (i == 0) "Row Groups" else "Column Groups")
            add(JScrollPane(trees[i]))
            add(buttons,BorderLayout.SOUTH)
        }
    }
}

internal fun RdlcDesigner.groupDialog() {
    val selected = canvas.selected ?: return
    val xml = model.toXml() ?: return
    val draft = RdlcModel().apply { load(xml,true,model.sectionIndex) }
    val item = draft.items.firstOrNull { it.id == selected.id && it.table != null } ?: return
    val dialog = try { RdlcGroupDialog(draft,item) }
        catch (e: IllegalArgumentException) { return message(e.message.orEmpty()) }
    if (JOptionPane.showConfirmDialog(this,dialog,"Tablix groups · ${item.id}",JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return
    if (model.toXml() != xml) return message("The report changed. Reopen Groups.")
    val result = draft.toXml() ?: return
    if (result == xml) return
    load(result)
    canvas.commit()
}

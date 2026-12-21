package dev.rdlc.visual

import org.w3c.dom.Element
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.GridLayout
import javax.swing.*
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath

// The catalog describes nested types, not just element names. For example, a chart's
// Group and a textbox's TextRun have different choices even when both contain Style.
internal object RdlcCatalog {
    val types by lazy {
        requireNotNull(javaClass.getResourceAsStream("/rdlc-2016-catalog.txt")).bufferedReader().useLines { lines ->
            lines.associate { line ->
                val fields = line.split(' ')
                fields.first() to fields.drop(1).associate { it.substringBefore(':') to it.substringAfter(':', "") }
            }
        }
    }
    fun options(type: String) = types[type].orEmpty()
}

private class DefinitionNode(val element: Element, val type: String) : DefaultMutableTreeNode() {
    override fun toString(): String {
        val name = element.getAttribute("Name")
        val label = if (name.isNotEmpty()) name else if (childCount == 0) element.textContent.take(70) else ""
        return element.localName + if (label.isEmpty()) "" else "   $label"
    }
    fun populate() {
        element.children().forEach { child ->
            val kind = RdlcCatalog.options(type)[child.localName].orEmpty()
            add(DefinitionNode(child, kind).apply { populate() })
        }
    }
}

// Work on a separate DOM until OK. Cancel never mutates the canvas or the IDE document.
internal class RdlcDefinition(private val draft: RdlcModel, selectedName: String?) : JPanel(BorderLayout(6,6)) {
    private val root = DefinitionNode(draft.report, "Report").apply { populate() }
    private val nodes = DefaultTreeModel(root)
    private val tree = JTree(nodes)
    private val value = JTextArea(7, 32).apply { lineWrap = true; wrapStyleWord = true }
    private val attributes = JPanel(GridLayout(0, 2, 5, 4))
    private val keys = linkedMapOf<String, JTextField>()
    private val choices = JComboBox<String>()
    private val addButton = JButton("Add")
    private val deleteButton = JButton("Remove")
    private val heading = JLabel()
    private var active: DefinitionNode? = null
    init {
        preferredSize = Dimension(870, 530)
        val controls = JPanel(BorderLayout(6,6)).apply {
            val top = JPanel(BorderLayout(4, 8))
            top.add(heading, BorderLayout.NORTH)
            top.add(attributes)
            add(top, BorderLayout.NORTH)
            add(JScrollPane(value))
            add(JPanel(BorderLayout(4,4)).apply {
                add(choices)
                add(addButton, BorderLayout.EAST)
                add(deleteButton, BorderLayout.SOUTH)
            }, BorderLayout.SOUTH)
        }
        add(JSplitPane(JSplitPane.HORIZONTAL_SPLIT, JScrollPane(tree), controls).apply { dividerLocation = 410 })
        add(JLabel("Edit report properties, data, groups, actions and expressions. Check required values and references before applying."), BorderLayout.SOUTH)
        tree.addTreeSelectionListener {
            saveValue()
            val node = tree.lastSelectedPathComponent as? DefinitionNode ?: return@addTreeSelectionListener
            active = node
            val el = node.element
            heading.text = el.localName
            val options = RdlcCatalog.options(node.type)
            val children = options.keys.filterNot { it.startsWith('@') }
            attributes.removeAll()
            keys.clear()
            options.keys.filter { it.startsWith('@') }.forEach {
                val name = it.drop(1)
                val input = JTextField(el.getAttribute(name))
                attributes.add(JLabel(name))
                attributes.add(input)
                keys[name] = input
            }
            attributes.revalidate()
            attributes.repaint()
            value.isEditable = children.isEmpty() && !node.children().hasMoreElements() && !el.hasForeignChildren()
            value.text = if (value.isEditable) el.textContent else ""
            value.caretPosition = 0
            choices.model = DefaultComboBoxModel(children.sorted().toTypedArray())
            choices.isEnabled = children.isNotEmpty()
            addButton.isEnabled = choices.isEnabled && draft.namespaceUri?.contains("/2016/") == true
            deleteButton.isEnabled = node !== root
        }
        addButton.addActionListener {
            val node = active ?: return@addActionListener
            val key = choices.selectedItem as? String ?: return@addActionListener
            saveValue()
            val kind = RdlcCatalog.options(node.type)[key].orEmpty()
            val el = node.element.append(key)
            if ("@Name" in RdlcCatalog.options(kind)) el.setAttribute("Name", draft.uniqueName(key))
            val next = DefinitionNode(el, kind)
            nodes.insertNodeInto(next, node, node.childCount)
            focus(next)
        }
        deleteButton.addActionListener {
            val node = active ?: return@addActionListener
            val parent = node.parent as? DefinitionNode ?: return@addActionListener
            if (JOptionPane.showConfirmDialog(this, "Remove ${node.element.localName} and all its children?",
                    "Report definition", JOptionPane.OK_CANCEL_OPTION) != JOptionPane.OK_OPTION) return@addActionListener
            active = null
            parent.element.removeChild(node.element)
            nodes.removeNodeFromParent(node)
            focus(parent)
        }
        val match = if (selectedName.isNullOrEmpty()) null else root.preorderEnumeration().asSequence()
            .filterIsInstance<DefinitionNode>().firstOrNull { it.element.getAttribute("Name") == selectedName }
        focus(match ?: root)
    }
    private fun Element.hasForeignChildren(): Boolean {
        var node = firstChild
        while (node != null) {
            if (node is Element && node.namespaceURI != namespaceURI) return true
            node = node.nextSibling
        }
        return false
    }
    private fun focus(node: DefinitionNode) {
        val path = TreePath(node.path)
        tree.selectionPath = path
        tree.scrollPathToVisible(path)
        tree.expandPath(path)
    }
    fun saveValue() {
        val node = active ?: return
        val el = node.element
        keys.forEach { (key, field) ->
            if (el.getAttribute(key) != field.text) {
                if (field.text.isEmpty()) el.removeAttribute(key) else el.setAttribute(key, field.text)
            }
        }
        if (value.isEditable && el.textContent != value.text) el.textContent = value.text
        nodes.nodeChanged(node)
    }
}

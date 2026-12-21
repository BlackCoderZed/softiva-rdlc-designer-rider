package dev.rdlc.visual

import org.w3c.dom.Element

// Only the preview copy can be adjusted. Unknown expressions remain unchanged so
// LocalReport can diagnose them. Page-dependent body visibility cannot be paginated.
internal class PreviewCompatibility(xml: String) {
    private val copy = RdlcModel().apply { load(xml) }
    private val visibility = mutableListOf<Pair<Element,Boolean>>()
    private val repeat = mutableListOf<Element>()
    val needed get() = visibility.isNotEmpty() || repeat.isNotEmpty()
    val summary get() = "Body page conditions: ${visibility.size}. Inconsistent repeating rows: ${repeat.size}."
    init {
        fun inspect(element: Element, body: Boolean) {
            if (body && element.localName == "Hidden") {
                when (element.textContent.filterNot { it.isWhitespace() }.lowercase()) {
                    "=iif(globals!pagenumber<>1,false,true)" -> visibility.add(element to true)
                    "=globals!pagenumber<>globals!totalpages" -> visibility.add(element to false)
                }
            }
            if (element.localName == "TablixMembers") {
                val adjacent = mutableListOf<Element>()
                fun flush() {
                    if (adjacent.any { it.text("RepeatOnNewPage").toBoolean() }) {
                        repeat += adjacent.filterNot { it.text("RepeatOnNewPage").toBoolean() }
                    }
                    adjacent.clear()
                }
                element.children("TablixMember").forEach { member ->
                    val keep = member.text("KeepWithGroup")
                    if (keep != adjacent.firstOrNull()?.text("KeepWithGroup")) flush()
                    if (keep == "Before" || keep == "After") adjacent.add(member)
                }
                flush()
            }
            element.children().forEach { inspect(it,body || element.localName == "Body") }
        }
        if (copy.valid) inspect(copy.report,false)
    }
    fun adjusted(first: Boolean, last: Boolean): String {
        visibility.forEach { (node,header) -> node.textContent = (if (header) first else !last).toString() }
        repeat.forEach { it.put("RepeatOnNewPage","true") }
        return checkNotNull(copy.toXml())
    }
}

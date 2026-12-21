package dev.rdlc.visual

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import javax.swing.SwingUtilities

class DesignerTest {
    private fun report() = RdlcModel().apply { load(EMPTY_REPORT, compact = true) }
    private fun RdlcModel.reopen() = RdlcModel().also { it.load(toXml()!!, compact = true); assertTrue(it.valid, it.error) }

    @Test fun blankReportCreationAndRenamePreserveIdentity() {
        val m = report()
        val a = m.addItem("TextBox", 12.0, 10.0)
        val b = m.addItem("TextBox", 12.0, 60.0)
        b.value = "=ReportItems!${a.id}.Value"
        assertFalse(m.rename(a, b.id))
        assertTrue(m.rename(a, "Title"))
        assertEquals("=ReportItems!Title.Value", b.value)
        a.value = "Title & details"
        a.text!!.format("FontWeight", "Bold")
        a.text.format("TextAlign", "Center")
        a.text.format("BackgroundColor", "#abcdef")
        val r = m.reopen()
        assertEquals(2, r.items.size)
        assertEquals("Title", r.items.first().id)
        assertTrue(r.items.first().style.bold)
        assertEquals("Center", r.items.first().style.textAlign)
        assertEquals("Title & details", r.items.first().value)
        assertEquals(m.toXml(), r.toXml())
        r.remove(r.items.first())
        assertEquals(1, r.reopen().items.size)
    }

    @Test fun preservesNestedRunsAndNamespacedMetadata() {
        val m = RdlcModel()
        m.load("""<r:Report xmlns:r="urn:rdlc" xmlns:d="urn:design"><r:Body><r:ReportItems>
            <r:Rectangle Name="Box"><r:ReportItems><r:Textbox Name="Title">
            <r:Paragraphs><r:Paragraph><r:TextRuns>
            <r:TextRun><r:Value>A</r:Value></r:TextRun><r:TextRun><r:Value>B</r:Value></r:TextRun>
            </r:TextRuns></r:Paragraph></r:Paragraphs><d:Value>Original</d:Value>
            <r:Width>3cm</r:Width></r:Textbox></r:ReportItems><r:Left>1in</r:Left></r:Rectangle>
            </r:ReportItems></r:Body></r:Report>""")
        val child = m.items.last()
        child.bounds.x = 24.0
        child.bounds.y = 12.0
        child.value = "Do not flatten"
        val xml = m.toXml()!!
        assertTrue(xml.contains("<r:Width>3cm</r:Width>"))
        assertTrue(xml.contains("<d:Value>Original</d:Value>"))
        val saved = m.reopen().items.last()
        assertEquals(120.0, saved.absoluteX)
        assertEquals(12.0, saved.absoluteY)
        assertEquals("AB", saved.value)
    }

    @Test fun invalidAndUnsafeXmlDisablesWriteback() {
        val m = report()
        listOf("<Report>", "<NotReport/>", "<!DOCTYPE Report><Report><Body/></Report>").forEach {
            m.load(it)
            assertNotNull(m.error)
            assertFalse(m.valid)
            assertNull(m.toXml())
        }
    }

    @Test fun sectionsMarginsAndBandLocalMovement() {
        val m = report()
        m.load(EMPTY_REPORT.replace("<Width>6.5in</Width>", ""), true)
        assertEquals(624.0, m.reportWidth)
        m.resizeBand(RdlcSection.PAGE_HEADER, 48.0)
        m.resizeBand(RdlcSection.PAGE_FOOTER, 48.0)
        val body = m.addItem("TextBox", 0.0, 10.0)
        val footer = m.addItem("TextBox", 0.0, 8.0, RdlcSection.PAGE_FOOTER)
        m.resizeBand(RdlcSection.PAGE_HEADER, 80.0)
        assertEquals(90.0, body.absoluteY, .001)
        m.resizeBand(RdlcSection.BODY, 560.0)
        assertEquals(648.0, footer.absoluteY, .001)
        body.bounds.width = 900.0
        body.bounds.y = -50.0
        m.constrain(body)
        assertEquals(80.0, body.bounds.y)
        val saved = m.reopen().items.last()
        assertEquals(8.0, saved.bounds.y - saved.sectionOffset, .001)
    }

    @Test fun tableStructureCellsAndDataRoundTrip() {
        val m = report()
        m.addDataset("Orders", listOf("Price","Product"))
        m.addParameter("Title", "String", "Title", "Receipt")
        val r = m.reopen()
        val item = r.addItem("Table", 0.0, 0.0)
        assertEquals("Orders", item.table!!.dataset)
        item.cells[1][1].value = "=Fields!Price.Value"
        item.cells[1][1].text!!.format("FontStyle", "Italic")
        item.bounds.width = 432.0
        val saved = r.reopen()
        val t = saved.items.single().table!!
        assertEquals(432.0, t.widths.sum(), .001)
        assertFalse(t.canChange(false, 1, true))
        t.change(saved, true, 0, false)
        val next = saved.reopen()
        val table = next.items.single().table!!
        assertEquals(4, table.cells.first().size)
        assertEquals("[Price]", table.cells[1][2].text!!.display)
        assertTrue(table.cells[1][2].style.italic)
        assertEquals(4, next.items.single().element.child("TablixColumnHierarchy")!!.child("TablixMembers")!!.children().size)
        next.sample(mapOf("Orders/=Fields!Price.Value" to "7.20"))
        assertEquals("7.20", table.cells[1][2].value)
        table.change(next, true, 0, true)
        assertEquals(3, next.reopen().items.single().columnWidths.size)
    }

    @Test fun mergedCellsHaveOneHitTargetAndInferMissingSize() {
        val m = report()
        val item = m.addItem("Table", 0.0, 0.0)
        item.element.removeChild(item.element.child("Width"))
        item.element.removeChild(item.element.child("Height"))
        item.cells.first().first().element.ensure("CellContents").put("ColSpan","2")
        val t = m.reopen().items.single()
        assertEquals(288.0, t.bounds.width)
        val layout = t.table!!.layout(t.bounds)
        assertEquals(5, layout.size)
        assertEquals(192.0, layout[t.cells.first().first()]!!.width)
        assertFalse(t.table!!.canChange(true, 1, false))
    }

    @Test fun canvasDragAndInlineEditingAtZoom() {
        SwingUtilities.invokeAndWait {
            val m = report()
            val canvas = RdlcCanvas(m)
            val item = m.addItem("TextBox", 12.0, 12.0)
            canvas.zoom = 2.0
            var commands = 0
            canvas.onModelChanged = { commands++; m.toXml() }
            fun mouse(id: Int, x: Int, y: Int) {
                canvas.dispatchEvent(MouseEvent(canvas, id, 0, 0, RdlcCanvas.PAGE_X + x, RdlcCanvas.PAGE_Y + y,
                    1, false, MouseEvent.BUTTON1))
            }
            mouse(MouseEvent.MOUSE_PRESSED, 40,40)
            mouse(MouseEvent.MOUSE_DRAGGED, 50,50)
            mouse(MouseEvent.MOUSE_DRAGGED, 70,70)
            assertEquals(0, commands)
            mouse(MouseEvent.MOUSE_RELEASED, 70,70)
            assertEquals(1, commands)
            assertEquals(27.0, item.bounds.x)
            assertTrue(item in canvas.selectedItems)
            canvas.editText()
            (canvas.getComponent(0) as javax.swing.JTextArea).text = "Updated"
            canvas.finishEdit(true)
            assertEquals("Updated", m.reopen().items.single().value)
            assertTrue(canvas.copyItems())
            canvas.pasteItems()
            assertEquals(2, m.reopen().items.map { it.id }.distinct().size)
            canvas.deleteSelection()
            assertEquals(1, m.reopen().items.size)
        }
    }

    @Test fun designerPaintAndDefinitionCatalog() {
        SwingUtilities.invokeAndWait {
            val designer = RdlcDesigner()
            designer.load(EMPTY_REPORT)
            val m = designer.model
            for (type in listOf("TextBox","Rectangle","Line","Image","Subreport","Table","Matrix","List","Chart","GaugePanel","Map")) {
                val item = m.addItem(type, 0.0, 0.0)
                designer.canvas.select(item)
                val typeName = RdlcCatalog.options("ReportItemsType")[item.element.localName]
                assertNotNull(typeName)
                assertTrue(RdlcCatalog.options(typeName!!).containsKey("@Name"))
            }
            val r = m.reopen()
            val before = r.toXml()
            RdlcDefinition(r, r.items[0].id).saveValue()
            assertEquals(before, r.toXml())
            val g = BufferedImage(900,800,BufferedImage.TYPE_INT_RGB).createGraphics()
            designer.canvas.setSize(900,800)
            designer.canvas.paint(g)
            g.dispose()
        }
    }
}

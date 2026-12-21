package dev.rdlc.visual

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.nio.file.Path
import javax.swing.SwingUtilities

class ExecutionTest {
    private val engine = RdlcExecution(Path.of(System.getProperty("rdlc.renderer","build/renderer")))
    private fun report(): RdlcModel {
        val report = RdlcModel().apply { load(EMPTY_REPORT,true) }
        report.addDataset("Orders",listOf("Region","Product","Amount"))
        report.addParameter("Title","String","Title","Default")
        report.load(report.toXml()!!,true)
        report.addItem("TextBox",0.0,0.0,width = 422.0).value = """=UCase(Parameters!Title.Value) & " " & CountRows("Orders")"""
        val item = report.addItem("Table",0.0,32.0)
        listOf("Region","Product","Amount").forEachIndexed { i,key ->
            item.cells[0][i].value = key
            item.cells[1][i].value = "=Fields!$key.Value"
        }
        return report
    }
    private fun input(model: RdlcModel) = ReportInput(model.toXml()!!,mapOf("Orders" to
        "Region,Product,Amount\nSouth,Mug,24\nNorth,Pen,12\nNorth,Paper,5\nWest,Excluded,8"),
        mapOf("Title" to listOf("Orders")))
    private fun pdfText(bytes: ByteArray): String {
        val reader = ProcessBuilder("/usr/bin/pdftotext","-layout","-","-").start()
        reader.outputStream.use { it.write(bytes) }
        val text = reader.inputStream.bufferedReader().readText()
        assertEquals(0,reader.waitFor())
        return text
    }

    @Test fun expressionProcessingGroupsPageBreaksAndPdfPreview() {
        val model = report()
        val item = model.items.last()
        val groups = RdlcGroups(model,item,false)
        val region = "=Fields!Region.Value"
        val parent = groups.wrap(groups.members.last(),"RegionGroup",region)
        groups.configure(parent,GroupOptions("RegionGroup",listOf(region),listOf(GroupSort(region,"Ascending")),
            listOf(GroupFilter(region,"NotEqual",listOf("West"))),"Between"))
        groups.addRow(parent,false,listOf(region,"",""),true)
        groups.addRow(parent,true,listOf("Total","","=Sum(Fields!Amount.Value)"))
        assertEquals(4,groups.leaves.size)
        val data = input(model)
        val rendered = engine.render(data)
        assertEquals(2,engine.pageCount(rendered.bytes))
        assertTrue(engine.page(rendered.bytes,2,720).height > 400)
        val text = pdfText(rendered.bytes)
        assertTrue(text.contains("ORDERS 4"),text)
        assertTrue(text.contains("17") && text.contains("24"),text)
        assertTrue(text.indexOf("North") in 0 until text.indexOf("South"),text)
        assertFalse(text.contains("Excluded"))
        assertFalse(text.contains("#Error"))
        assertEquals(data.xml,model.toXml())
    }

    @Test fun matrixHierarchyEditingKeepsLeavesAndMetadata() {
        val model = report()
        val matrix = model.addItem("Matrix",0.0,140.0)
        val groups = RdlcGroups(model,matrix,true)
        val leaf = groups.leaves.last()
        val parent = groups.wrap(leaf,"Category","=Fields!Product.Value")
        val child = groups.wrap(parent,"Area","=Fields!Region.Value",true)
        assertEquals(2,groups.leaves.size)
        assertEquals(listOf("Category","Area","ColumnGroup1"),matrix.table!!.groups(true))
        child.ensure("Group").put("PageName","Existing")
        groups.configure(child,child.groupOptions().copy(keepTogether = true))
        assertEquals("Existing",child.child("Group")!!.text("PageName"))
        assertThrows(IllegalArgumentException::class.java) { groups.wrap(parent,"Area","=1") }
        groups.remove(child)
        groups.remove(parent)
        assertEquals(2,groups.leaves.size)
        assertEquals(listOf("ColumnGroup1"),matrix.table!!.groups(true))
        SwingUtilities.invokeAndWait {
            RdlcGroupDialog(model,matrix)
            RdlcViewer(model,model.toXml()!!,PreviewState(),engine).close()
        }
    }

    @Test fun jsonDataAndOfficeExports() {
        val model = report()
        val snapshot = input(model).copy(datasets = mapOf("Orders" to """[{"Region":"West","Product":"A&B","Amount":49.5}]"""))
        val text = pdfText(engine.render(snapshot).bytes)
        assertTrue(text.contains("A&B") && text.contains("49.5"),text)
        for (format in listOf(Export.Excel,Export.Word)) {
            val bytes = engine.render(snapshot,format).bytes
            assertEquals("PK",bytes.copyOf(2).decodeToString())
        }
    }

    @Test fun rejectsMismatchedDataWithUsefulError() {
        val error = assertThrows(IllegalStateException::class.java) {
            engine.render(input(report()).copy(datasets = mapOf("Orders" to "Bad\nValue")))
        }
        assertTrue(error.message.orEmpty().contains("needs a column"),error.message)
    }
}

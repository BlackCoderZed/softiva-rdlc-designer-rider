package dev.rdlc.visual

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.sql.SQLException
import java.util.Properties
import javax.swing.*

class WorkflowTest {
    private val renderer = RdlcExecution(Path.of(System.getProperty("rdlc.renderer","build/renderer")))
    private val drivers = renderer.engine.resolveSibling("drivers")
    private fun model() = RdlcModel().apply {
        load(EMPTY_REPORT)
        addDataset("Orders",listOf("Product","Amount"))
        load(toXml()!!)
    }
    @Test fun liveQueryAndMetadata(@TempDir dir: Path) {
        Provider.entries.forEach { assertNotNull(it.load(drivers)) }
        val path = dir.resolve("test orders.db")
        Provider.SQLite.load(drivers).connect("jdbc:sqlite:$path",Properties()).use { db ->
            db.createStatement().use {
                it.execute("create table Sales (Product text, Amount integer)")
                it.execute("insert into Sales values ('Blue, pen', 10), ('Hat', 20), ('Bag', 30)")
            }
        }
        ConnectionSpec(Provider.SQLite,path.toString()).connect(drivers,charArrayOf()).use { db ->
            val table = db.catalogTables().single()
            assertEquals(listOf("Product","Amount"),db.columnNames(table))
            val query = table.select(listOf("Product","Amount"))+" WHERE Product <> ?"
            val rows = db.readQuery(query,listOf("Hat"),1)
            assertTrue(rows.truncated)
            assertTrue("Blue, pen" in rows.json())
            assertEquals("System.Int32",rows.columns[1].type)
            val m = RdlcModel().apply { load(EMPTY_REPORT); addQueryDataset("Sales",rows,query); load(toXml()!!) }
            assertEquals(listOf("Sales"),m.datasets)
            assertFalse(m.toXml()!!.contains(path.toString()))
            assertFalse(m.toXml()!!.contains("Blue, pen"))
            assertThrows(IllegalArgumentException::class.java) { db.readQuery("SELECT 1; DELETE FROM Sales",emptyList(),1) }
            assertThrows(SQLException::class.java) { db.createStatement().use { it.execute("delete from Sales") } }
        }
    }

    @Test fun queryWizardReadsAndAppliesRows(@TempDir dir: Path) {
        val path = dir.resolve("wizard.db")
        Provider.SQLite.load(drivers).connect("jdbc:sqlite:$path",Properties()).use { db ->
            db.createStatement().use {
                it.execute("create table Orders (Item text)")
                it.execute("insert into Orders values ('Paper')")
            }
        }
        fun buttons(root: java.awt.Container): List<JButton> = root.components.flatMap { c ->
            when (c) {
                is JButton -> listOf(c)
                is java.awt.Container -> buttons(c)
                else -> emptyList()
            }
        }
        val setup = QuerySetup(ConnectionSpec(Provider.SQLite,path.toString()),"SELECT Item FROM Orders")
        lateinit var controls: List<JButton>
        var output: QueryRows? = null
        SwingUtilities.invokeAndWait {
            val dialog = RdlcQueryDialog(drivers,setup,"Orders") { _,_,rows -> output = rows }
            controls = buttons(dialog)
            controls.single { it.text=="Run SELECT" }.doClick()
        }
        val end = System.nanoTime() + 15_000_000_000L
        while (System.nanoTime() < end) {
            var ready = false
            SwingUtilities.invokeAndWait {
                val apply = controls.single { it.text=="Use rows" }
                if (apply.isEnabled) { apply.doClick(); ready = true }
            }
            if (ready) break
            Thread.sleep(50)
        }
        assertEquals("Paper",output?.rows?.first()?.first())
    }

    @Test fun drillthroughCarriesRowAndLiteralValues() {
        val model = model()
        val table = model.addItem("Table",0.0,0.0)
        val box = table.cells[1][0].text!!
        box.value = "=Fields!Product.Value"
        val action = DrillAction("Item detail",mapOf("Product" to box.value,"Qty" to "=Fields!Amount.Value","Caption" to "A&B"))
        action.write(box.element)
        assertEquals(action,DrillAction.read(box.element.descendants("Drillthrough").single()))
        val xml = model.toXml()!!
        val input = ReportInput(DrillLinks.preview(xml),mapOf("Orders" to "Product,Amount\nBlue & red,24\n茶,17"),emptyMap())
        val hits = DrillLinks.hits(renderer.render(input).bytes)
        assertEquals(2,hits.size)
        assertEquals("Item detail",hits[0].action.target)
        assertEquals(mapOf("Product" to "Blue & red","Qty" to "24","Caption" to "A&B"),hits[0].action.args)
        assertEquals("茶",hits[1].action.args["Product"])
        assertTrue(hits[0].area.y < hits[1].area.y && hits[0].area.width > 0)
        assertEquals(xml,model.toXml())
        DrillAction("",emptyMap()).write(box.element)
        assertNull(box.element.child("ActionInfo"))
    }

    @Test fun visualDefinitionsAndRenderedOutput() {
        val model = model()
        val map = model.addItem("Map",0.0,0.0)
        val points = listOf(Vertex(4.0,40.0),Vertex(5.0,45.0),Vertex(8.0,42.0))
        val layers = map.element.append("MapLayers")
        map.element.child("MapViewport")!!.put("MapProjection","Mercator")
        GeoLayer("Area","Polygon","#B3E4DF",listOf(Feature("",points))).write(layers)
        GeoLayer("Road","Line","#194468",listOf(Feature("",points)),2.0).write(layers)
        GeoLayer("Stores","Point",TEAL,points.map { Feature("Store",listOf(it)) }).write(layers)
        val radial = model.addItem("GaugePanel",320.0,0.0)
        val meter = Meter("Radial","Orders","=Sum(Fields!Amount.Value)",0.0,100.0,20.0,TEAL,80.0,"Needle")
        meter.write(radial.element)
        val linear = model.addItem("GaugePanel",0.0,160.0)
        meter.copy(kind="Linear",pointer="Bar",expr="55").write(linear.element)
        val xml = model.toXml()!!
        val copy = RdlcModel().apply { load(xml) }
        assertEquals(3,copy.items[0].element.layers().size)
        assertEquals(points,copy.items[0].element.layers()[1].features.first().points)
        assertEquals(meter,Meter.read(copy.items[1].element))
        val data = ReportInput(xml,mapOf("Orders" to "Product,Amount\nA,22\nB,40"),emptyMap())
        val pdf = renderer.render(data)
        assertEquals(1,renderer.pageCount(pdf.bytes))
        val page = renderer.page(pdf.bytes,1,1100)
        val teal = java.awt.Color.decode(TEAL).rgb
        assertTrue((0 until page.height).sumOf { y -> (0 until page.width).count { x -> page.getRGB(x,y)==teal } } > 150)
        assertEquals(xml,model.toXml())
        SwingUtilities.invokeAndWait {
            MapEditor(map.element.cloneNode(true) as org.w3c.dom.Element)
            MeterEditor(model,meter)
            RdlcQueryDialog(drivers,null,null) { _,_,_ -> }
        }
    }
}

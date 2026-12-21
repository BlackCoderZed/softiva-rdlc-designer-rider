package dev.rdlc.visual

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color

class RdlcModelTest {
    @Test
    fun parsesAndSerializesReportItems() {
        val xml = """
            <Report xmlns="http://schemas.microsoft.com/sqlserver/reporting/2008/01/reportdefinition">
              <Width>8.5in</Width>
              <PageHeight>11in</PageHeight>
              <Body>
                <ReportItems>
                  <Textbox Name="Title">
                    <Top>0.25in</Top>
                    <Left>0.5in</Left>
                    <Width>3in</Width>
                    <Height>0.4in</Height>
                    <Value>Hello</Value>
                  </Textbox>
                </ReportItems>
              </Body>
            </Report>
        """.trimIndent()

        val model = RdlcModel()
        model.load(xml)

        assertEquals(1, model.items.size)
        assertEquals("Title", model.items.single().id)
        assertEquals("Hello", model.items.single().value)
        assertEquals(816.0, model.reportWidth)
        assertEquals(1056.0, model.reportHeight)

        model.items.single().value = "Updated"
        val serialized = model.toXml()
        assertTrue(serialized!!.contains("Updated"))
        assertTrue(serialized.contains("Textbox"))
    }

    @Test
    fun convertsCommonMeasures() {
        assertEquals(96.0, RdlcModel.measurePixels("1in"))
        assertEquals(37.7952755906, RdlcModel.measurePixels("1cm"), 0.0001)
        assertEquals("1.000in", RdlcModel.pixelsToInches(96.0))
    }

    @Test
    fun parsesReport2016ReportSectionsLayout() {
        val xml = """
            <Report xmlns="http://schemas.microsoft.com/sqlserver/reporting/2016/01/reportdefinition"
                    xmlns:rd="http://schemas.microsoft.com/SQLServer/reporting/reportdesigner">
              <ReportSections>
                <ReportSection>
                  <Body>
                    <ReportItems>
                      <Tablix Name="Table1">
                        <Top>0.36in</Top>
                        <Left>0.5in</Left>
                        <Height>1.34in</Height>
                        <Width>10in</Width>
                      </Tablix>
                      <Textbox Name="Title">
                        <Paragraphs>
                          <Paragraph>
                            <TextRuns>
                              <TextRun><Value>Report title</Value></TextRun>
                            </TextRuns>
                          </Paragraph>
                        </Paragraphs>
                        <Top>0.1in</Top>
                        <Left>3.5in</Left>
                        <Height>0.35in</Height>
                        <Width>4.7in</Width>
                      </Textbox>
                    </ReportItems>
                  </Body>
                  <Page>
                    <PageHeight>8.27in</PageHeight>
                    <PageWidth>11.69in</PageWidth>
                  </Page>
                </ReportSection>
              </ReportSections>
            </Report>
        """.trimIndent()

        val model = RdlcModel()
        model.load(xml)

        assertEquals(1122.24, model.reportWidth, 0.1)
        assertEquals(793.92, model.reportHeight, 0.1)
        assertEquals(listOf("Table1", "Title"), model.items.map { it.id })
        assertEquals("Table", model.items[0].type)
        assertEquals("TextBox", model.items[1].type)
        assertEquals("Report title", model.items[1].value)
    }

    @Test
    fun laysOutHeaderBodyFooterAndTablixCells() {
        val xml = """
            <Report xmlns="http://schemas.microsoft.com/sqlserver/reporting/2016/01/reportdefinition">
              <ReportSections><ReportSection>
                <Body>
                  <ReportItems>
                    <Tablix Name="Ledger">
                      <TablixBody>
                        <TablixColumns>
                          <TablixColumn><Width>1in</Width></TablixColumn>
                          <TablixColumn><Width>2in</Width></TablixColumn>
                        </TablixColumns>
                        <TablixRows>
                          <TablixRow><Height>0.4in</Height><TablixCells>
                            <TablixCell><CellContents><Textbox Name="Heading">
                              <Paragraphs><Paragraph><TextRuns><TextRun><Value>Reference</Value></TextRun></TextRuns></Paragraph></Paragraphs>
                              <Style><BackgroundColor>LightGrey</BackgroundColor><Border><Color>Black</Color></Border></Style>
                            </Textbox></CellContents></TablixCell>
                            <TablixCell><CellContents><Textbox Name="AmountHeading">
                              <Paragraphs><Paragraph><TextRuns><TextRun><Value>Amount</Value></TextRun></TextRuns></Paragraph></Paragraphs>
                            </Textbox></CellContents></TablixCell>
                          </TablixCells></TablixRow>
                        </TablixRows>
                      </TablixBody>
                      <Top>0.25in</Top><Left>0.5in</Left><Height>0.4in</Height><Width>3in</Width>
                    </Tablix>
                  </ReportItems>
                  <Height>1in</Height><Width>11in</Width>
                </Body>
                <Page>
                  <PageHeader><Height>1.2in</Height><ReportItems>
                    <Textbox Name="PageTitle">
                      <Paragraphs><Paragraph><TextRuns><TextRun><Value>Monthly ledger</Value></TextRun></TextRuns></Paragraph></Paragraphs>
                      <Top>0.1in</Top><Left>0.5in</Left><Width>3in</Width><Height>0.3in</Height>
                    </Textbox>
                  </ReportItems></PageHeader>
                  <PageFooter><Height>0.5in</Height><ReportItems>
                    <Textbox Name="PageNumber">
                      <Paragraphs><Paragraph><TextRuns><TextRun><Value>Page 1</Value></TextRun></TextRuns></Paragraph></Paragraphs>
                      <Top>0.05in</Top><Left>9in</Left><Width>1in</Width><Height>0.2in</Height>
                    </Textbox>
                  </ReportItems></PageFooter>
                  <PageHeight>8.27in</PageHeight><PageWidth>11.69in</PageWidth>
                  <LeftMargin>0.345in</LeftMargin><RightMargin>0.345in</RightMargin>
                </Page>
              </ReportSection></ReportSections>
            </Report>
        """.trimIndent()

        val model = RdlcModel()
        model.load(xml)

        assertEquals(1056.0, model.reportWidth, 0.1)
        assertEquals(793.92, model.reportHeight, 0.1)
        assertEquals(115.2, model.headerHeight, 0.1)
        assertEquals(115.2, model.bodyOffset, 0.1)
        assertEquals(745.92, model.footerOffset, 0.1)
        assertEquals(listOf(RdlcSection.PAGE_HEADER, RdlcSection.BODY, RdlcSection.PAGE_FOOTER),
            model.items.map { it.section })
        val table = model.items.first { it.type == "Table" }
        assertEquals("Reference", table.cells.first()[0].value)
        assertEquals("Amount", table.cells.first()[1].value)
        assertEquals(Color.LIGHT_GRAY, table.cells.first()[0].style.background)

        table.bounds.y += 12.0
        val serialized = model.toXml()!!
        val reloaded = RdlcModel().apply { load(serialized) }
        val reloadedTable = reloaded.items.first { it.type == "Table" }
        assertEquals(table.bounds.y, reloadedTable.bounds.y, 0.1)
        assertEquals("Reference", reloadedTable.cells.first()[0].value)
    }
}

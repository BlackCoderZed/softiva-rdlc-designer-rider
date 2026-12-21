# RDLC Visual Designer for JetBrains Rider

Open an `.rdlc` file and choose **RDLC Design**. The XML editor remains available alongside it. On an empty file, **Create blank RDLC** starts a 2016 report.

## Design a report

- Pick a toolbox item, then click or drag in the body, page header or page footer. Press Escape to cancel. Right-click empty space to add a page header or footer.
- Select the page to change the design width and band heights. For page size, paper margins and other print settings, use **Definition → ReportSections → ReportSection → Page**.
- Drag to move, resize with the handles, or nudge with the arrows. Shift increases the nudge to 10 pixels. Turn on the grid and snapping independently. Use **Fit width** for wide reports.
- Drag over empty space to select several items or use Ctrl-click. **Align** uses the last selection in the same container. Copy, cut, paste and duplicate work on top-level items within this designer. Right-click for commands if Rider reserves a shortcut.
- Double-click a textbox or a table cell to edit it. Enter commits, Shift+Enter inserts a line break and Escape cancels. Use **Expression** for the full expression and **Properties** for styling. Use **Definition** for individual rich text runs.
- In **Report Data**, add a local dataset with its field names or add a parameter. Drag a field onto a textbox, an editable cell or blank space. Double-click a field to bind the selection. Standalone fields use a scoped First aggregate.
- Select a cell to adjust column width or row height. Right-click to insert or delete static rows and columns in simple grids. Delete clears cell text. Use **Select table** before deleting the whole table.
- Use **Definition** to edit report, item, group, filter, sort, action and data properties in a tree. The 2016 element menu comes from the [Microsoft RDL schema](https://learn.microsoft.com/en-us/openspecs/sql_server_protocols/ms-rdl/52ce3983-2bfc-4e72-9359-42aaf5fe4509). The tree permits incomplete definitions. Check required children, names, expression scopes and references in your target runtime.
- Select a table or matrix and use **Edit groups** below the canvas. The two trees show both dynamic and static members. **Properties** sets grouping expressions, recursive parent, visibility, page breaks, keep-together, ordered sort keys and filters. Use one expression per line for compound groups. Use `|` to separate the two values for Between or multiple values for In.
- Select a details member and choose **Add parent** to group its records. Select a keyed group to insert a child. **Add header** and **Add totals** insert static rows inside a grouped section with nested detail rows. Choose an aggregate or type an expression for each cell. **Repeat rows** controls static rows that share a dynamic group. **Remove group** preserves the body cells. The outer OK applies the changes in one document command.

## Query a database

1. Choose **Database query** under Report Data. Select an existing SQLite database, or supply the host, database, port and login for SQL Server, PostgreSQL or MariaDB/MySQL. TLS verification is on by default for server connections. Use a read-only account. SELECT validation and rollback alone cannot prevent side effects from database functions.
2. Choose **Connect & list tables** and select a table or view. Select columns and press **Build SELECT**, or type one SELECT statement. For parameters, use positional `?` placeholders with one value per line. Values are bound as strings. Use explicit SQL casts if needed.
3. **Run SELECT** previews rows and inferred fields. The default limit is 500 rows with a maximum of 10,000. Use **Create dataset** to write the SQL, field names, mappings and .NET types into the report. Avoid sensitive SQL literals. The wizard does not write the login, password, host, parameter values or result rows to the RDLC.
4. Choose **Preview → Query** on an existing dataset to fetch fresh rows. Review the text before running SQL from a report. **Use rows** updates only the preview. Run Report and exports use the latest snapshot. The connection settings other than the password stay in the open editor. Applications remain responsible for supplying ReportDataSource rows at runtime.

## Drillthrough

Right-click a textbox, table cell or image and choose **Drillthrough**. Enter a target report name and one mapping per line, such as `Product : =Fields!Product.Value`. Literal values are also accepted. Run Preview and click an underlined item or use the Drillthrough list. Choose a local detail RDLC on first use, check the inputs, then run it. **Back** returns to the parent page. Matching dataset names reuse the parent snapshot. File choices last for this viewer session.

This uses native Drillthrough actions. A temporary preview copy uses internal PDF link annotations to obtain evaluated row values and hit areas. No browser is opened and exports use the original actions. Single-valued mappings are supported for items where the PDF renderer produces links. Remote reports and interactive SSRS sessions are outside this workflow.

## Map and gauge designers

Place a **Map** or **Gauge**, then double-click it or use its context menu. The modal editors work on a copy until OK.

- **Map** supports ordered embedded point, line and polygon layers. Choose a projection, add a layer, set its color, marker, labels or line width, then enter one feature per line. For example, `Route | -2.24, 53.48 ; -1.55, 53.80` defines a line. Use longitude then latitude. Simple shapes are stored as base64 WKB. Satellite tiles, complex polygons, external shapefiles and live spatial joins are unsupported.
- **Gauge** supports one radial or linear gauge per panel. Select the dataset, aggregate and field, then press **Use field**. Alternatively, enter a number or expression. Adjust the minimum, maximum, interval, threshold, pointer and color. Run Report to evaluate dynamic values.
- Linux graphics use temporary raster images for supported maps and gauges. The saved RDLC retains native map, layer, scale and pointer elements. Gauge expressions are evaluated through ReportViewer XML output. Complex formatting, repeated panels, custom output names and spatial rules can require the Definition editor or another runtime. Verify the final appearance in your target application.

## Run and export

1. Open **Preview**. Each dataset has a tab with generated rows for testing. Replace them with CSV or TSV including headers, or a JSON array of objects. Use the dataset field names or mapped DataField names. Blank data supplies an empty dataset. Column types use designer TypeName metadata. Numeric columns without metadata are inferred from their contents.
2. Supply report parameters in **Parameters**. Blank means use the report default. Separate multivalue entries with `|`. For string parameters that carry a local logo path, use **Image** to supply a copy of the file. Use **Subreports** to load the referenced definitions. Datasets with the same name share input rows. Inputs stay in memory while the editor is open.
3. Choose **Run Report** for local execution. The viewer processes the current report snapshot including expressions, data regions, group filters and aggregates. It renders to PDF and displays actual pages with zoom, navigation and printing. **Export** saves that PDF or runs the same data snapshot through the Excel, Word, CSV, XML or HTML renderer. Run again to apply changed inputs.
4. Strict mode reports definition errors. When detected, the optional **Adapt** modes resolve two particular body-visibility patterns using a simulated first, middle, last or single page, and normalize adjacent static members with inconsistent RepeatOnNewPage settings. This affects a preview copy only. Page headers, footers and pagination are still generated by the renderer. The mode does not dynamically re-evaluate invalid body visibility per output page.

### Runtime

The Linux x64 plugin bundles a local .NET helper compiled against [NicFT/RdlCore](https://github.com/NicFT/RdlCore/tree/6782cfec5d4f56208aa45870c91dc45faa9674d1), a community port of the ReportViewer LocalReport API. It uses a separate process with Bubblewrap, read-only inputs, network isolation, a two-minute timeout per invocation and a 128 MiB output limit. Report expressions and custom code can execute. Only run reports you trust. The rendering process does not connect to databases or report servers. The separate JDBC wizard in Rider can connect to a database you select. Files outside the sandbox, network resources and unprovided subreports are unavailable.

The host needs .NET 10, bubblewrap with user namespaces, util-linux, Poppler utilities and fontconfig. Run-time detection checks DOTNET_ROOT, ~/.dotnet and system .NET directories. Windows font substitutions can change pagination. The preview supports local execution and static exports. The viewer supports local drillthrough through rendered link regions. It does not embed the Windows control, connect to SSRS or provide full Visual Studio project integration. Complex matrix headers and merged rows can require the definition editor. Older report schemas have partial support. Verify output in your target application.

## Build and install

Use JDK 21, Gradle 8.11.1, the .NET 10 SDK, Git and Rider 2026.3. The default Rider path is `/snap/rider/current`. The first build fetches the pinned RdlCore revision, NuGet dependencies and four JDBC drivers. Python 3 verifies driver downloads against tools/drivers.sha256. For a local checkout at that revision, set `RDLCORE_PATH`. The helper omits RdlCore’s separate plain-text PDF sample and uses the ReportViewer PDF renderer.

```bash
gradle test buildPlugin verifyPluginStructure
gradle runIde
# Other Rider installation
gradle -PriderPath=/path/to/Rider buildPlugin
```

In Rider, open **Settings → Plugins → Gear → Install Plugin from Disk** and select `build/distributions/rdlc-visual-designer-0.4.0.zip`. Restart Rider if prompted.

The element menu is checked in. To regenerate it, extract the 2016/01 XSD from the linked MS-RDL specification and run `python3 tools/definition_catalog.py /path/to/rdl.xsd`.

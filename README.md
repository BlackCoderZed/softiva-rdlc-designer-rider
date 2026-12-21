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
- **Preview** shows a single design sheet with one editable sample record per dataset. **Print layout** scales the sheet to one page. No database connections, external image fetches, custom code or Visual Basic evaluation occur in the preview.

## Compatibility and limits

Version 0.2.0 targets Rider 2026.3 and 2016 RDLC reports. Earlier schemas have partial support. The visual editor does not provide all Microsoft RDLC designer features. In particular, it does not implement a ReportViewer execution engine, pagination, runtime export formats, a query designer, linked dataset discovery, or dedicated chart, map, gauge, subreport and nested group designers. These regions use templates or placeholders and can be configured in the definition tree or XML. Group headers and data-dependent visibility, sizing and formatting may differ at runtime. Use your application to verify final output.

Designer changes use Rider document commands. XML formatting and attribute order may be normalized on first edit. The designer preserves unedited DOM content and does not rewrite the file simply by opening it.

## Build and install

Use JDK 21, Gradle (tested with 8.11.1) and a local Rider 2026.3 installation. By default the build uses `/snap/rider/current`.

```bash
gradle test buildPlugin verifyPluginStructure
gradle runIde
# To select another installation
gradle -PriderPath=/path/to/Rider buildPlugin
```

In Rider, open **Settings → Plugins → Gear → Install Plugin from Disk** and choose `build/distributions/rdlc-visual-designer-0.2.0.zip`. Restart Rider if prompted.

The element menu is checked in. To regenerate it, extract the 2016/01 XSD from the linked MS-RDL specification and run `python3 tools/definition_catalog.py /path/to/rdl.xsd`.

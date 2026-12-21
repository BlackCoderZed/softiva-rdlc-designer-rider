using System.Data;
using System.Globalization;
using System.Text;
using System.Text.Json;
using System.Xml;
using System.Xml.Linq;
using Microsoft.Reporting.NETCore;
using Microsoft.VisualBasic.FileIO;

// stdout carries the rendered document only. The host starts one isolated process per render.
var output = Console.OpenStandardOutput();
Console.SetOut(Console.Error);
try
{
    CultureInfo.CurrentCulture = CultureInfo.GetCultureInfo("en-US");
    Encoding.RegisterProvider(CodePagesEncodingProvider.Instance);
    var request = Read("request.xml");
    var definition = Read("report.rdlc");
    var format = request.Attribute("format")!.Value;
    if (format is not ("PDF" or "EXCELOPENXML" or "WORDOPENXML" or "HTML5" or "CSV" or "XML"))
        throw new ArgumentException("Unknown export format.");
    using var report = new LocalReport { EnableExternalImages = true, EnableHyperlinks = true };
    report.LoadReportDefinition(new StringReader(definition.ToString(SaveOptions.DisableFormatting)));
    var data = request.Elements("data").ToDictionary(Name, e => e.Value);
    var tables = new Dictionary<string, DataTable>();
    void AddTables(XElement root)
    {
        var ns = root.Name.Namespace;
        foreach (var set in root.Element(ns + "DataSets")?.Elements(ns + "DataSet") ?? [])
        {
            var name = Name(set);
            if (!tables.ContainsKey(name))
                tables[name] = BuildTable(set, data.GetValueOrDefault(name, ""));
        }
    }
    AddTables(definition);
    foreach (var pair in tables) report.DataSources.Add(new ReportDataSource(pair.Key, pair.Value));
    foreach (var child in request.Elements("subreport"))
    {
        var sub = Read("sub" + int.Parse(child.Attribute("index")!.Value) + ".rdlc");
        report.LoadSubreportDefinition(Name(child), new StringReader(sub.ToString(SaveOptions.DisableFormatting)));
        AddTables(sub);
    }
    report.SubreportProcessing += (_, e) =>
    {
        foreach (var name in e.DataSourceNames)
            if (tables.TryGetValue(name, out var table)) e.DataSources.Add(new ReportDataSource(name, table));
    };
    var parameters = request.Elements("parameter").Select(p =>
        new ReportParameter(Name(p), p.Elements("value").Select(v => v.Value).ToArray())).ToArray();
    if (parameters.Length > 0) report.SetParameters(parameters);
    var bytes = report.Render(format, null, out _, out _, out _, out _, out var warnings);
    foreach (var warning in warnings ?? []) Console.Error.WriteLine($"{warning.Code} {warning.ObjectName} {warning.Message}");
    if (bytes.Length == 0) throw new InvalidDataException("The renderer produced no output.");
    output.Write(bytes);
    return 0;
}
catch (Exception ex)
{
    for (Exception? e = ex; e != null; e = e.InnerException) Console.Error.WriteLine(e.Message);
    return 1;
}

static string Name(XElement el) => el.Attribute("Name")?.Value ?? throw new InvalidDataException("Missing Name.");
static XElement Read(string path)
{
    using var xml = XmlReader.Create(path, new XmlReaderSettings { DtdProcessing = DtdProcessing.Prohibit, XmlResolver = null });
    return XElement.Load(xml, LoadOptions.PreserveWhitespace);
}

static DataTable BuildTable(XElement set, string input)
{
    var name = Name(set);
    var ns = set.Name.Namespace;
    var table = new DataTable(name) { Locale = CultureInfo.InvariantCulture };
    var fields = (set.Element(ns + "Fields")?.Elements(ns + "Field") ?? [])
        .Where(f => f.Element(ns + "DataField") != null || f.Element(ns + "Value") == null).ToArray();
    var rows = Rows(input).ToList();
    var used = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
    foreach (var field in fields)
    {
        var key = field.Element(ns + "DataField")?.Value ?? Name(field);
        if (!used.Add(key)) continue;
        var type = field.Elements().FirstOrDefault(e => e.Name.LocalName == "TypeName")?.Value;
        var values = rows.Select(r => r.GetValueOrDefault(key) ?? r.GetValueOrDefault(Name(field))).ToArray();
        if (rows.Count > 0 && !rows.Any(r => r.ContainsKey(key) || r.ContainsKey(Name(field))))
            throw new InvalidDataException($"{name} needs a column named {key}.");
        var dataType = type switch
        {
            "System.Int16" => typeof(short), "System.Int32" => typeof(int), "System.Int64" => typeof(long),
            "System.Byte" => typeof(byte), "System.Single" => typeof(float), "System.Double" => typeof(double),
            "System.Boolean" => typeof(bool), "System.Decimal" => typeof(decimal), "System.DateTime" => typeof(DateTime),
            "System.Byte[]" => typeof(byte[]), "System.Guid" => typeof(Guid),
            null when values.Any(v => !string.IsNullOrEmpty(v)) &&
                values.All(v => string.IsNullOrEmpty(v) || decimal.TryParse(v, NumberStyles.Float, CultureInfo.InvariantCulture, out _)) => typeof(decimal),
            _ => typeof(string)
        };
        table.Columns.Add(key, dataType);
        if (table.Columns.Count == 1)
            for (int i = 0; i < rows.Count; i++) table.Rows.Add(table.NewRow());
        for (int i = 0; i < values.Length; i++)
        {
            var value = values[i];
            if (value == null || value.Length == 0 && dataType != typeof(string)) continue;
            try
            {
                table.Rows[i][key] = dataType == typeof(byte[]) ? Convert.FromBase64String(value) :
                    dataType == typeof(Guid) ? Guid.Parse(value) :
                    Convert.ChangeType(value, dataType, CultureInfo.InvariantCulture);
            }
            catch (Exception e)
            {
                throw new InvalidDataException($"{name}, row {i+1}, column {key} needs {dataType.Name}.", e);
            }
        }
    }
    return table;
}

static IEnumerable<Dictionary<string,string?>> Rows(string input)
{
    if (string.IsNullOrWhiteSpace(input)) yield break;
    if (input.TrimStart().StartsWith('['))
    {
        using var json = JsonDocument.Parse(input);
        foreach (var row in json.RootElement.EnumerateArray())
            yield return row.EnumerateObject().ToDictionary(p => p.Name,
                p => p.Value.ValueKind == JsonValueKind.Null ? null : p.Value.ToString(), StringComparer.OrdinalIgnoreCase);
        yield break;
    }
    using var csv = new TextFieldParser(new StringReader(input)) { HasFieldsEnclosedInQuotes = true, TrimWhiteSpace = false };
    csv.SetDelimiters(input.Split('\n', 2)[0].Contains('\t') ? "\t" : ",");
    var columns = csv.ReadFields() ?? throw new InvalidDataException("Missing CSV header.");
    while (!csv.EndOfData)
    {
        var cells = csv.ReadFields();
        if (cells == null || cells.Length != columns.Length)
            throw new InvalidDataException($"CSV near line {csv.LineNumber} must have {columns.Length} columns.");
        yield return columns.Select((name,i) => (name, i)).ToDictionary(x => x.name.Trim(),
            x => (string?)cells[x.i], StringComparer.OrdinalIgnoreCase);
    }
}

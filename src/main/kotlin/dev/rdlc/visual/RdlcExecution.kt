package dev.rdlc.visual

import java.awt.image.BufferedImage
import java.io.StringWriter
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import javax.xml.stream.XMLOutputFactory

internal enum class Export(val code: String, val suffix: String) {
    PDF("PDF","pdf"), Excel("EXCELOPENXML","xlsx"), Word("WORDOPENXML","docx"),
    CSV("CSV","csv"), XML("XML","xml"), HTML("HTML5","html")
}

internal data class ReportInput(
    val xml: String,
    val datasets: Map<String, String>,
    val parameters: Map<String, List<String>>,
    val subreports: Map<String, String> = emptyMap(),
    val images: Map<String,ByteArray> = emptyMap()
) {
    fun request(format: Export): String {
        val buffer = StringWriter()
        val writer = XMLOutputFactory.newDefaultFactory().createXMLStreamWriter(buffer)
        with(writer) {
            writeStartElement("request")
            writeAttribute("format", format.code)
            datasets.forEach { (key, csv) ->
                writeStartElement("data")
                writeAttribute("Name", key)
                writeCharacters(csv)
                writeEndElement()
            }
            parameters.forEach { (key, values) ->
                writeStartElement("parameter")
                writeAttribute("Name", key)
                values.forEach {
                    writeStartElement("value")
                    writeCharacters(it)
                    writeEndElement()
                }
                writeEndElement()
            }
            subreports.keys.forEachIndexed { i, name ->
                writeEmptyElement("subreport")
                writeAttribute("Name", name)
                writeAttribute("index", i.toString())
            }
            writeEndElement()
            close()
        }
        return buffer.toString()
    }
}

internal data class Rendered(val bytes: ByteArray, val warnings: String)

// Treat report expressions as executable input. Never fall back to running without
// isolation. Only read-only inputs are mounted. Output crosses the boundary on stdout.
internal class RdlcExecution(val engine: Path) {
    private val runtime by lazy {
        listOfNotNull(System.getenv("DOTNET_ROOT"), System.getProperty("user.home") + "/.dotnet",
            "/usr/share/dotnet", "/usr/lib/dotnet").map { Path.of(it) }.firstOrNull { root ->
            val path = root.resolve("shared/Microsoft.NETCore.App")
            Files.isDirectory(path) && Files.list(path).use { s -> s.anyMatch { it.fileName.toString().startsWith("10.") } }
        } ?: error("Preview requires the .NET 10 runtime.")
    }

    fun render(input: ReportInput, format: Export = Export.PDF): Rendered {
        if (format == Export.XML || format == Export.CSV || ("GaugePanel" !in input.xml && "MapViewport" !in input.xml))
            return raw(input,format)
        val draft = RdlcModel().apply { load(input.xml) }
        require(draft.valid) { draft.error.orEmpty() }
        val gauges = draft.report.descendants("GaugePanel")
        val maps = draft.report.descendants("Map")
        val dynamic = gauges.filter { Meter.read(it).expr.startsWith("=") }
        // The XML renderer evaluates gauge inputs using ReportViewer's own data scopes.
        val result = if (dynamic.isEmpty()) null else {
            val doc = javax.xml.parsers.DocumentBuilderFactory.newDefaultInstance().apply {
                isNamespaceAware = true
                setFeature("http://apache.org/xml/features/disallow-doctype-decl",true)
                setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD,"")
                setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_SCHEMA,"")
            }
            doc.newDocumentBuilder().parse(raw(input,Export.XML).bytes.inputStream()).documentElement
        }
        for (el in gauges) {
            val name = el.text("DataElementName") ?: el.getAttribute("Name")
            val meter = Meter.read(el)
            require(el.descendants("RadialGauge").size + el.descendants("LinearGauge").size <= 1 &&
                el.descendants("RadialPointer").size + el.descendants("LinearPointer").size <= 1) {
                "Linux preview supports one gauge and one pointer per panel."
            }
            val value = if (el !in dynamic) meter.expr.toDoubleOrNull() else {
                val blocks = result!!.descendants(name)
                val pointers = blocks.flatMap { it.descendants("GaugePointer0") }
                require(pointers.size <= 1) { "Repeated gauge instances are unavailable in Linux preview." }
                pointers.firstOrNull()?.getAttribute("GaugeInputValue")?.toDoubleOrNull()
            }
            require(value != null && value.isFinite()) { "Could not evaluate the gauge value for $name. Check the expression and dataset." }
            draft.replaceVisual(el,value)
        }
        for (el in maps) {
            require(el.child("MapLayers")?.children()?.isNotEmpty() == true) {
                "Double-click the map in Design to add an embedded layer before preview."
            }
            draft.replaceVisual(el,null)
        }
        val rendered = raw(input.copy(xml=draft.toXml()!!),format)
        return rendered.copy(warnings = "Linux graphics for embedded maps and single-pointer gauges. " + rendered.warnings)
    }

    private fun raw(input: ReportInput, format: Export): Rendered {
        check(Files.isRegularFile(engine.resolve("Rdlc.Render.dll"))) { "The plugin's ReportViewer runtime is missing." }
        return runInWorkspace { dir ->
            // The IDE provides decoded characters, regardless of the on-disk declaration.
            fun save(name: String, xml: String) {
                Files.writeString(dir.resolve(name), xml.removePrefix("\uFEFF").replaceFirst(Regex("""^<\?xml\s[^?]*\?>"""), ""))
            }
            save("report.rdlc", input.xml)
            input.subreports.values.forEachIndexed { i, s -> save("sub$i.rdlc", s) }
            input.images.forEach { (file, data) ->
                require(file.matches(Regex("""asset[0-9]+\.(png|jpg|jpeg|gif|bmp)""")))
                Files.write(dir.resolve(file), data)
            }
            Files.writeString(dir.resolve("request.xml"), input.request(format))
            launch(dir, listOf("/runtime/dotnet", "/engine/Rdlc.Render.dll"), true).also {
                if (format == Export.PDF) require(it.bytes.take(5).toByteArray().decodeToString() == "%PDF-") {
                    "ReportViewer did not produce a valid PDF. ${it.warnings}"
                }
            }
        }
    }

    fun pageCount(pdf: ByteArray): Int = runInWorkspace { dir ->
        Files.write(dir.resolve("report.pdf"), pdf)
        val info = launch(dir, listOf("/usr/bin/pdfinfo", "report.pdf")).bytes.decodeToString()
        Regex("""(?m)^Pages:\s+(\d+)""").find(info)?.groupValues?.get(1)?.toInt()?.takeIf { it > 0 }
            ?: error("Could not read the page count.")
    }

    fun page(pdf: ByteArray, number: Int, maxSize: Int = 1650): BufferedImage = runInWorkspace { dir ->
        require(number > 0 && maxSize in 100..4096)
        Files.write(dir.resolve("report.pdf"), pdf)
        val result = launch(dir, listOf("/usr/bin/pdftoppm", "-png", "-singlefile", "-scale-to", maxSize.toString(),
            "-f", number.toString(), "-l", number.toString(), "report.pdf"))
        ImageIO.read(result.bytes.inputStream()) ?: error("Could not draw page $number. ${result.warnings}")
    }

    private fun <T> runInWorkspace(action: (Path) -> T): T {
        val root = Files.createTempDirectory("rdlc-render-")
        try {
            return action(Files.createDirectory(root.resolve("input")))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun launch(dir: Path, command: List<String>, dotnet: Boolean = false): Rendered {
        check(Files.isExecutable(Path.of("/usr/bin/bwrap")) && Files.isExecutable(Path.of("/usr/bin/prlimit"))) {
            "Linux preview requires bubblewrap and util-linux."
        }
        if (!dotnet) check(Files.isExecutable(Path.of(command.first()))) { "Install poppler-utils to display rendered pages." }
        val args = mutableListOf("/usr/bin/prlimit", "--fsize=134217728", "--cpu=90", "--", "/usr/bin/bwrap",
            "--unshare-all", "--new-session", "--die-with-parent", "--clearenv", "--setenv", "HOME", "/tmp",
            "--setenv", "LANG", "C.UTF-8", "--setenv", "PATH", "/usr/bin", "--setenv", "TZ", "UTC",
            "--ro-bind", "/usr/bin", "/usr/bin", "--ro-bind", "/usr/lib", "/usr/lib",
            "--ro-bind", "/usr/share", "/usr/share", "--symlink", "usr/lib", "/lib",
            "--symlink", "usr/lib64", "/lib64", "--ro-bind-try", "/usr/lib64", "/usr/lib64",
            "--ro-bind-try", "/etc/fonts", "/etc/fonts", "--ro-bind-try", "/var/cache/fontconfig", "/var/cache/fontconfig",
            "--tmpfs", "/tmp", "--proc", "/proc", "--dev", "/dev", "--ro-bind", dir.toString(), "/input", "--chdir", "/input")
        if (dotnet) {
            val account = dir.resolveSibling("passwd")
            val uid = Files.getAttribute(dir, "unix:uid")
            val gid = Files.getAttribute(dir, "unix:gid")
            Files.writeString(account, "preview:x:$uid:$gid:Preview:/tmp:/bin/false\n")
            args += listOf("--ro-bind", account.toString(), "/etc/passwd")
            args += listOf("--setenv", "DOTNET_ROOT", "/runtime", "--setenv", "DOTNET_EnableDiagnostics", "0",
                "--setenv", "DOTNET_GCHeapHardLimit", "30000000", "--ro-bind", engine.toString(), "/engine")
            listOf("host", "dotnet", "shared/Microsoft.NETCore.App").forEach { name ->
                args += listOf("--ro-bind", runtime.resolve(name).toString(), "/runtime/$name")
            }
        }
        args += "--"
        args += command
        val out = dir.resolveSibling("result").toFile()
        val err = dir.resolveSibling("messages").toFile()
        val worker = ProcessBuilder(args).apply {
            environment().clear()
            redirectOutput(out)
            redirectError(err)
        }.start()
        worker.outputStream.close()
        try {
            check(worker.waitFor(120, TimeUnit.SECONDS)) { "Report processing exceeded two minutes." }
            val messages = err.inputStream().use { it.readNBytes(16000).decodeToString().trim() }
            check(worker.exitValue() == 0) { messages.ifBlank { "Report processing stopped (exit ${worker.exitValue()})." } }
            return Rendered(out.readBytes(), messages)
        } finally {
            if (worker.isAlive) worker.destroyForcibly()
        }
    }
}

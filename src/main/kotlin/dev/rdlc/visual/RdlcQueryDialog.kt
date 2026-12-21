package dev.rdlc.visual

import java.awt.*
import java.nio.file.Path
import java.sql.Connection
import java.sql.Statement
import javax.swing.*
import javax.swing.table.DefaultTableModel

internal data class QuerySetup(val spec: ConnectionSpec, val sql: String)

internal class RdlcQueryDialog(private val drivers: Path, setup: QuerySetup?, dataset: String?,
                              private val applyRows: (String,QuerySetup,QueryRows) -> Unit) : JPanel(BorderLayout(6,6)) {
    private val provider = JComboBox(Provider.entries.toTypedArray())
    private val host = JTextField(setup?.spec?.host ?: "localhost",14)
    private val port = JTextField(6)
    private val file = JTextField(setup?.spec?.database.orEmpty(),25)
    private val browse = JButton("Browse…")
    private val user = JTextField(setup?.spec?.user.orEmpty(),12)
    private val password = JPasswordField(12)
    private val tls = JCheckBox("Verify TLS", setup?.spec?.tls ?: true)
    private val connect = JButton("Connect & list tables")
    private val tables = JComboBox<DbTable>()
    private val columns = JList<String>()
    private val sql = JTextArea(setup?.sql.orEmpty(),5,38)
    private val args = JTextArea(2,20)
    private val result = JTable()
    private val datasetName = JTextField(dataset ?: "QueryData",12)
    private val limit = JSpinner(SpinnerNumberModel(500,1,10000,100))
    private val run = JButton("Run SELECT")
    private val finish = JButton(if (dataset == null) "Create dataset" else "Use rows")
    private val status = JTextArea(2,60).apply { isEditable = false; lineWrap = true; wrapStyleWord = true }
    private var worker: SwingWorker<*,*>? = null
    @Volatile private var statement: Statement? = null
    private var last: Triple<QuerySetup,Pair<String,Int>,QueryRows>? = null
    private val server = JPanel(GridLayout(0,1))
    private fun line(vararg items: Any) = JPanel(FlowLayout(FlowLayout.LEADING,5,2)).apply {
        items.forEach { add(if (it is Component) it else JLabel(it.toString())) }
    }
    private fun spec() = ConnectionSpec(provider.selectedItem as Provider,file.text.trim(),host.text.trim(),
        port.text.toIntOrNull() ?: 0,user.text,tls.isSelected)
    private fun setup() = QuerySetup(spec(),sql.text.trim())
    private fun current() = args.text to (limit.value as Int)
    private var listed: ConnectionSpec? = null
    private fun showProvider() {
        val type = provider.selectedItem as Provider
        server.isVisible = type != Provider.SQLite
        browse.isVisible = !server.isVisible
        port.text = type.port.toString()
        tables.removeAllItems()
        columns.setListData(emptyArray<String>())
    }
    init {
        border = BorderFactory.createEmptyBorder(10,10,10,10)
        datasetName.isEditable = dataset == null
        provider.selectedItem = setup?.spec?.provider ?: Provider.SQLite
        server.add(line("Host",host,"Port",port,tls))
        server.add(line("User",user,"Password",password))
        add(JPanel().apply {
            layout = BoxLayout(this,BoxLayout.Y_AXIS)
            add(line(provider,"Database",file,browse,connect))
            add(server)
            add(line("Use a read-only login. Review the SQL before execution. Passwords stay out of the report."))
        },BorderLayout.NORTH)
        val build = JButton("Build SELECT")
        val schema = JPanel(BorderLayout(3,4)).apply {
            border = BorderFactory.createTitledBorder("Tables and views")
            add(tables,BorderLayout.NORTH)
            add(JScrollPane(columns))
            add(build,BorderLayout.SOUTH)
            minimumSize = Dimension(140,100)
        }
        val query = JPanel(BorderLayout()).apply {
            add(JScrollPane(sql))
            add(JPanel(BorderLayout()).apply {
                add(JLabel("Values for ? placeholders, one per line"),BorderLayout.NORTH)
                add(JScrollPane(args))
                add(line("Row limit",limit,run),BorderLayout.SOUTH)
            },BorderLayout.SOUTH)
        }
        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT,schema,query).apply { dividerLocation = 230 }
        result.autoResizeMode = JTable.AUTO_RESIZE_OFF
        result.setDefaultEditor(Any::class.java,null)
        add(JSplitPane(JSplitPane.VERTICAL_SPLIT,split,JScrollPane(result)).apply { resizeWeight = .6; dividerLocation = 245 })
        val cancel = JButton("Close")
        add(JPanel(BorderLayout()).apply {
            add(JScrollPane(status))
            add(line("Dataset",datasetName,finish,cancel),BorderLayout.SOUTH)
        },BorderLayout.SOUTH)
        showProvider()
        setup?.let { port.text = it.spec.port.toString() }
        provider.addActionListener { password.text = ""; showProvider() }
        browse.addActionListener {
            val chooser = JFileChooser()
            if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) file.text = chooser.selectedFile.absolutePath
        }
        connect.addActionListener {
            val target = spec()
            work("Reading schema…",target,{ it.catalogTables() }) { list ->
                listed = target
                columns.setListData(emptyArray<String>())
                tables.model = DefaultComboBoxModel(list.toTypedArray())
                status.text = "Connected. Found " + list.size + " tables and views."
                loadColumns()
            }
        }
        tables.addActionListener { loadColumns() }
        build.addActionListener {
            val table = tables.selectedItem as? DbTable ?: return@addActionListener
            sql.text = table.select(columns.selectedValuesList)
        }
        finish.isEnabled = false
        run.addActionListener {
            val config = setup()
            val (values,max) = current()
            val params = if (values.isEmpty()) emptyList() else values.lines()
            finish.isEnabled = false
            work("Reading rows…", config.spec, { db ->
                db.readQuery(config.sql,params,max) { statement = it }
            }) { rows ->
                last = Triple(config,values to max,rows)
                result.model = DefaultTableModel(rows.rows.map { it.toTypedArray() }.toTypedArray(),rows.columns.map { it.label }.toTypedArray())
                result.columnModel.columns.asSequence().forEach { it.preferredWidth = 130 }
                finish.isEnabled = true
                status.text = rows.rows.size.toString() + " rows. " + (if (rows.truncated) "Result limited. " else "") +
                    rows.columns.joinToString { it.field + " (" + it.type.substringAfter('.') + ")" }
            }
        }
        finish.addActionListener {
            val (config,parameters,rows) = last ?: return@addActionListener
            if (config != setup() || parameters != current()) {
                status.text = "Inputs changed. Run SELECT again."
                return@addActionListener
            }
            runCatching { applyRows(datasetName.text.trim(),config,rows) }.onFailure {
                status.text = it.message ?: "Check dataset and field names."
            }.onSuccess { SwingUtilities.getWindowAncestor(this)?.dispose() }
        }
        cancel.addActionListener { SwingUtilities.getWindowAncestor(this)?.dispose() }
        status.text = "Connect to browse columns or enter a query. Only the SQL and field definitions are saved for new datasets."
    }
    private fun loadColumns() {
        val table = tables.selectedItem as? DbTable ?: return
        if (spec() != listed || worker != null) return
        columns.setListData(emptyArray<String>())
        work("Reading columns…",spec(),{ it.columnNames(table) }) {
            columns.setListData(it.toTypedArray())
            status.text = "Select columns, then Build SELECT. No selection includes all columns."
        }
    }
    private fun <T> work(label: String, target: ConnectionSpec, read: (Connection) -> T, success: (T) -> Unit) {
        if (worker != null) return
        val secret = password.password
        status.text = label
        val job = object : SwingWorker<T,Unit>() {
            override fun doInBackground(): T = try { target.connect(drivers,secret).use(read) }
                finally { secret.fill('\u0000') }
            override fun done() {
                if (isCancelled) return
                worker = null
                listOf(run,connect,tables,provider).forEach { it.isEnabled = true }
                try { success(get()) } catch (e: Exception) { status.text = (e.cause ?: e).message }
            }
        }
        worker = job
        listOf(run,connect,tables,provider).forEach { it.isEnabled = false }
        job.execute()
    }
    fun open(parent: Component) {
        val dialog = JDialog(SwingUtilities.getWindowAncestor(parent),"Database query",Dialog.ModalityType.APPLICATION_MODAL)
        dialog.defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
        dialog.contentPane = this
        val screen = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
        dialog.setSize(minOf(950,screen.width-30),minOf(730,screen.height-40))
        dialog.setLocationRelativeTo(parent)
        try { dialog.isVisible = true } finally {
            password.text = ""
            worker?.cancel(true)
            statement?.let { Thread { runCatching { it.cancel() } }.apply { isDaemon = true }.start() }
        }
    }
}

internal fun RdlcDesigner.queryDialog() {
    canvas.finishEdit(true)
    val xml = model.toXml() ?: return
    val root = pluginRoot() ?: return message("Plugin not found.")
    RdlcQueryDialog(root.resolve("drivers"),null,null) { name,config,rows ->
        require(model.toXml() == xml) { "Report changed. Reopen the wizard." }
        require(name.matches(Regex("[A-Za-z][A-Za-z0-9_]*")) && model.datasets.none { it.equals(name,true) }) {
            "Enter a unique dataset name starting with a letter."
        }
        val draft = RdlcModel().apply { load(xml) }
        draft.addQueryDataset(name,rows,config.sql)
        previewState.queries[name] = config
        previewState.data[name] = rows.json()
        load(draft.toXml()!!)
        canvas.commit()
    }.open(this)
}

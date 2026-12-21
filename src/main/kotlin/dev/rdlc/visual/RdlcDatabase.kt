package dev.rdlc.visual

import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.sql.*
import java.util.Base64
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

internal enum class Provider(val label: String, val port: Int, val driver: String, val jar: String) {
    SQLite("SQLite",0,"org.sqlite.JDBC","sqlite-jdbc-"),
    SQLServer("SQL Server",1433,"com.microsoft.sqlserver.jdbc.SQLServerDriver","mssql-jdbc-"),
    Postgres("PostgreSQL",5432,"org.postgresql.Driver","postgresql-"),
    Maria("MariaDB / MySQL",3306,"org.mariadb.jdbc.Driver","mariadb-java-client-");
    override fun toString() = label

    // Load once, independently of the IDE's database plugin and its registered drivers.
    fun load(folder: Path): Driver = instances.computeIfAbsent(this) {
        val path = Files.list(folder).use { stream ->
            stream.filter { it.fileName.toString().startsWith(jar) && it.toString().endsWith(".jar") }
                .findFirst().orElseThrow { IllegalStateException("Missing $label driver.") }
        }
        val loader = URLClassLoader(arrayOf(path.toUri().toURL()),ClassLoader.getPlatformClassLoader())
        Class.forName(driver,true,loader).getDeclaredConstructor().newInstance() as Driver
    }
    companion object { private val instances = ConcurrentHashMap<Provider, Driver>() }
}

internal data class ConnectionSpec(val provider: Provider, val database: String, val host: String = "localhost",
                                   val port: Int = provider.port, val user: String = "", val tls: Boolean = true) {
    fun connect(folder: Path, password: CharArray): Connection {
        val p = Properties()
        if (provider != Provider.SQLite) {
            require(host.matches(Regex("[a-zA-Z0-9_.-]+")) && port in 1..65535) { "Enter a host and valid port." }
            require(database.matches(Regex("[a-zA-Z0-9_.-]+"))) { "Use a database name without URL options." }
            p["user"] = user
            p["password"] = String(password)
        }
        val url = when (provider) {
            Provider.SQLite -> {
                val file = Path.of(database).toRealPath()
                require(Files.isRegularFile(file)) { "Choose an existing database." }
                p["open_mode"] = "1"
                "jdbc:sqlite:" + file.toUri().toASCIIString() + "?mode=ro"
            }
            Provider.SQLServer -> {
                p["databaseName"] = database
                p["encrypt"] = tls.toString()
                p["loginTimeout"] = "10"
                p["socketTimeout"] = "35000"
                "jdbc:sqlserver://$host:$port"
            }
            Provider.Postgres -> {
                p["sslmode"] = if (tls) "verify-full" else "disable"
                p["connectTimeout"] = "10"
                p["socketTimeout"] = "35"
                "jdbc:postgresql://$host:$port/$database"
            }
            Provider.Maria -> {
                p["sslMode"] = if (tls) "verify-full" else "disable"
                p["allowLocalInfile"] = "false"
                p["connectTimeout"] = "10000"
                p["socketTimeout"] = "35000"
                "jdbc:mariadb://$host:$port/$database"
            }
        }
        return provider.load(folder).connect(url,p) ?: error("Driver rejected connection.")
    }
}

internal data class DbTable(val schema: String?, val name: String, val quote: String) {
    private fun quoted(s: String) = quote + s.replace(quote,quote+quote) + quote
    override fun toString() = listOfNotNull(schema,name).joinToString(".")
    fun select(columns: List<String>) = "SELECT " + columns.joinToString(", ") { quoted(it) }.ifEmpty { "*" } +
        "\nFROM " + listOfNotNull(schema,name).joinToString(".") { quoted(it) }
}

internal fun Connection.catalogTables(): List<DbTable> {
    val meta = metaData
    val quote = meta.identifierQuoteString.trim()
    return meta.getTables(catalog,null,"%",arrayOf("TABLE","VIEW")).use { rs ->
        buildList {
            while (rs.next() && size < 5000) {
                val schema = rs.getString("TABLE_SCHEM")?.takeIf { it.isNotBlank() }
                if (schema !in listOf("information_schema","pg_catalog","sys"))
                    add(DbTable(schema,rs.getString("TABLE_NAME"),quote))
            }
        }
    }
}

internal fun Connection.columnNames(table: DbTable): List<String> =
    metaData.getColumns(catalog,table.schema,table.name,"%").use { rs ->
        buildList {
            while (rs.next()) if (rs.getString("TABLE_NAME") == table.name &&
                rs.getString("TABLE_SCHEM").orEmpty() == table.schema.orEmpty()) add(rs.getString("COLUMN_NAME"))
        }
    }

internal data class QueryColumn(val label: String, val field: String, val type: String)
internal data class QueryRows(val columns: List<QueryColumn>, val rows: List<List<String?>>, val truncated: Boolean) {
    fun json(): String {
        fun quote(s: String) = buildString {
            append('"')
            s.forEach { c ->
                when (c) {
                    '"','\\' -> append('\\').append(c)
                    in '\u0000'..'\u001f' -> append("\\u").append(c.code.toString(16).padStart(4,'0'))
                    else -> append(c)
                }
            }
            append('"')
        }
        return rows.joinToString(",\n","[","]") { row ->
            columns.indices.joinToString(",","{","}") { i -> quote(columns[i].label) + ":" + (row[i]?.let(::quote) ?: "null") }
        }
    }
}

private fun typeName(type: Int) = "System." + when (type) {
    Types.SMALLINT,Types.TINYINT,Types.INTEGER -> "Int32"
    Types.BIGINT -> "Int64"
    Types.FLOAT,Types.REAL,Types.DOUBLE -> "Double"
    Types.DECIMAL,Types.NUMERIC -> "Decimal"
    Types.DATE,Types.TIMESTAMP,Types.TIMESTAMP_WITH_TIMEZONE -> "DateTime"
    Types.BOOLEAN,Types.BIT -> "Boolean"
    Types.BINARY,Types.VARBINARY,Types.LONGVARBINARY,Types.BLOB -> "Byte[]"
    else -> "String"
}

internal fun Connection.readQuery(sql: String, parameters: List<String>, limit: Int,
                                  active: (Statement?) -> Unit = {}): QueryRows {
    // This guard catches mistakes. Server permissions must also restrict the login to reads.
    val command = sql.trim().removeSuffix(";")
    require(Regex("""(?i)^select\b""").containsMatchIn(command) && ';' !in command &&
        !Regex("""(?i)\b(into|update|delete|insert|drop|alter|create|grant|execute|exec|truncate|call|attach|pragma)\b""").containsMatchIn(command)) {
        "Use one SELECT statement. Use a database account with read-only permissions."
    }
    require(limit in 1..10000)
    if (metaData.databaseProductName != "SQLite") isReadOnly = true
    autoCommit = false
    try {
        return prepareStatement(command).use { statement ->
            active(statement)
            statement.maxRows = limit + 1
            statement.queryTimeout = 30
            parameters.forEachIndexed { i, value -> statement.setString(i+1,value) }
            statement.executeQuery().use { rs ->
                val meta = rs.metaData
                val labels = mutableSetOf<String>()
                val used = mutableSetOf<String>()
                val cols = (1..meta.columnCount).map { i ->
                    val name = meta.getColumnLabel(i)
                    require(name.isNotBlank() && labels.add(name.lowercase())) { "Give each column a unique alias." }
                    val safe = name.replace(Regex("[^a-zA-Z0-9_]"),"_").let { if (it.first().isLetter()) it else "Field_$it" }
                    var field = safe
                    var n = 1
                    while (!used.add(field.lowercase())) field = safe + ++n
                    QueryColumn(name,field,typeName(meta.getColumnType(i)))
                }
                val rows = mutableListOf<List<String?>>()
                var length = 0L
                while (rows.size < limit && rs.next()) rows.add(cols.mapIndexed { i,c ->
                    val value = when (c.type) {
                        "System.Byte[]" -> rs.getBytes(i+1)?.let { Base64.getEncoder().encodeToString(it) }
                        "System.Boolean" -> rs.getBoolean(i+1).takeUnless { rs.wasNull() }?.toString()
                        else -> rs.getString(i+1)
                    }
                    length += (value?.length ?: 4) + c.label.length + 6
                    require(length <= 8_000_000) { "Result too large. Reduce the row limit or select fewer columns." }
                    value
                })
                QueryRows(cols,rows,rows.size == limit && rs.next())
            }
        }
    } finally {
        active(null)
        rollback()
    }
}

internal fun RdlcModel.addQueryDataset(name: String, rows: QueryRows, sql: String) {
    addDataset(name,rows.columns.map { it.field })
    val set = report.child("DataSets")!!.children("DataSet").last()
    set.child("Query")!!.put("CommandText",sql)
    set.child("Fields")!!.children("Field").zip(rows.columns).forEach { (field,col) ->
        field.put("DataField",col.label)
        val designer = "http://schemas.microsoft.com/SQLServer/reporting/reportdesigner"
        val type = field.ownerDocument.createElementNS(designer,"rd:TypeName")
        type.textContent = col.type
        field.appendChild(type)
    }
}

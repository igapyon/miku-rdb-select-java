package jp.igapyon.mikurdb;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import java.math.BigDecimal;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.*;

public final class Main {
    static final ObjectMapper JSON = new ObjectMapper();
    static final long MAX_BYTES = 64L * 1024 * 1024;
    static final int MAX_ROWS = 10000;
    static final String USAGE = "Usage:\n"
            + "  java -jar miku-rdb-select.jar query --project-root DIR --config FILE --input FILE|-\n"
            + "  java -jar miku-rdb-select.jar --help\n"
            + "  java -jar miku-rdb-select.jar --version";
    static final String HELP = String.join("\n", Arrays.asList(
            "miku-rdb-select - Query one JDBC statement and save result files locally.",
            "",
            USAGE,
            "",
            "QUICK EXAMPLE",
            "  request.json:",
            "    {\"sql\":\"SELECT 1 FROM DUAL\",\"parameters\":[]}",
            "  java -jar miku-rdb-select.jar query --project-root /path/to/project \\",
            "      --config connection.json --input request.json",
            "  This SQL example uses Oracle's DUAL table; adjust SQL for other databases.",
            "",
            "INPUTS",
            "  --input FILE reads a UTF-8 JSON file; --input - reads standard input. Limit: 1 MiB.",
            "  Request object:",
            "    {\"sql\":\"SELECT id FROM items WHERE id = ?\",\"parameters\":[{\"type\":\"INTEGER\",\"value\":42}],\"metadata\":{\"database\":true}}",
            "  sql is one statement. parameters bind to ? placeholders in array order. Each parameter",
            "  has type and value; accepted types: INTEGER, BIGINT, DECIMAL, VARCHAR, DATE, TIMESTAMP.",
            "  INTEGER and BIGINT values are JSON integers. DECIMAL values are strings. VARCHAR, DATE,",
            "  and TIMESTAMP values are strings. DATE format: YYYY-MM-DD. TIMESTAMP is a local date",
            "  and time, for example 2026-12-19T12:30:00. Use value:null for SQL NULL. Optional",
            "  metadata.database:true requests source-table column metadata in a separate file.",
            "  Unknown fields are rejected. The CLI does not parse or validate SQL as read-only.",
            "",
            "CONNECTION",
            "  --config FILE is a JSON object with required url, driverClass, driverJar fields and",
            "  optional id, displayName, description, user, and passwordEnv fields. id is a stable",
            "  connection identifier; displayName is the human-readable name; description gives its",
            "  purpose or usage notes. The metadata fields are not used to select the config; --config",
            "  selects it by file path. passwordEnv names the environment variable holding",
            "  the password; a password field is not accepted. Supply the JDBC driver JAR separately.",
            "  Relative input, config, and driverJar paths resolve from the current working directory.",
            "  Example Oracle config (replace the URL and JAR path for your database/driver):",
            "    {",
            "      \"id\": \"sv001\",",
            "      \"displayName\": \"社内検証DB\",",
            "      \"description\": \"受注データの動作確認用。読み取り専用。\",",
            "      \"url\": \"jdbc:oracle:thin:@//localhost:1521/ORCLPDB1\",",
            "      \"driverClass\": \"oracle.jdbc.OracleDriver\",",
            "      \"driverJar\": \"/path/to/ojdbc11.jar\",",
            "      \"user\": \"reader\",",
            "      \"passwordEnv\": \"MIKU_RDB_PASSWORD\"",
            "    }",
            "  Set MIKU_RDB_PASSWORD in the process environment before running the command. Omit user",
            "  and passwordEnv for drivers/connections that do not require credentials.",
            "",
            "EXECUTION AND SAFETY",
            "  The CLI runs the statement with PreparedStatement.executeQuery(). Use one SELECT per",
            "  request. This does not guarantee that SQL or database functions are side-effect free.",
            "  Database grants and function privileges are the access control boundary.",
            "  The CLI does not coordinate separate processes. Run queries sequentially. A JDBC timeout",
            "  does not prove that server-side work has stopped; do not retry timeouts automatically.",
            "",
            "OUTPUTS",
            "  --project-root DIR must be inside a Git working tree. Output directory:",
            "    DIR/workplace/YYYYMMDD/miku-rdb-query/",
            "  The date uses Asia/Tokyo. The five-digit sequence starts at 00001 and increases;",
            "  the CLI uses the first sequence without existing run files. Every output path",
            "  must be Git-ignored and untracked before the run; existing run files are not overwritten.",
            "  Files use the name miku-rdb-query-YYYYMMDD-NNNNN with these suffixes:",
            "    .json          saved request",
            "    -rows.jsonl    one JSON object per row, keyed by result column label",
            "    -status.json   pretty-printed execution status",
            "    -metadata.json ordered result-column metadata, when a result set opens",
            "    -database-metadata.json source-table column metadata when metadata.database is true",
            "    -connection.json pretty-printed configured id, displayName, and description, when present",
            "  Before saving, the CLI checks every candidate path with Git: each must be ignored",
            "  and untracked. To inspect a candidate yourself, run both commands (replace DATE/NNNNN):",
            "    git -C DIR check-ignore -v -- workplace/DATE/miku-rdb-query/miku-rdb-query-DATE-NNNNN.json",
            "    git -C DIR ls-files --error-unmatch -- workplace/DATE/miku-rdb-query/miku-rdb-query-DATE-NNNNN.json",
            "  The first must match an ignore rule; the second must exit nonzero (the path is untracked).",
            "  Repeat for -rows.jsonl, -status.json, -metadata.json, -database-metadata.json when",
            "  requested, and -connection.json when connection metadata is configured. The CLI checks these exact",
            "  paths itself and rejects the run if any path is not ignored/untracked; it skips a",
            "  sequence if any run file already exists.",
            "  After the request path is reserved and status.json is written, stdout returns a JSON",
            "  object with absolute input and status paths, plus rows if that file was created and",
            "  metadata if result metadata was written, databaseMetadata if requested and available,",
            "  and connection if a connection metadata file was saved.",
            "  input is the saved request copy, not the --input source.",
            "  Failures before reservation produce no path JSON;",
            "  failure to write status prints \"Cannot write status\" to stderr and returns 6 without",
            "  path JSON. Other failures print a brief status to stderr. stdout contains no row values.",
            "  The request and outputs may contain sensitive SQL, parameters, or data.",
            "",
            "RESULT CONTRACT",
            "  Check status.json before using rows. It includes status, resultComplete, rowsEmitted,",
            "  and bytesEmitted. Use rows only when resultComplete is true; errors or output limits can",
            "  leave a partial rows file. row_limit and byte_limit set resultComplete=false.",
            "  Successful status phase is complete. Failure phase is the last reached stage: connect,",
            "  prepare, execute, metadata, or fetch. Errors add diagnosticCode; JDBC errors also add",
            "  sqlState (possibly null) and vendorCode. Codes: JDBC_TIMEOUT, JDBC_ERROR,",
            "  INVALID_REQUEST, INTERNAL_ERROR. SQLState MKR01 means duplicate labels, MKR02 means",
            "  unsupported Oracle time-zone type, and MKR03 means unsupported JDBC result type.",
            "  Other SQLState/vendorCode values come from the driver. Raw exception text is omitted.",
            "  metadata.json has schemaVersion 2, queryId, and columns with index, columnLabel,",
            "  columnName, catalogName, schemaName, tableName, columnType, columnTypeName, precision,",
            "  scale, nullable. These names correspond to ResultSetMetaData getters. Each column is",
            "  one compact JSON object per line; the outer JSON object is multi-line.",
            "  It is saved before fetching rows, so it does not prove completion.",
            "  database-metadata.json has schemaVersion 1 and uses DatabaseMetaData.getColumns fields:",
            "  tableCatalog, tableSchema, tableName, columnName, dataType, typeName, columnSize,",
            "  decimalDigits, nullable, remarks, columnDef, ordinalPosition, isAutoIncrement,",
            "  isGeneratedColumn, resultColumnIndex, sourceStatus. sourceStatus is matched, not_found,",
            "  ambiguous, or unavailable. Only matched entries include source fields. Oracle requests",
            "  enable remarksReporting, which can be slower. Complete examples are in README.md.",
            "  Example result column lines:",
            "    {\"index\":1,\"columnLabel\":\"ORDER_ID\",\"columnName\":\"ORDER_ID\",\"catalogName\":null,\"schemaName\":\"SALES\",\"tableName\":\"ORDERS\",\"columnType\":4,\"columnTypeName\":\"INTEGER\",\"precision\":32,\"scale\":0,\"nullable\":\"no\"}",
            "    {\"resultColumnIndex\":1,\"tableCatalog\":null,\"tableSchema\":\"SALES\",\"tableName\":\"ORDERS\",\"columnName\":\"ORDER_ID\",\"dataType\":4,\"typeName\":\"INTEGER\",\"columnSize\":32,\"decimalDigits\":0,\"nullable\":\"no\",\"remarks\":null,\"columnDef\":null,\"ordinalPosition\":1,\"isAutoIncrement\":\"NO\",\"isGeneratedColumn\":\"NO\",\"sourceStatus\":\"matched\"}",
            "  Character values become JSON strings; integer and finite floating-point values become",
            "  numbers; booleans become booleans; SQL NULL becomes null; DECIMAL and NUMERIC become",
            "  strings; DATE, TIME, and TIMESTAMP become strings. Duplicate column labels, unsupported",
            "  JDBC types, LOBs, binary values, time-zone-aware values, and non-finite floats are rejected.",
            "  Oracle DATE retains its time component. Oracle JDBC behavior has not been verified against",
            "  a live Oracle database.",
            "",
            "DEFAULT LIMITS",
            "  Input: 1 MiB. Unsupported types are rejected before fetching, including for zero rows.",
            "  JDBC query timeout: 180 seconds. Result: 10,000 rows and 64 MiB of UTF-8",
            "  JSONL, including line breaks. A row is written whole or omitted. The JDBC driver controls",
            "  timeout and cancellation behavior.",
            "",
            "STATUSES AND EXIT CODES",
            "  status value       exit code   resultComplete",
            "  success             0           true",
            "  rejected            2           false",
            "  row_limit           3           false",
            "  byte_limit          3           false",
            "  timeout             4           false",
            "  sql_error           5           false",
            "  internal_error      6           false",
            "  status.json is written after the request path is reserved, including query failures.",
            "  The path JSON is also printed for query failures after reservation when status writing succeeds.",
            "  A rejected status means a rejection after reservation (for example, passwordEnv names an",
            "  unset variable). Invalid arguments/request/config/output path can fail before reservation,",
            "  so no status file or stdout path JSON is available; use the exit code and stderr message.",
            "  Example status: {\"schemaVersion\":1,\"queryId\":\"...\",\"phase\":\"complete\",",
            "    \"status\":\"success\",\"resultComplete\":true,\"rowsEmitted\":2,\"bytesEmitted\":68}.",
            "  Example post-reservation failure adds diagnosticCode/sqlState/vendorCode, sets",
            "  resultComplete=false, and still prints path JSON if status.json was written.",
            "  See README.md for complete stdout, JSONL, metadata, connection, and error examples.",
            "",
            "REFERENCES",
            "  README.md: Query, Result-column metadata, Limits and safety."));
    public static void main(String[] args) { System.exit(run(args, System.in, System.out, System.err)); }

    static int run(String[] args, InputStream stdin, PrintStream stdout, PrintStream stderr) {
        if (args.length == 1 && "--help".equals(args[0])) { stdout.println(HELP); return 0; }
        if (args.length == 1 && "--version".equals(args[0])) { stdout.println("0.4.2"); return 0; }
        Path inputPath = null, rowsPath = null, statusPath = null, metadataPath = null, databaseMetadataPath = null, connectionPath = null;
        boolean metadataWritten = false, databaseMetadataWritten = false, connectionWritten = false;
        ObjectNode status = JSON.createObjectNode();
        int rows = 0; long bytes = 0;
        try {
            if (args.length != 7 || !"query".equals(args[0])) throw new IllegalArgumentException(USAGE);
            Map<String,String> opts = new HashMap<>();
            for (int i=1;i<args.length;i+=2) {
                if (!Arrays.asList("--project-root","--config","--input").contains(args[i]) || opts.put(args[i],args[i+1]) != null)
                    throw new IllegalArgumentException("Invalid options");
            }
            if (opts.size()!=3) throw new IllegalArgumentException(USAGE);
            Path root=Paths.get(opts.get("--project-root")).toRealPath();
            byte[] input = "-".equals(opts.get("--input")) ? readBounded(stdin, 1024*1024) : readBounded(Files.newInputStream(Paths.get(opts.get("--input"))),1024*1024);
            JsonNode request = JSON.readTree(input);
            if (request==null || !request.isObject() || !request.path("sql").isTextual() || request.path("sql").asText().trim().isEmpty() || !request.path("parameters").isArray())
                throw new IllegalArgumentException("Expected sql and parameters array");
            rejectUnknown(request, "sql", "parameters", "metadata");
            boolean databaseMetadataRequested = false;
            if (request.has("metadata")) {
                JsonNode metadataRequest = request.get("metadata");
                if (!metadataRequest.isObject()) throw new IllegalArgumentException("Invalid metadata settings");
                rejectUnknown(metadataRequest, "database");
                if (metadataRequest.has("database")) {
                    if (!metadataRequest.get("database").isBoolean()) throw new IllegalArgumentException("Invalid metadata settings");
                    databaseMetadataRequested = metadataRequest.get("database").asBoolean();
                }
            }
            for (JsonNode parameter : request.path("parameters")) validateParameter(parameter);
            JsonNode connection;
            try (InputStream configInput = Files.newInputStream(Paths.get(opts.get("--config")))) {
                connection = JSON.readTree(configInput);
            }
            if (connection == null || !connection.isObject())
                throw new IllegalArgumentException("Invalid connection settings");
            rejectUnknown(connection, "id", "displayName", "description", "url", "driverClass", "driverJar", "user", "passwordEnv");
            for (String field : Arrays.asList("url", "driverClass", "driverJar")) {
                if (!connection.path(field).isTextual() || connection.path(field).asText().trim().isEmpty())
                    throw new IllegalArgumentException("Missing connection settings");
            }
            for (String field : Arrays.asList("id", "displayName", "description", "user", "passwordEnv")) {
                if (connection.has(field) && (!connection.path(field).isTextual() || connection.path(field).asText().trim().isEmpty()))
                    throw new IllegalArgumentException("Invalid connection settings");
            }
            ObjectNode connectionInfo = JSON.createObjectNode();
            for (String field : Arrays.asList("id", "displayName", "description"))
                if (connection.has(field)) connectionInfo.set(field, connection.get(field));
            String date=LocalDate.now(ZoneId.of("Asia/Tokyo")).format(DateTimeFormatter.BASIC_ISO_DATE);
            Path dir=root.resolve("workplace").resolve(date).resolve("miku-rdb-query");
            String prefix="miku-rdb-query-"+date+"-";
            for (int number=1; number<=99999; number++) {
                String stem=prefix+String.format(Locale.ROOT,"%05d",number);
                Path candidate=dir.resolve(stem+".json");
                if (!ignoredAndUntracked(root, candidate) || !ignoredAndUntracked(root, dir.resolve(stem+"-rows.jsonl")) || !ignoredAndUntracked(root,dir.resolve(stem+"-status.json")) || !ignoredAndUntracked(root,dir.resolve(stem+"-metadata.json")) || (databaseMetadataRequested && !ignoredAndUntracked(root,dir.resolve(stem+"-database-metadata.json"))) || (!connectionInfo.isEmpty() && !ignoredAndUntracked(root,dir.resolve(stem+"-connection.json"))))
                    throw new IllegalArgumentException("Output paths must be Git-ignored and untracked");
                Files.createDirectories(dir);
                boolean occupied=false;
                try (DirectoryStream<Path> stream=Files.newDirectoryStream(dir,stem+"*")) { occupied=stream.iterator().hasNext(); }
                if (occupied) continue;
                try { Files.write(candidate,input,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE); inputPath=candidate; break; }
                catch (FileAlreadyExistsException e) { /* another process reserved it */ }
            }
            if (inputPath==null) throw new IOException("Daily sequence exhausted");
            String stem=inputPath.getFileName().toString().replaceFirst("\\.json$","");
            rowsPath=dir.resolve(stem+"-rows.jsonl"); statusPath=dir.resolve(stem+"-status.json");
            metadataPath=dir.resolve(stem+"-metadata.json");
            if (databaseMetadataRequested) databaseMetadataPath=dir.resolve(stem+"-database-metadata.json");
            status.put("schemaVersion",1); status.put("queryId",stem);
            status.put("phase", "connect");
            if (!connectionInfo.isEmpty()) {
                connectionPath=dir.resolve(stem+"-connection.json");
                Files.write(connectionPath,JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(connectionInfo),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
                connectionWritten=true;
            }
            URL url=Paths.get(connection.path("driverJar").asText()).toAbsolutePath().toUri().toURL();
            try (URLClassLoader loader=new URLClassLoader(new URL[]{url},Main.class.getClassLoader())) {
                Driver driver=(Driver)Class.forName(connection.path("driverClass").asText(),true,loader).getDeclaredConstructor().newInstance();
                Properties properties=new Properties();
                if(connection.path("user").isTextual()) properties.setProperty("user",connection.path("user").asText());
                if(connection.path("passwordEnv").isTextual()) {
                    String password=System.getenv(connection.path("passwordEnv").asText());
                    if(password==null) throw new IllegalArgumentException("Password environment variable is missing");
                    properties.setProperty("password",password);
                }
                if (databaseMetadataRequested && connection.path("driverClass").asText().startsWith("oracle."))
                    properties.setProperty("remarksReporting", "true");
                try (Connection db=driver.connect(connection.path("url").asText(),properties)) {
                    if(db==null) throw new SQLException("Driver does not accept connection URL");
                    boolean oracle = db.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT).contains("oracle");
                    status.put("phase", "prepare");
                    try (PreparedStatement ps=db.prepareStatement(request.path("sql").asText())) {
                        ps.setQueryTimeout(180);
                        int index=1; for(JsonNode p:request.path("parameters")) bind(ps,index++,p);
                        status.put("phase", "execute");
                        try (ResultSet rs=ps.executeQuery(); OutputStream out=Files.newOutputStream(rowsPath,StandardOpenOption.CREATE_NEW)) {
                            status.put("phase", "metadata");
                            ResultSetMetaData md=rs.getMetaData();
                            validateResultMetadata(md, oracle);
                            Files.write(metadataPath, formatColumnMetadata(columnMetadata(md,stem)),
                                    StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
                            metadataWritten = true;
                            if (databaseMetadataRequested) {
                                ObjectNode databaseMetadata = databaseColumnMetadata(db.getMetaData(), md, stem);
                                Files.write(databaseMetadataPath, formatColumnMetadata(databaseMetadata),
                                        StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
                                databaseMetadataWritten = true;
                            }
                            Set<String> labels = new HashSet<>();
                            for (int i = 1; i <= md.getColumnCount(); i++)
                                if (!labels.add(md.getColumnLabel(i))) throw new SQLException("Duplicate column label", "MKR01");
                            String outcome="success";
                            status.put("phase", "fetch");
                            while(rs.next()) {
                                if(rows==MAX_ROWS) { outcome="row_limit"; break; }
                                ObjectNode row=JSON.createObjectNode();
                                for(int i=1;i<=md.getColumnCount();i++) putColumn(row,md.getColumnLabel(i),readColumn(rs,md,i,oracle));
                                LimitedBuffer buffer = new LimitedBuffer(MAX_BYTES - bytes);
                                try { JSON.writeValue(buffer, row); buffer.write('\n'); }
                                catch (OutputLimit ex) { outcome="byte_limit"; break; }
                                byte[] line=buffer.bytes();
                                out.write(line); bytes+=line.length; rows++;
                            }
                            status.put("phase", "complete");
                            status.put("status",outcome); status.put("resultComplete","success".equals(outcome));
                        }
                    }
                }
            }
        } catch (Exception ex) {
            String outcome=ex instanceof SQLTimeoutException ? "timeout" : ex instanceof SQLException ? "sql_error" : ex instanceof IllegalArgumentException ? "rejected" : "internal_error";
            status.put("status",outcome); status.put("resultComplete",false);
            status.put("diagnosticCode", diagnosticCode(ex));
            if (ex instanceof SQLException) {
                SQLException sqlException = (SQLException) ex;
                putNullable(status, "sqlState", sqlException.getSQLState());
                status.put("vendorCode", sqlException.getErrorCode());
            }
            stderr.println("Query failed: "+outcome);
        }
        status.put("rowsEmitted",rows); status.put("bytesEmitted",bytes);
        if(statusPath!=null) {
            try {
                Files.write(statusPath,JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(status),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
                ObjectNode result=JSON.createObjectNode(); result.put("input",inputPath.toString()); result.put("status",statusPath.toString());
                if(rowsPath!=null && Files.exists(rowsPath)) result.put("rows",rowsPath.toString());
                if(metadataWritten) result.put("metadata",metadataPath.toString());
                if(databaseMetadataWritten) result.put("databaseMetadata",databaseMetadataPath.toString());
                if(connectionWritten) result.put("connection",connectionPath.toString());
                stdout.println(JSON.writeValueAsString(result));
            } catch(IOException ex) { stderr.println("Cannot write status"); return 6; }
        }
        String outcome=status.path("status").asText();
        if("success".equals(outcome))return 0;
        if("rejected".equals(outcome))return 2;
        if("row_limit".equals(outcome)||"byte_limit".equals(outcome))return 3;
        if("timeout".equals(outcome))return 4;
        if("sql_error".equals(outcome))return 5;
        return 6;
    }
    static ObjectNode columnMetadata(ResultSetMetaData md, String queryId) throws SQLException {
        ObjectNode result = JSON.createObjectNode();
        result.put("schemaVersion", 2);
        result.put("queryId", queryId);
        ArrayNode columns = result.putArray("columns");
        for (int index = 1; index <= md.getColumnCount(); index++) {
            ObjectNode column = columns.addObject();
            column.put("index", index);
            column.put("columnLabel", md.getColumnLabel(index));
            column.put("columnName", md.getColumnName(index));
            column.put("catalogName", md.getCatalogName(index));
            column.put("schemaName", md.getSchemaName(index));
            column.put("tableName", md.getTableName(index));
            column.put("columnType", md.getColumnType(index));
            column.put("columnTypeName", md.getColumnTypeName(index));
            try { column.put("precision", md.getPrecision(index)); }
            catch (SQLFeatureNotSupportedException ex) { column.putNull("precision"); }
            try { column.put("scale", md.getScale(index)); }
            catch (SQLFeatureNotSupportedException ex) { column.putNull("scale"); }
            int nullable;
            try { nullable = md.isNullable(index); }
            catch (SQLFeatureNotSupportedException ex) { nullable = ResultSetMetaData.columnNullableUnknown; }
            column.put("nullable", nullable == ResultSetMetaData.columnNoNulls ? "no"
                    : nullable == ResultSetMetaData.columnNullable ? "yes" : "unknown");
        }
        return result;
    }

    static String diagnosticCode(Exception error) {
        if (error instanceof SQLTimeoutException) return "JDBC_TIMEOUT";
        if (error instanceof SQLException) return "JDBC_ERROR";
        if (error instanceof IllegalArgumentException) return "INVALID_REQUEST";
        return "INTERNAL_ERROR";
    }

    static void validateResultMetadata(ResultSetMetaData metadata, boolean oracle) throws SQLException {
        for (int index = 1; index <= metadata.getColumnCount(); index++) {
            int type = metadata.getColumnType(index);
            String typeName = metadata.getColumnTypeName(index);
            if (oracle && typeName != null && typeName.toUpperCase(Locale.ROOT).contains("TIME ZONE"))
                throw new SQLException("Unsupported time-zone column", "MKR02");
            if (!isSupportedColumnType(type)) throw new SQLException("Unsupported JDBC column type", "MKR03");
        }
    }

    static boolean isSupportedColumnType(int type) {
        switch (type) {
            case Types.CHAR: case Types.VARCHAR: case Types.LONGVARCHAR:
            case Types.NCHAR: case Types.NVARCHAR: case Types.LONGNVARCHAR:
            case Types.TINYINT: case Types.SMALLINT: case Types.INTEGER: case Types.BIGINT:
            case Types.NUMERIC: case Types.DECIMAL: case Types.REAL: case Types.FLOAT: case Types.DOUBLE:
            case Types.BIT: case Types.BOOLEAN: case Types.DATE: case Types.TIME: case Types.TIMESTAMP:
            case Types.NULL:
                return true;
            default:
                return false;
        }
    }

    static ObjectNode databaseColumnMetadata(DatabaseMetaData database, ResultSetMetaData resultSet, String queryId) throws SQLException {
        ObjectNode result = JSON.createObjectNode();
        result.put("schemaVersion", 1);
        result.put("queryId", queryId);
        ArrayNode columns = result.putArray("columns");
        String escape;
        Map<String,List<ObjectNode>> metadataCache = new HashMap<>();
        try { escape = database.getSearchStringEscape(); }
        catch (SQLException ex) { escape = null; }
        for (int index = 1; index <= resultSet.getColumnCount(); index++) {
            ObjectNode column = columns.addObject();
            column.put("resultColumnIndex", index);
            try {
                String catalog = resultSet.getCatalogName(index);
                String schema = resultSet.getSchemaName(index);
                String table = resultSet.getTableName(index);
                String name = resultSet.getColumnName(index);
                if (table == null || table.isEmpty() || name == null || name.isEmpty()) {
                    column.put("sourceStatus", "unavailable");
                    continue;
                }
                String tableKey = String.valueOf(catalog) + "\u0000" + String.valueOf(schema) + "\u0000" + table;
                List<ObjectNode> tableColumns = metadataCache.get(tableKey);
                if (tableColumns == null) {
                    tableColumns = new ArrayList<>();
                    try (ResultSet source = database.getColumns(emptyToNull(catalog), emptyToNull(schema),
                            escapeMetadataPattern(table, escape), "%")) {
                        while (source.next()) {
                            ObjectNode sourceColumn = databaseColumn(source);
                            sourceColumn.put("_matchCatalog", source.getString("TABLE_CAT"));
                            sourceColumn.put("_matchSchema", source.getString("TABLE_SCHEM"));
                            sourceColumn.put("_matchTable", source.getString("TABLE_NAME"));
                            tableColumns.add(sourceColumn);
                        }
                    }
                    metadataCache.put(tableKey, tableColumns);
                }
                ObjectNode match = null;
                int matches = 0;
                for (ObjectNode sourceColumn : tableColumns) {
                    if (!table.equals(sourceColumn.path("_matchTable").asText()) || !name.equals(sourceColumn.path("columnName").asText())) continue;
                    String sourceCatalog = sourceColumn.path("_matchCatalog").asText(null);
                    String sourceSchema = sourceColumn.path("_matchSchema").asText(null);
                    if (catalog != null && !catalog.isEmpty() && !catalog.equals(sourceCatalog)) continue;
                    if (schema != null && !schema.isEmpty() && !schema.equals(sourceSchema)) continue;
                    match = sourceColumn.deepCopy();
                    match.remove(Arrays.asList("_matchCatalog", "_matchSchema", "_matchTable"));
                    matches++;
                }
                if (matches == 1) {
                    column.setAll(match);
                    column.put("resultColumnIndex", index);
                    column.put("sourceStatus", "matched");
                } else {
                    column.put("sourceStatus", matches == 0 ? "not_found" : "ambiguous");
                }
            } catch (SQLException ex) {
                column.put("sourceStatus", "unavailable");
            }
        }
        return result;
    }

    static ObjectNode databaseColumn(ResultSet source) throws SQLException {
        ObjectNode column = JSON.createObjectNode();
        putNullable(column, "tableCatalog", source.getString("TABLE_CAT"));
        putNullable(column, "tableSchema", source.getString("TABLE_SCHEM"));
        column.put("tableName", source.getString("TABLE_NAME"));
        column.put("columnName", source.getString("COLUMN_NAME"));
        column.put("dataType", source.getInt("DATA_TYPE"));
        column.put("typeName", source.getString("TYPE_NAME"));
        putNullableInt(column, "columnSize", source, "COLUMN_SIZE");
        putNullableInt(column, "decimalDigits", source, "DECIMAL_DIGITS");
        int nullable = source.getInt("NULLABLE");
        column.put("nullable", nullable == DatabaseMetaData.columnNoNulls ? "no"
                : nullable == DatabaseMetaData.columnNullable ? "yes" : "unknown");
        putNullable(column, "remarks", source.getString("REMARKS"));
        putNullable(column, "columnDef", source.getString("COLUMN_DEF"));
        putNullableInt(column, "ordinalPosition", source, "ORDINAL_POSITION");
        putNullable(column, "isAutoIncrement", source.getString("IS_AUTOINCREMENT"));
        putNullable(column, "isGeneratedColumn", source.getString("IS_GENERATEDCOLUMN"));
        return column;
    }

    static void putNullable(ObjectNode object, String field, String value) {
        if (value == null) object.putNull(field); else object.put(field, value);
    }

    static void putNullableInt(ObjectNode object, String field, ResultSet row, String sourceField) throws SQLException {
        int value = row.getInt(sourceField);
        if (row.wasNull()) object.putNull(field); else object.put(field, value);
    }

    static String emptyToNull(String value) { return value == null || value.isEmpty() ? null : value; }

    static String escapeMetadataPattern(String value, String escape) {
        if (escape == null || escape.isEmpty()) return value;
        return value.replace(escape, escape + escape).replace("%", escape + "%").replace("_", escape + "_");
    }

    static byte[] formatColumnMetadata(ObjectNode metadata) throws IOException {
        ArrayNode columns = (ArrayNode) metadata.get("columns");
        StringBuilder json = new StringBuilder();
        json.append("{\n  \"schemaVersion\": ").append(metadata.get("schemaVersion"));
        json.append(",\n  \"queryId\": ").append(JSON.writeValueAsString(metadata.get("queryId").asText()));
        json.append(",\n  \"columns\": [");
        for (int index = 0; index < columns.size(); index++) {
            json.append(index == 0 ? "\n" : ",\n");
            json.append("    ").append(JSON.writeValueAsString(columns.get(index)));
        }
        if (!columns.isEmpty()) json.append('\n').append("  ");
        json.append("]\n}");
        return json.toString().getBytes(StandardCharsets.UTF_8);
    }

    static final class OutputLimit extends IOException {}
    static final class LimitedBuffer extends OutputStream {
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final long max;
        LimitedBuffer(long max) { this.max=max; }
        @Override public void write(int value) throws IOException {
            if ((long)buffer.size()+1>max) throw new OutputLimit();
            buffer.write(value);
        }
        @Override public void write(byte[] value,int offset,int length) throws IOException {
            if ((long)buffer.size()+length>max) throw new OutputLimit();
            buffer.write(value,offset,length);
        }
        byte[] bytes() { return buffer.toByteArray(); }
    }
    static byte[] readBounded(InputStream in,int limit)throws IOException {
        try(InputStream stream=in; ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] buf=new byte[8192]; int n; while((n=stream.read(buf))!=-1){if(out.size()+n>limit)throw new IllegalArgumentException("Input too large");out.write(buf,0,n);} return out.toByteArray();
        }
    }
    static boolean ignoredAndUntracked(Path root,Path path)throws Exception {
        String relative=root.relativize(path).toString();
        Process p=new ProcessBuilder("git","-C",root.toString(),"check-ignore","-q","--",relative).start(); if(p.waitFor()!=0)return false;
        Process tracked=new ProcessBuilder("git","-C",root.toString(),"ls-files","--error-unmatch","--",relative).redirectErrorStream(true).start();
        try(InputStream in=tracked.getInputStream()){while(in.read()!=-1){}}
        return tracked.waitFor()!=0;
    }
    static void rejectUnknown(JsonNode node,String... keys) {
        Set<String> allowed=new HashSet<>(Arrays.asList(keys)); Iterator<String> fields=node.fieldNames();
        while(fields.hasNext()) if(!allowed.contains(fields.next()))throw new IllegalArgumentException("Unknown field");
    }
    static void validateParameter(JsonNode p) {
        if(!p.isObject() || !p.path("type").isTextual() || !p.has("value"))throw new IllegalArgumentException("Invalid parameter");
        rejectUnknown(p,"type","value");
        if(!Arrays.asList("INTEGER","BIGINT","DECIMAL","VARCHAR","DATE","TIMESTAMP").contains(p.path("type").asText()))throw new IllegalArgumentException("Unsupported type");
    }
    static void bind(PreparedStatement ps,int index,JsonNode p)throws SQLException {
        String type=p.path("type").asText(); JsonNode value=p.get("value");
        int sqltype="INTEGER".equals(type)?Types.INTEGER:"BIGINT".equals(type)?Types.BIGINT:"DECIMAL".equals(type)?Types.DECIMAL:"DATE".equals(type)?Types.DATE:"TIMESTAMP".equals(type)?Types.TIMESTAMP:Types.VARCHAR;
        if(value.isNull()){ps.setNull(index,sqltype);return;}
        try {
            switch(type) {
                case "INTEGER": if(!value.canConvertToInt() || !value.isIntegralNumber())throw new IllegalArgumentException(); ps.setInt(index,value.intValue()); break;
                case "BIGINT": if(!value.canConvertToLong() || !value.isIntegralNumber())throw new IllegalArgumentException(); ps.setLong(index,value.longValue());break;
                case "DECIMAL": if(!value.isTextual())throw new IllegalArgumentException();ps.setBigDecimal(index,new BigDecimal(value.asText()));break;
                case "DATE": if(!value.isTextual())throw new IllegalArgumentException();ps.setDate(index,java.sql.Date.valueOf(value.asText()));break;
                case "TIMESTAMP": if(!value.isTextual())throw new IllegalArgumentException();ps.setTimestamp(index,Timestamp.valueOf(value.asText().replace('T',' ')));break;
                default: if(!value.isTextual())throw new IllegalArgumentException();ps.setString(index,value.asText());
            }
        } catch(IllegalArgumentException ex) {throw new IllegalArgumentException("Invalid parameter value");}
    }
    static Object readColumn(ResultSet rs, ResultSetMetaData md, int index, boolean oracle) throws SQLException {
        int type = md.getColumnType(index);
        String name = md.getColumnTypeName(index);
        if (oracle && name != null && name.toUpperCase(Locale.ROOT).contains("TIME ZONE"))
            throw new SQLException("Unsupported time-zone column");
        // Oracle DATE contains a time component even when reported as JDBC DATE.
        if (oracle && "DATE".equalsIgnoreCase(name)) return rs.getTimestamp(index);
        switch (type) {
            case Types.CHAR: case Types.VARCHAR: case Types.LONGVARCHAR:
            case Types.NCHAR: case Types.NVARCHAR: case Types.LONGNVARCHAR:
                return rs.getString(index);
            case Types.TINYINT: case Types.SMALLINT: case Types.INTEGER: {
                int value = rs.getInt(index);
                return rs.wasNull() ? null : Integer.valueOf(value);
            }
            case Types.BIGINT: {
                long value = rs.getLong(index);
                return rs.wasNull() ? null : Long.valueOf(value);
            }
            case Types.NUMERIC: case Types.DECIMAL:
                return rs.getBigDecimal(index);
            case Types.REAL: {
                float value = rs.getFloat(index);
                if (rs.wasNull()) return null;
                if (Float.isNaN(value) || Float.isInfinite(value)) throw new SQLException("Unsupported non-finite number");
                return Float.valueOf(value);
            }
            case Types.FLOAT: case Types.DOUBLE: {
                double value = rs.getDouble(index);
                if (rs.wasNull()) return null;
                if (Double.isNaN(value) || Double.isInfinite(value)) throw new SQLException("Unsupported non-finite number");
                return Double.valueOf(value);
            }
            case Types.BIT: case Types.BOOLEAN: {
                boolean value = rs.getBoolean(index);
                return rs.wasNull() ? null : Boolean.valueOf(value);
            }
            case Types.DATE: return rs.getDate(index);
            case Types.TIME: return rs.getTime(index);
            case Types.TIMESTAMP: return rs.getTimestamp(index);
            case Types.NULL: return null;
            default: throw new SQLException("Unsupported JDBC column type");
        }
    }
    static void putColumn(ObjectNode row,String label,Object value)throws SQLException {
        if(value==null)row.putNull(label);
        else if(value instanceof String)row.put(label,(String)value);
        else if(value instanceof BigDecimal)row.put(label,((BigDecimal)value).toPlainString());
        else if(value instanceof Number || value instanceof Boolean)row.set(label,JSON.valueToTree(value));
        else if(value instanceof java.sql.Date || value instanceof Timestamp || value instanceof Time)row.put(label,value.toString());
        else throw new SQLException("Unsupported column type");
    }
}

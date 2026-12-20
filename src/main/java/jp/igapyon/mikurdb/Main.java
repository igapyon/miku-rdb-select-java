package jp.igapyon.mikurdb;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

public final class Main {
    static final ObjectMapper JSON = JsonSupport.MAPPER;
    static final String USAGE = CliHelp.USAGE;
    static final String HELP = CliHelp.HELP;
    public static void main(String[] args) {
        ProcessWatchdog watchdog = args.length > 0 && "query".equals(args[0])
                ? ProcessWatchdog.start(processTimeoutMillis(QueryLimits.QUERY_TIMEOUT_SECONDS)) : null;
        System.exit(run(args, System.in, System.out, System.err, watchdog));
    }

    static long processTimeoutMillis(int queryTimeoutSeconds) {
        return (queryTimeoutSeconds * 3L + 10L) * 1000L;
    }

    static int run(String[] args, InputStream stdin, PrintStream stdout, PrintStream stderr) {
        return run(args, stdin, stdout, stderr, null);
    }

    private static int run(String[] args, InputStream stdin, PrintStream stdout, PrintStream stderr, ProcessWatchdog watchdog) {
        if (args.length == 1 && "--help".equals(args[0])) { stdout.println(HELP); return 0; }
        if (args.length == 1 && "--version".equals(args[0])) { stdout.println("0.4.6"); return 0; }
        Path inputPath = null, rowsPath = null, statusPath = null, metadataPath = null, databaseMetadataPath = null, connectionPath = null;
        boolean metadataWritten = false, databaseMetadataWritten = false, connectionWritten = false;
        ObjectNode status = JSON.createObjectNode();
        QueryExecutor.Result execution = new QueryExecutor.Result();
        String completedQueryOutcome = null;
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
            ConnectionConfig connectionConfig = ConnectionConfig.read(opts.get("--config"));
            int queryTimeoutSeconds = connectionConfig.queryTimeoutSeconds;
            if (watchdog != null) watchdog.setTimeoutMillis(processTimeoutMillis(queryTimeoutSeconds));
            byte[] input = "-".equals(opts.get("--input")) ? QueryFiles.readBounded(stdin, QueryLimits.MAX_INPUT_BYTES) : QueryFiles.readBounded(Files.newInputStream(Paths.get(opts.get("--input"))), QueryLimits.MAX_INPUT_BYTES);
            QueryRequest query = QueryRequest.parse(JSON.readTree(input));
            boolean databaseMetadataRequested = query.databaseMetadata;
            JsonNode connection = connectionConfig.json;
            ObjectNode connectionInfo = connectionConfig.snapshot;
            QueryFiles files = QueryFiles.reserve(root, input, databaseMetadataRequested, connectionInfo);
            inputPath = files.input;
            rowsPath = files.rows;
            statusPath = files.status;
            metadataPath = files.metadata;
            databaseMetadataPath = files.databaseMetadata;
            connectionPath = files.connection;
            String stem = files.queryId;
            status.put("schemaVersion",1); status.put("queryId",stem);
            status.put("phase", "connect");
            status.put("subStatus", "connecting");
            status.put("status", "running"); status.put("resultComplete", false);
            status.put("rowsEmitted", 0); status.put("bytesEmitted", 0);
            QueryStatus.write(statusPath, status);
            if (connectionPath != null) {
                Files.write(connectionPath,JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(connectionInfo),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
                connectionWritten=true;
            }
            try (JdbcSession session = JdbcSession.open(connection, databaseMetadataRequested, queryTimeoutSeconds)) {
                try {
                    execution = QueryExecutor.execute(session.connection, query, rowsPath,
                            statusPath, metadataPath, databaseMetadataPath, stem,
                            databaseMetadataRequested, status, execution, queryTimeoutSeconds);
                    completedQueryOutcome = status.path("status").asText();
                } finally {
                    String previousSubStatus = status.path("subStatus").asText();
                    status.put("status", "running");
                    status.put("resultComplete", false);
                    QueryExecutor.cleanup(statusPath, status, "closing_connection");
                    status.put("subStatus", previousSubStatus);
                }
            }
        } catch (Exception ex) {
            completedQueryOutcome = null;
            boolean invalidInput = ex instanceof IllegalArgumentException
                    || ex instanceof com.fasterxml.jackson.core.JsonProcessingException;
            String outcome=ex instanceof SQLTimeoutException ? "timeout" : ex instanceof SQLException ? "sql_error" : invalidInput ? "rejected" : "internal_error";
            status.put("status",outcome); status.put("resultComplete",false);
            status.put("diagnosticCode", invalidInput ? "INVALID_REQUEST" : diagnosticCode(ex));
            if (ex instanceof SQLException) {
                SQLException sqlException = (SQLException) ex;
                ResultMetadata.putNullable(status, "sqlState", sqlException.getSQLState());
                status.put("vendorCode", sqlException.getErrorCode());
            }
            stderr.println("Query failed: "+outcome);
        }
        if (completedQueryOutcome != null) {
            status.put("status", completedQueryOutcome);
            status.put("resultComplete", "success".equals(completedQueryOutcome));
        }
        rows = execution.rows;
        bytes = execution.bytes;
        metadataWritten = execution.metadataWritten;
        databaseMetadataWritten = execution.databaseMetadataWritten;
        if ("success".equals(status.path("status").asText())
                || "row_limit".equals(status.path("status").asText())
                || "byte_limit".equals(status.path("status").asText())) {
            status.put("subStatus", "finished");
        }
        status.put("rowsEmitted", rows); status.put("bytesEmitted", bytes);
        if(statusPath!=null) {
            try {
                QueryStatus.write(statusPath, status);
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

    static void writeStatus(Path path, ObjectNode status) throws IOException {
        QueryStatus.write(path, status);
    }

    static ObjectNode columnMetadata(ResultSetMetaData md, String queryId) throws SQLException {
        return ResultMetadata.columns(md, queryId);
    }

    static String diagnosticCode(Exception error) {
        if (error instanceof SQLTimeoutException) return "JDBC_TIMEOUT";
        if (error instanceof SQLException) return "JDBC_ERROR";
        if (error instanceof IllegalArgumentException) return "INVALID_REQUEST";
        return "INTERNAL_ERROR";
    }

    static void validateResultMetadata(ResultSetMetaData metadata, boolean oracle) throws SQLException {
        ResultMetadata.validate(metadata, oracle);
    }

    static boolean isSupportedColumnType(int type) {
        return ResultMetadata.isSupported(type);
    }

    static ObjectNode databaseColumnMetadata(DatabaseMetaData database, ResultSetMetaData resultSet, String queryId) throws SQLException {
        return ResultMetadata.databaseColumns(database, resultSet, queryId);
    }

    static byte[] formatColumnMetadata(ObjectNode metadata) throws IOException {
        return ResultMetadata.format(metadata);
    }

    static byte[] readBounded(InputStream in,int limit)throws IOException { return QueryFiles.readBounded(in, limit); }
    static boolean ignoredAndUntracked(Path root,Path path)throws Exception { return QueryFiles.ignoredAndUntracked(root, path); }
    static void rejectUnknown(JsonNode node,String... keys) { JsonSupport.rejectUnknown(node, keys); }
    static void validateParameter(JsonNode p) {
        JdbcValues.validateParameter(p);
    }
    static void bind(PreparedStatement ps,int index,JsonNode p)throws SQLException {
        JdbcValues.bind(ps, index, p);
    }
    static Object readColumn(ResultSet rs, ResultSetMetaData md, int index, boolean oracle) throws SQLException {
        return JdbcValues.readColumn(rs, md, index, oracle);
    }
    static void putColumn(ObjectNode row,String label,Object value)throws SQLException {
        JdbcValues.putColumn(row, label, value);
    }
}

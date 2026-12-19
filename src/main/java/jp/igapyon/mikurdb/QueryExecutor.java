package jp.igapyon.mikurdb;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;

/** Runs a validated query inside a rollback-only JDBC transaction. */
final class QueryExecutor {
    private QueryExecutor() {}

    static Result execute(Connection connection, QueryRequest query, Path rowsPath, Path statusPath,
            Path metadataPath, Path databaseMetadataPath, String queryId, boolean databaseMetadataRequested,
            ObjectNode status, Result result) throws Exception {
        String outcome = null;
        boolean transactionOpen = false;
        try {
            connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            connection.setAutoCommit(false);
            transactionOpen = true;
            boolean oracle = connection.getMetaData().getDatabaseProductName().toLowerCase(java.util.Locale.ROOT).contains("oracle");
            status.put("phase", "prepare");
            QueryStatus.write(statusPath, status);
            try (PreparedStatement statement = connection.prepareStatement(query.sql,
                    ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
                statement.setQueryTimeout(QueryLimits.QUERY_TIMEOUT_SECONDS);
                statement.setFetchSize(QueryLimits.FETCH_SIZE);
                int parameterIndex = 1;
                for (JsonNode parameter : query.parameters) JdbcValues.bind(statement, parameterIndex++, parameter);
                status.put("phase", "execute");
                QueryStatus.write(statusPath, status);
                try (ResultSet resultSet = statement.executeQuery();
                     OutputStream output = Files.newOutputStream(rowsPath, StandardOpenOption.CREATE_NEW)) {
                    status.put("phase", "metadata");
                    QueryStatus.write(statusPath, status);
                    ResultSetMetaData metadata = resultSet.getMetaData();
                    ResultMetadata.validate(metadata, oracle);
                    Files.write(metadataPath, ResultMetadata.format(ResultMetadata.columns(metadata, queryId)),
                            StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                    result.metadataWritten = true;
                    if (databaseMetadataRequested) {
                        ObjectNode databaseMetadata = ResultMetadata.databaseColumns(connection.getMetaData(), metadata, queryId);
                        Files.write(databaseMetadataPath, ResultMetadata.format(databaseMetadata),
                                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                        result.databaseMetadataWritten = true;
                    }
                    Set<String> labels = new HashSet<>();
                    for (int index = 1; index <= metadata.getColumnCount(); index++)
                        if (!labels.add(metadata.getColumnLabel(index))) throw new SQLException("Duplicate column label", "MKR01");
                    outcome = "success";
                    status.put("phase", "fetch");
                    QueryStatus.write(statusPath, status);
                    JsonlWriter writer = new JsonlWriter(output, JsonSupport.MAPPER, QueryLimits.MAX_BYTES);
                    while (resultSet.next()) {
                        if (result.rows == QueryLimits.MAX_ROWS) { outcome = "row_limit"; break; }
                        ObjectNode row = JsonSupport.MAPPER.createObjectNode();
                        for (int index = 1; index <= metadata.getColumnCount(); index++)
                            JdbcValues.putColumn(row, metadata.getColumnLabel(index), JdbcValues.readColumn(resultSet, metadata, index, oracle));
                        try { writer.write(row); }
                        catch (JsonlWriter.LimitExceeded ex) { outcome = "byte_limit"; break; }
                        result.rows = writer.rows();
                        result.bytes = writer.bytes();
                        if (result.rows % QueryLimits.FETCH_SIZE == 0) {
                            status.put("rowsEmitted", result.rows);
                            status.put("bytesEmitted", result.bytes);
                            QueryStatus.write(statusPath, status);
                        }
                    }
                    if ("row_limit".equals(outcome) || "byte_limit".equals(outcome)) {
                        status.put("rowsEmitted", result.rows);
                        status.put("bytesEmitted", result.bytes);
                        status.put("status", "running");
                        status.put("resultComplete", false);
                        QueryStatus.write(statusPath, status);
                        try { statement.cancel(); }
                        catch (SQLException ignored) { /* Closing the result set is the fallback. */ }
                    }
                    status.put("phase", "complete");
                    status.put("status", outcome);
                    status.put("resultComplete", "success".equals(outcome));
                }
            }
            status.put("phase", "complete");
            status.put("rowsEmitted", result.rows);
            status.put("bytesEmitted", result.bytes);
            status.put("status", "running");
            status.put("resultComplete", false);
            QueryStatus.write(statusPath, status);
            transactionOpen = false;
            connection.rollback();
            status.put("status", outcome);
            status.put("resultComplete", "success".equals(outcome));
            return result;
        } catch (Exception error) {
            if (transactionOpen) {
                transactionOpen = false;
                try { connection.rollback(); }
                catch (SQLException rollbackError) { error.addSuppressed(rollbackError); }
            }
            throw error;
        }
    }

    static final class Result {
        int rows;
        long bytes;
        boolean metadataWritten;
        boolean databaseMetadataWritten;
    }
}

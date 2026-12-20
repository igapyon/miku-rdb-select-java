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
            ObjectNode status, Result result, int queryTimeoutSeconds) throws Exception {
        String outcome = null;
        boolean transactionOpen = false;
        try {
            progress(statusPath, status, "prepare", "setting_transaction_isolation");
            connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            progress(statusPath, status, "prepare", "disabling_auto_commit");
            connection.setAutoCommit(false);
            transactionOpen = true;
            progress(statusPath, status, "prepare", "reading_database_product");
            boolean oracle = connection.getMetaData().getDatabaseProductName().toLowerCase(java.util.Locale.ROOT).contains("oracle");
            progress(statusPath, status, "prepare", "preparing_statement");
            try (PreparedStatement statement = connection.prepareStatement(query.sql,
                    ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
                 AutoCloseable statementCheckpoint = () -> cleanup(statusPath, status, "closing_statement", result)) {
                progress(statusPath, status, "prepare", "configuring_statement");
                statement.setQueryTimeout(queryTimeoutSeconds);
                statement.setFetchSize(QueryLimits.FETCH_SIZE);
                int parameterIndex = 1;
                for (JsonNode parameter : query.parameters) JdbcValues.bind(statement, parameterIndex++, parameter);
                progress(statusPath, status, "execute", "executing_query");
                try (ResultSet resultSet = statement.executeQuery();
                     AutoCloseable resultCheckpoint = () -> cleanup(statusPath, status, "closing_result_set", result);
                     OutputStream output = Files.newOutputStream(rowsPath, StandardOpenOption.CREATE_NEW)) {
                    progress(statusPath, status, "metadata", "reading_result_metadata");
                    ResultSetMetaData metadata = resultSet.getMetaData();
                    ResultMetadata.validate(metadata, oracle);
                    progress(statusPath, status, "metadata", "writing_result_metadata");
                    Files.write(metadataPath, ResultMetadata.format(ResultMetadata.columns(metadata, queryId)),
                            StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                    result.metadataWritten = true;
                    if (databaseMetadataRequested) {
                        progress(statusPath, status, "metadata", "reading_database_metadata");
                        ObjectNode databaseMetadata = ResultMetadata.databaseColumns(connection.getMetaData(), metadata, queryId);
                        Files.write(databaseMetadataPath, ResultMetadata.format(databaseMetadata),
                                StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                        result.databaseMetadataWritten = true;
                    }
                    progress(statusPath, status, "metadata", "validating_result_columns");
                    Set<String> labels = new HashSet<>();
                    for (int index = 1; index <= metadata.getColumnCount(); index++)
                        if (!labels.add(metadata.getColumnLabel(index))) throw new SQLException("Duplicate column label", "MKR01");
                    outcome = "success";
                    progress(statusPath, status, "fetch", "fetching_rows");
                    JsonlWriter writer = new JsonlWriter(output, JsonSupport.MAPPER, QueryLimits.MAX_BYTES);
                    int nextCalls = 0;
                    while (true) {
                        if (nextCalls < 2) {
                            status.put("rowsEmitted", result.rows);
                            status.put("bytesEmitted", result.bytes);
                            String fetchStatus = nextCalls == 0 ? "fetching_first_row" : "fetching_rows";
                            progress(statusPath, status, "fetch", fetchStatus);
                        }
                        boolean hasNext = resultSet.next();
                        nextCalls++;
                        if (!hasNext) break;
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
                    status.put("rowsEmitted", result.rows);
                    status.put("bytesEmitted", result.bytes);
                    progress(statusPath, status, "fetch", "success".equals(outcome) ? "fetch_complete" : "fetch_limit_reached");
                    if ("row_limit".equals(outcome) || "byte_limit".equals(outcome)) {
                        status.put("rowsEmitted", result.rows);
                        status.put("bytesEmitted", result.bytes);
                        status.put("status", "running");
                        status.put("subStatus", "cancelling_statement");
                        status.put("resultComplete", false);
                        QueryStatus.write(statusPath, status);
                        try { statement.cancel(); }
                        catch (SQLException ignored) { /* Closing the result set is the fallback. */ }
                    }
                } catch (Exception error) {
                    restoreFailure(status, result);
                    throw error;
                }
            } catch (Exception error) {
                restoreFailure(status, result);
                throw error;
            }
            status.put("phase", "complete");
            status.put("rowsEmitted", result.rows);
            status.put("bytesEmitted", result.bytes);
            status.put("status", "running");
            status.put("subStatus", "rolling_back");
            status.put("resultComplete", false);
            QueryStatus.write(statusPath, status);
            transactionOpen = false;
            connection.rollback();
            status.put("status", outcome);
            status.put("subStatus", "closing_connection");
            status.put("resultComplete", "success".equals(outcome));
            return result;
        } catch (Exception error) {
            String failedPhase = status.path("phase").asText();
            String failedSubStatus = status.path("subStatus").asText();
            if (transactionOpen) {
                cleanup(statusPath, status, "rolling_back_after_error");
                try { connection.rollback(); }
                catch (SQLException rollbackError) { error.addSuppressed(rollbackError); }
            }
            status.put("phase", failedPhase);
            status.put("subStatus", failedSubStatus);
            throw error;
        }
    }

    private static void restoreFailure(ObjectNode status, Result result) {
        if (result.failurePhase != null) {
            status.put("phase", result.failurePhase);
            status.put("subStatus", result.failureSubStatus);
        }
    }

    private static void cleanup(Path path, ObjectNode status, String subStatus, Result result) {
        if (result.failurePhase == null) {
            result.failurePhase = status.path("phase").asText();
            result.failureSubStatus = status.path("subStatus").asText();
        }
        cleanup(path, status, subStatus);
    }

    static void cleanup(Path statusPath, ObjectNode status, String subStatus) {
        status.put("subStatus", subStatus);
        try { QueryStatus.write(statusPath, status); }
        catch (java.io.IOException ignored) { /* Cleanup must continue if status cannot be written. */ }
    }

    private static void progress(Path statusPath, ObjectNode status, String phase, String subStatus) throws java.io.IOException {
        status.put("phase", phase);
        status.put("subStatus", subStatus);
        QueryStatus.write(statusPath, status);
    }

    static final class Result {
        String failurePhase;
        String failureSubStatus;
        int rows;
        long bytes;
        boolean metadataWritten;
        boolean databaseMetadataWritten;
    }
}

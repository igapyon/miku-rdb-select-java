package jp.igapyon.mikurdb;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.ResultSetMetaData;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.Types;
import java.util.Locale;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Builds and validates metadata describing the JDBC result columns. */
final class ResultMetadata {
    private ResultMetadata() {}

    static ObjectNode columns(ResultSetMetaData metadata, String queryId) throws SQLException {
        ObjectNode result = JsonSupport.MAPPER.createObjectNode();
        result.put("schemaVersion", 2);
        result.put("queryId", queryId);
        ArrayNode columns = result.putArray("columns");
        for (int index = 1; index <= metadata.getColumnCount(); index++) {
            ObjectNode column = columns.addObject();
            column.put("index", index);
            column.put("columnLabel", metadata.getColumnLabel(index));
            column.put("columnName", metadata.getColumnName(index));
            column.put("catalogName", metadata.getCatalogName(index));
            column.put("schemaName", metadata.getSchemaName(index));
            column.put("tableName", metadata.getTableName(index));
            column.put("columnType", metadata.getColumnType(index));
            column.put("columnTypeName", metadata.getColumnTypeName(index));
            try { column.put("precision", metadata.getPrecision(index)); }
            catch (SQLFeatureNotSupportedException ex) { column.putNull("precision"); }
            try { column.put("scale", metadata.getScale(index)); }
            catch (SQLFeatureNotSupportedException ex) { column.putNull("scale"); }
            int nullable;
            try { nullable = metadata.isNullable(index); }
            catch (SQLFeatureNotSupportedException ex) { nullable = ResultSetMetaData.columnNullableUnknown; }
            column.put("nullable", nullable == ResultSetMetaData.columnNoNulls ? "no"
                    : nullable == ResultSetMetaData.columnNullable ? "yes" : "unknown");
        }
        return result;
    }

    static void validate(ResultSetMetaData metadata, boolean oracle) throws SQLException {
        for (int index = 1; index <= metadata.getColumnCount(); index++) {
            int type = metadata.getColumnType(index);
            String typeName = metadata.getColumnTypeName(index);
            if (oracle && typeName != null && typeName.toUpperCase(Locale.ROOT).contains("TIME ZONE"))
                throw new SQLException("Unsupported time-zone column", "MKR02");
            if (!isSupported(type)) throw new SQLException("Unsupported JDBC column type", "MKR03");
        }
    }

    static boolean isSupported(int type) {
        switch (type) {
            case Types.CHAR: case Types.VARCHAR: case Types.LONGVARCHAR:
            case Types.NCHAR: case Types.NVARCHAR: case Types.LONGNVARCHAR:
            case Types.TINYINT: case Types.SMALLINT: case Types.INTEGER: case Types.BIGINT:
            case Types.NUMERIC: case Types.DECIMAL: case Types.REAL: case Types.FLOAT: case Types.DOUBLE:
            case Types.BIT: case Types.BOOLEAN: case Types.DATE: case Types.TIME: case Types.TIMESTAMP:
            case Types.NULL: return true;
            default: return false;
        }
    }

    static byte[] format(ObjectNode metadata) throws IOException {
        ArrayNode columns = (ArrayNode) metadata.get("columns");
        StringBuilder json = new StringBuilder();
        json.append("{\n  \"schemaVersion\": ").append(metadata.get("schemaVersion"));
        json.append(",\n  \"queryId\": ").append(JsonSupport.MAPPER.writeValueAsString(metadata.get("queryId").asText()));
        json.append(",\n  \"columns\": [");
        for (int index = 0; index < columns.size(); index++) {
            json.append(index == 0 ? "\n" : ",\n");
            json.append("    ").append(JsonSupport.MAPPER.writeValueAsString(columns.get(index)));
        }
        if (!columns.isEmpty()) json.append('\n').append("  ");
        json.append("]\n}");
        return json.toString().getBytes(StandardCharsets.UTF_8);
    }

    static ObjectNode databaseColumns(DatabaseMetaData database, ResultSetMetaData resultSet, String queryId) throws SQLException {
        ObjectNode result = JsonSupport.MAPPER.createObjectNode();
        result.put("schemaVersion", 1);
        result.put("queryId", queryId);
        ArrayNode columns = result.putArray("columns");
        String escape;
        Map<String, List<ObjectNode>> metadataCache = new HashMap<>();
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
                String key = String.valueOf(catalog) + "\u0000" + String.valueOf(schema) + "\u0000" + table;
                List<ObjectNode> tableColumns = metadataCache.get(key);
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
                    metadataCache.put(key, tableColumns);
                }
                ObjectNode match = null;
                int matches = 0;
                for (ObjectNode sourceColumn : tableColumns) {
                    if (!table.equals(sourceColumn.path("_matchTable").asText())
                            || !name.equals(sourceColumn.path("columnName").asText())) continue;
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
                } else column.put("sourceStatus", matches == 0 ? "not_found" : "ambiguous");
            } catch (SQLException ex) { column.put("sourceStatus", "unavailable"); }
        }
        return result;
    }

    private static ObjectNode databaseColumn(ResultSet source) throws SQLException {
        ObjectNode column = JsonSupport.MAPPER.createObjectNode();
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

    private static void putNullableInt(ObjectNode object, String field, ResultSet row, String sourceField) throws SQLException {
        int value = row.getInt(sourceField);
        if (row.wasNull()) object.putNull(field); else object.put(field, value);
    }

    private static String emptyToNull(String value) { return value == null || value.isEmpty() ? null : value; }

    private static String escapeMetadataPattern(String value, String escape) {
        if (escape == null || escape.isEmpty()) return value;
        return value.replace(escape, escape + escape).replace("%", escape + "%").replace("_", escape + "_");
    }
}

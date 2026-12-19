package jp.igapyon.mikurdb;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Time;
import java.sql.Types;
import java.util.Arrays;
import java.util.Locale;

/** Converts request parameters and JDBC values to the supported JSON value types. */
final class JdbcValues {
    private JdbcValues() {}

    static void validateParameter(JsonNode parameter) {
        if (!parameter.isObject() || !parameter.path("type").isTextual() || !parameter.has("value"))
            throw new IllegalArgumentException("Invalid parameter");
        JsonSupport.rejectUnknown(parameter, "type", "value");
        if (!Arrays.asList("INTEGER", "BIGINT", "DECIMAL", "VARCHAR", "DATE", "TIMESTAMP")
                .contains(parameter.path("type").asText()))
            throw new IllegalArgumentException("Unsupported type");
    }

    static void bind(PreparedStatement statement, int index, JsonNode parameter) throws SQLException {
        String type = parameter.path("type").asText();
        JsonNode value = parameter.get("value");
        int sqlType = "INTEGER".equals(type) ? Types.INTEGER : "BIGINT".equals(type) ? Types.BIGINT
                : "DECIMAL".equals(type) ? Types.DECIMAL : "DATE".equals(type) ? Types.DATE
                : "TIMESTAMP".equals(type) ? Types.TIMESTAMP : Types.VARCHAR;
        if (value.isNull()) { statement.setNull(index, sqlType); return; }
        try {
            switch (type) {
                case "INTEGER":
                    if (!value.canConvertToInt() || !value.isIntegralNumber()) throw new IllegalArgumentException();
                    statement.setInt(index, value.intValue()); break;
                case "BIGINT":
                    if (!value.canConvertToLong() || !value.isIntegralNumber()) throw new IllegalArgumentException();
                    statement.setLong(index, value.longValue()); break;
                case "DECIMAL":
                    if (!value.isTextual()) throw new IllegalArgumentException();
                    statement.setBigDecimal(index, new BigDecimal(value.asText())); break;
                case "DATE":
                    if (!value.isTextual()) throw new IllegalArgumentException();
                    statement.setDate(index, java.sql.Date.valueOf(value.asText())); break;
                case "TIMESTAMP":
                    if (!value.isTextual()) throw new IllegalArgumentException();
                    statement.setTimestamp(index, Timestamp.valueOf(value.asText().replace('T', ' '))); break;
                default:
                    if (!value.isTextual()) throw new IllegalArgumentException();
                    statement.setString(index, value.asText());
            }
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid parameter value");
        }
    }

    static Object readColumn(ResultSet resultSet, ResultSetMetaData metadata, int index, boolean oracle)
            throws SQLException {
        int type = metadata.getColumnType(index);
        String name = metadata.getColumnTypeName(index);
        if (oracle && name != null && name.toUpperCase(Locale.ROOT).contains("TIME ZONE"))
            throw new SQLException("Unsupported time-zone column");
        if (oracle && "DATE".equalsIgnoreCase(name)) return resultSet.getTimestamp(index);
        switch (type) {
            case Types.CHAR: case Types.VARCHAR: case Types.LONGVARCHAR:
            case Types.NCHAR: case Types.NVARCHAR: case Types.LONGNVARCHAR:
                return resultSet.getString(index);
            case Types.TINYINT: case Types.SMALLINT: case Types.INTEGER: {
                int value = resultSet.getInt(index);
                return resultSet.wasNull() ? null : Integer.valueOf(value);
            }
            case Types.BIGINT: {
                long value = resultSet.getLong(index);
                return resultSet.wasNull() ? null : Long.valueOf(value);
            }
            case Types.NUMERIC: case Types.DECIMAL: return resultSet.getBigDecimal(index);
            case Types.REAL: {
                float value = resultSet.getFloat(index);
                if (resultSet.wasNull()) return null;
                if (Float.isNaN(value) || Float.isInfinite(value)) throw new SQLException("Unsupported non-finite number");
                return Float.valueOf(value);
            }
            case Types.FLOAT: case Types.DOUBLE: {
                double value = resultSet.getDouble(index);
                if (resultSet.wasNull()) return null;
                if (Double.isNaN(value) || Double.isInfinite(value)) throw new SQLException("Unsupported non-finite number");
                return Double.valueOf(value);
            }
            case Types.BIT: case Types.BOOLEAN: {
                boolean value = resultSet.getBoolean(index);
                return resultSet.wasNull() ? null : Boolean.valueOf(value);
            }
            case Types.DATE: return resultSet.getDate(index);
            case Types.TIME: return resultSet.getTime(index);
            case Types.TIMESTAMP: return resultSet.getTimestamp(index);
            case Types.NULL: return null;
            default: throw new SQLException("Unsupported JDBC column type");
        }
    }

    static void putColumn(ObjectNode row, String label, Object value) throws SQLException {
        if (value == null) row.putNull(label);
        else if (value instanceof String) row.put(label, (String) value);
        else if (value instanceof BigDecimal) row.put(label, ((BigDecimal) value).toPlainString());
        else if (value instanceof Number || value instanceof Boolean) row.set(label, JsonSupport.MAPPER.valueToTree(value));
        else if (value instanceof java.sql.Date || value instanceof Timestamp || value instanceof Time)
            row.put(label, value.toString());
        else throw new SQLException("Unsupported column type");
    }
}

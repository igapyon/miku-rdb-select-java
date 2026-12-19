package jp.igapyon.mikurdb;

import com.fasterxml.jackson.databind.JsonNode;

/** Validated query request data. */
final class QueryRequest {
    final String sql;
    final JsonNode parameters;
    final boolean databaseMetadata;

    private QueryRequest(String sql, JsonNode parameters, boolean databaseMetadata) {
        this.sql = sql;
        this.parameters = parameters;
        this.databaseMetadata = databaseMetadata;
    }

    static QueryRequest parse(JsonNode request) {
        if (request == null || !request.isObject() || !request.path("sql").isTextual()
                || request.path("sql").asText().trim().isEmpty() || !request.path("parameters").isArray())
            throw new IllegalArgumentException("Expected sql and parameters array");
        JsonSupport.rejectUnknown(request, "sql", "parameters", "metadata");
        boolean databaseMetadata = false;
        if (request.has("metadata")) {
            JsonNode metadata = request.get("metadata");
            if (!metadata.isObject()) throw new IllegalArgumentException("Invalid metadata settings");
            JsonSupport.rejectUnknown(metadata, "database");
            if (metadata.has("database")) {
                if (!metadata.get("database").isBoolean()) throw new IllegalArgumentException("Invalid metadata settings");
                databaseMetadata = metadata.get("database").asBoolean();
            }
        }
        for (JsonNode parameter : request.path("parameters")) JdbcValues.validateParameter(parameter);
        return new QueryRequest(request.path("sql").asText(), request.path("parameters"), databaseMetadata);
    }
}

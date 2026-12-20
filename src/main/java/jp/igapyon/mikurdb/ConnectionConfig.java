package jp.igapyon.mikurdb;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;

/** Parsed connection settings and the optional public connection snapshot. */
final class ConnectionConfig {
    final JsonNode json;
    final ObjectNode snapshot;
    final int queryTimeoutSeconds;

    private ConnectionConfig(JsonNode json, ObjectNode snapshot, int queryTimeoutSeconds) {
        this.json = json;
        this.snapshot = snapshot;
        this.queryTimeoutSeconds = queryTimeoutSeconds;
    }

    static ConnectionConfig read(String file) throws IOException {
        JsonNode config;
        try (InputStream input = Files.newInputStream(Paths.get(file))) {
            config = JsonSupport.MAPPER.readTree(input);
        }
        if (config == null || !config.isObject()) throw new IllegalArgumentException("Invalid connection settings");
        JsonSupport.rejectUnknown(config, "id", "displayName", "description", "url", "driverClass", "driverJar", "user", "passwordEnv", "queryTimeoutSeconds");
        for (String field : Arrays.asList("url", "driverClass", "driverJar")) {
            if (!config.path(field).isTextual() || config.path(field).asText().trim().isEmpty())
                throw new IllegalArgumentException("Missing connection settings");
        }
        for (String field : Arrays.asList("id", "displayName", "description", "user", "passwordEnv")) {
            if (config.has(field) && (!config.path(field).isTextual() || config.path(field).asText().trim().isEmpty()))
                throw new IllegalArgumentException("Invalid connection settings");
        }
        int queryTimeoutSeconds = QueryLimits.QUERY_TIMEOUT_SECONDS;
        if (config.has("queryTimeoutSeconds")) {
            JsonNode timeout = config.get("queryTimeoutSeconds");
            if (!timeout.isIntegralNumber() || !timeout.canConvertToInt())
                throw new IllegalArgumentException("Invalid queryTimeoutSeconds");
            queryTimeoutSeconds = QueryLimits.normalizeQueryTimeoutSeconds(timeout.intValue());
            if (queryTimeoutSeconds > 1073741) throw new IllegalArgumentException("queryTimeoutSeconds exceeds maximum");
        }
        ObjectNode snapshot = JsonSupport.MAPPER.createObjectNode();
        for (String field : Arrays.asList("id", "displayName", "description"))
            if (config.has(field)) snapshot.set(field, config.get(field));
        snapshot.put("queryTimeoutSeconds", queryTimeoutSeconds);
        if (config.path("url").asText().startsWith("jdbc:oracle:thin:"))
            snapshot.put("oracleReadTimeoutSeconds", queryTimeoutSeconds * 2L);
        else snapshot.putNull("oracleReadTimeoutSeconds");
        snapshot.put("processTimeoutSeconds", Main.processTimeoutMillis(queryTimeoutSeconds) / 1000L);
        return new ConnectionConfig(config, snapshot, queryTimeoutSeconds);
    }
}

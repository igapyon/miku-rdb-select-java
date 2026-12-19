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

    private ConnectionConfig(JsonNode json, ObjectNode snapshot) {
        this.json = json;
        this.snapshot = snapshot;
    }

    static ConnectionConfig read(String file) throws IOException {
        JsonNode config;
        try (InputStream input = Files.newInputStream(Paths.get(file))) {
            config = JsonSupport.MAPPER.readTree(input);
        }
        if (config == null || !config.isObject()) throw new IllegalArgumentException("Invalid connection settings");
        JsonSupport.rejectUnknown(config, "id", "displayName", "description", "url", "driverClass", "driverJar", "user", "passwordEnv");
        for (String field : Arrays.asList("url", "driverClass", "driverJar")) {
            if (!config.path(field).isTextual() || config.path(field).asText().trim().isEmpty())
                throw new IllegalArgumentException("Missing connection settings");
        }
        for (String field : Arrays.asList("id", "displayName", "description", "user", "passwordEnv")) {
            if (config.has(field) && (!config.path(field).isTextual() || config.path(field).asText().trim().isEmpty()))
                throw new IllegalArgumentException("Invalid connection settings");
        }
        ObjectNode snapshot = JsonSupport.MAPPER.createObjectNode();
        for (String field : Arrays.asList("id", "displayName", "description"))
            if (config.has(field)) snapshot.set(field, config.get(field));
        return new ConnectionConfig(config, snapshot);
    }
}

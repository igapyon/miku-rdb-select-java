package jp.igapyon.mikurdb;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Properties;

/** Owns the driver class loader and JDBC connection for one query. */
final class JdbcSession implements AutoCloseable {
    final Connection connection;
    private final URLClassLoader loader;

    private JdbcSession(Connection connection, URLClassLoader loader) {
        this.connection = connection;
        this.loader = loader;
    }

    static JdbcSession open(JsonNode config, boolean databaseMetadata, int queryTimeoutSeconds) throws Exception {
        URL driverUrl = Paths.get(config.path("driverJar").asText()).toAbsolutePath().toUri().toURL();
        URLClassLoader loader = new URLClassLoader(new URL[] { driverUrl }, JdbcSession.class.getClassLoader());
        try {
            Driver driver = (Driver) Class.forName(config.path("driverClass").asText(), true, loader)
                    .getDeclaredConstructor().newInstance();
            Properties properties = new Properties();
            if (config.path("user").isTextual()) properties.setProperty("user", config.path("user").asText());
            if (config.path("passwordEnv").isTextual()) {
                String password = System.getenv(config.path("passwordEnv").asText());
                if (password == null) throw new IllegalArgumentException("Password environment variable is missing");
                properties.setProperty("password", password);
            }
            if (databaseMetadata && config.path("driverClass").asText().startsWith("oracle."))
                properties.setProperty("remarksReporting", "true");
            String url = config.path("url").asText();
            configureReadTimeout(url, properties, queryTimeoutSeconds);
            Connection connection = driver.connect(url, properties);
            if (connection == null) throw new SQLException("Driver does not accept connection URL");
            return new JdbcSession(connection, loader);
        } catch (Exception error) {
            try { loader.close(); } catch (Exception closeError) { error.addSuppressed(closeError); }
            throw error;
        }
    }

    static void configureReadTimeout(String url, Properties properties, int queryTimeoutSeconds) {
        if (url.startsWith("jdbc:oracle:thin:"))
            properties.setProperty("oracle.jdbc.ReadTimeout", Long.toString(queryTimeoutSeconds * 2L * 1000L));
    }

    @Override public void close() throws Exception {
        Exception failure = null;
        try { connection.close(); } catch (Exception error) { failure = error; }
        try { loader.close(); } catch (Exception error) {
            if (failure == null) failure = error; else failure.addSuppressed(error);
        }
        if (failure != null) throw failure;
    }
}

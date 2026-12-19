package jp.igapyon.mikurdb;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Arrays;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** File and Git worktree helpers used while reserving query output paths. */
final class QueryFiles {
    final Path input;
    final Path rows;
    final Path status;
    final Path metadata;
    final Path databaseMetadata;
    final Path connection;
    final String queryId;

    private QueryFiles(Path input, Path dir, String queryId, boolean database, boolean connectionInfo) {
        this.input = input;
        this.queryId = queryId;
        this.rows = dir.resolve(queryId + "-rows.jsonl");
        this.status = dir.resolve(queryId + "-status.json");
        this.metadata = dir.resolve(queryId + "-metadata.json");
        this.databaseMetadata = database ? dir.resolve(queryId + "-database-metadata.json") : null;
        this.connection = connectionInfo ? dir.resolve(queryId + "-connection.json") : null;
    }

    static QueryFiles reserve(Path root, byte[] request, boolean databaseMetadata, ObjectNode connectionInfo) throws Exception {
        String date = LocalDate.now(ZoneId.of("Asia/Tokyo")).format(DateTimeFormatter.BASIC_ISO_DATE);
        Path dir = root.resolve("workplace").resolve(date).resolve("miku-rdb-query");
        String prefix = "miku-rdb-query-" + date + "-";
        for (int number = 1; number <= 99999; number++) {
            String id = prefix + String.format(Locale.ROOT, "%05d", number);
            Path candidate = dir.resolve(id + ".json");
            Path[] outputPaths = {
                candidate, dir.resolve(id + "-rows.jsonl"), dir.resolve(id + "-status.json"),
                dir.resolve(id + "-metadata.json"),
                databaseMetadata ? dir.resolve(id + "-database-metadata.json") : null,
                connectionInfo.isEmpty() ? null : dir.resolve(id + "-connection.json")
            };
            for (Path output : outputPaths)
                if (output != null && !ignoredAndUntracked(root, output))
                    throw new IllegalArgumentException("Output paths must be Git-ignored and untracked");
            Files.createDirectories(dir);
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, id + "*")) {
                if (stream.iterator().hasNext()) continue;
            }
            try {
                Files.write(candidate, request, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                return new QueryFiles(candidate, dir, id, databaseMetadata, !connectionInfo.isEmpty());
            } catch (FileAlreadyExistsException ignored) { }
        }
        throw new IOException("Daily sequence exhausted");
    }

    static byte[] readBounded(InputStream input, int limit) throws IOException {
        try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = stream.read(buffer)) != -1) {
                if (output.size() + count > limit) throw new IllegalArgumentException("Input too large");
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    static boolean ignoredAndUntracked(Path root, Path path) throws Exception {
        String relative = root.relativize(path).toString();
        Process ignored = new ProcessBuilder("git", "-C", root.toString(), "check-ignore", "-q", "--", relative).start();
        if (ignored.waitFor() != 0) return false;
        Process tracked = new ProcessBuilder("git", "-C", root.toString(), "ls-files", "--error-unmatch", "--", relative)
                .redirectErrorStream(true).start();
        try (InputStream output = tracked.getInputStream()) { while (output.read() != -1) { } }
        return tracked.waitFor() != 0;
    }
}

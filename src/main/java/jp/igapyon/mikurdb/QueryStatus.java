package jp.igapyon.mikurdb;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/** Writes status snapshots through a temporary file so readers never see partial JSON. */
final class QueryStatus {
    private QueryStatus() {}

    static void write(Path path, ObjectNode status) throws IOException {
        Path temporary = Files.createTempFile(path.getParent(), path.getFileName().toString() + ".", ".tmp");
        try {
            Files.write(temporary, JsonSupport.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsBytes(status),
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}

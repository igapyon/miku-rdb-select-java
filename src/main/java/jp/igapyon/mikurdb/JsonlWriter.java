package jp.igapyon.mikurdb;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/** Writes complete UTF-8 JSON lines while enforcing the output byte budget. */
final class JsonlWriter {
    static final class LimitExceeded extends IOException { }
    private final OutputStream output;
    private final ObjectMapper json;
    private final long maxBytes;
    private long bytes;
    private int rows;

    JsonlWriter(OutputStream output, ObjectMapper json, long maxBytes) {
        this.output = output;
        this.json = json;
        this.maxBytes = maxBytes;
    }

    void write(ObjectNode row) throws IOException {
        LimitedBuffer buffer = new LimitedBuffer(maxBytes - bytes);
        try { json.writeValue(buffer, row); buffer.write('\n'); }
        catch (LimitExceeded ex) { throw ex; }
        byte[] line = buffer.bytes();
        output.write(line);
        bytes += line.length;
        rows++;
    }

    int rows() { return rows; }
    long bytes() { return bytes; }

    private static final class LimitedBuffer extends OutputStream {
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final long max;
        LimitedBuffer(long max) { this.max = max; }
        @Override public void write(int value) throws IOException {
            if ((long) buffer.size() + 1 > max) throw new LimitExceeded();
            buffer.write(value);
        }
        @Override public void write(byte[] value, int offset, int length) throws IOException {
            if ((long) buffer.size() + length > max) throw new LimitExceeded();
            buffer.write(value, offset, length);
        }
        byte[] bytes() { return buffer.toByteArray(); }
    }
}

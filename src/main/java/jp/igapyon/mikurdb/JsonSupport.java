package jp.igapyon.mikurdb;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

final class JsonSupport {
    static final ObjectMapper MAPPER = new ObjectMapper();
    private JsonSupport() {}

    static void rejectUnknown(JsonNode node, String... allowedNames) {
        Set<String> allowed = new HashSet<>(Arrays.asList(allowedNames));
        Iterator<String> fields = node.fieldNames();
        while (fields.hasNext())
            if (!allowed.contains(fields.next())) throw new IllegalArgumentException("Unknown field");
    }
}

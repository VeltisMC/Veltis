package org.veltismc.security.resourceguard.inspection;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import org.veltismc.security.resourceguard.model.Confidence;
import org.veltismc.security.resourceguard.model.DetectionFinding;
import org.veltismc.security.resourceguard.model.Severity;

/** Bounded JSON validation; also validates pack.mcmeta's required fields. */
public final class JsonInspector {

    private static final int MAX_JSON_BYTES = 2 * 1024 * 1024;
    private static final int MAX_DEPTH = 64;
    private static final int MAX_TOKENS = 100_000;
    private static final int MAX_STRING = 65_536;

    private final InspectionContext context;

    public JsonInspector(InspectionContext context) {
        this.context = context;
    }

    public void inspect(String path, byte[] bytes) {
        if (bytes.length > MAX_JSON_BYTES) {
            context.add(new DetectionFinding("VRG-RP-007", Severity.MEDIUM, Confidence.HIGH,
                    path, "JSON file exceeds " + MAX_JSON_BYTES + " bytes",
                    "VRG-CONTENT-OVERSIZED"));
            return;
        }
        JsonReader reader = new JsonReader(new StringReader(new String(bytes, StandardCharsets.UTF_8)));
        reader.setLenient(false);
        try {
            int[] tokens = {0};
            readValue(reader, 0, tokens);
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                context.add(new DetectionFinding("VRG-RP-002", Severity.MEDIUM, Confidence.HIGH,
                        path, "trailing content after JSON document", "VRG-CONTENT-JSON"));
            }
        } catch (IOException | IllegalStateException e) {
            context.add(new DetectionFinding("VRG-RP-002", Severity.MEDIUM, Confidence.HIGH,
                    path, "malformed JSON: " + e.getMessage(), "VRG-CONTENT-JSON"));
            return;
        }
        if (path.equals("pack.mcmeta")) {
            validatePackMeta(bytes, path);
        }
    }

    private void readValue(JsonReader reader, int depth, int[] tokens) throws IOException {
        context.checkActive();
        if (++tokens[0] > MAX_TOKENS || depth > MAX_DEPTH) {
            context.add(new DetectionFinding("VRG-RP-004", Severity.MEDIUM, Confidence.HIGH,
                    "<json>", "JSON exceeds the token or depth limit", "VRG-CONTENT-JSON"));
            throw new IOException("JSON complexity limit exceeded");
        }
        JsonToken token = reader.peek();
        switch (token) {
            case BEGIN_OBJECT -> {
                reader.beginObject();
                Set<String> keys = new HashSet<>();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    if (!keys.add(name)) {
                        context.add(new DetectionFinding("VRG-RP-003", Severity.LOW, Confidence.MEDIUM,
                                "<json>", "duplicate JSON key: " + name, "VRG-CONTENT-JSON"));
                    }
                    readValue(reader, depth + 1, tokens);
                }
                reader.endObject();
            }
            case BEGIN_ARRAY -> {
                reader.beginArray();
                while (reader.hasNext()) {
                    readValue(reader, depth + 1, tokens);
                }
                reader.endArray();
            }
            case STRING -> {
                String value = reader.nextString();
                if (value.length() > MAX_STRING) {
                    throw new IOException("JSON string exceeds the configured limit");
                }
            }
            case NUMBER -> reader.nextString();
            case BOOLEAN -> reader.nextBoolean();
            case NULL -> reader.nextNull();
            default -> throw new IOException("unexpected JSON token " + token);
        }
    }

    private void validatePackMeta(byte[] bytes, String path) {
        try {
            com.google.gson.JsonElement root = com.google.gson.JsonParser.parseString(
                    new String(bytes, StandardCharsets.UTF_8));
            if (!root.isJsonObject() || !root.getAsJsonObject().has("pack")
                    || !root.getAsJsonObject().get("pack").isJsonObject()) {
                throw new IOException("missing 'pack' object");
            }
            com.google.gson.JsonObject pack = root.getAsJsonObject().getAsJsonObject("pack");
            if (!pack.has("pack_format") || !pack.get("pack_format").isJsonPrimitive()
                    || !pack.get("pack_format").getAsJsonPrimitive().isNumber()) {
                throw new IOException("missing numeric pack_format");
            }
            int format = pack.get("pack_format").getAsInt();
            if (format < 1 || format > 1000) {
                throw new IOException("pack_format out of supported range");
            }
            if (!pack.has("description")) {
                throw new IOException("missing description");
            }
        } catch (IOException | IllegalStateException | NumberFormatException e) {
            context.add(new DetectionFinding("VRG-RP-001", Severity.HIGH, Confidence.HIGH,
                    path, "invalid pack.mcmeta: " + e.getMessage(), "VRG-CONTENT-METADATA"));
        }
    }
}

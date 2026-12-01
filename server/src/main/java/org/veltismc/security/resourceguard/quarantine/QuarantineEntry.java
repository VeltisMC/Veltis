package org.veltismc.security.resourceguard.quarantine;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.regex.Pattern;
import org.veltismc.security.resourceguard.intake.ResourcePackSource;
import org.veltismc.security.resourceguard.model.RiskClassification;
import org.veltismc.security.resourceguard.model.ScanDecision;

/** Forensic record for one quarantined content hash. */
public record QuarantineEntry(
        String sha256,
        ResourcePackSource source,
        String sourceId,
        Instant quarantinedAt,
        RiskClassification classification,
        ScanDecision decision,
        String reason,
        String reviewStatus,
        String reviewer,
        String reviewReason,
        Instant reviewedAt) {

    private static final Pattern HASH = Pattern.compile("[a-f0-9]{64}");

    public static boolean isValidHash(String value) {
        return value != null && HASH.matcher(value).matches();
    }

    public String id() {
        return sha256.substring(0, Math.min(12, sha256.length()));
    }

    public String toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("sha256", sha256);
        root.addProperty("source", source.name());
        root.addProperty("sourceId", sourceId);
        root.addProperty("quarantinedAt", quarantinedAt.toString());
        root.addProperty("classification", classification.name());
        root.addProperty("decision", decision.name());
        root.addProperty("reason", reason);
        root.addProperty("reviewStatus", reviewStatus);
        root.addProperty("reviewer", reviewer == null ? "" : reviewer);
        root.addProperty("reviewReason", reviewReason == null ? "" : reviewReason);
        root.addProperty("reviewedAt", reviewedAt == null ? "" : reviewedAt.toString());
        return root.toString();
    }

    public static QuarantineEntry read(Path file) throws Exception {
        JsonObject root = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        String reviewed = text(root, "reviewedAt");
        String sha256 = text(root, "sha256");
        if (!isValidHash(sha256)) {
            throw new IllegalArgumentException("quarantine entry has an invalid content hash");
        }
        return new QuarantineEntry(
                sha256, ResourcePackSource.valueOf(text(root, "source")),
                text(root, "sourceId"), Instant.parse(text(root, "quarantinedAt")),
                RiskClassification.valueOf(text(root, "classification")),
                ScanDecision.valueOf(text(root, "decision")), text(root, "reason"),
                text(root, "reviewStatus"), text(root, "reviewer"),
                text(root, "reviewReason"), reviewed.isEmpty() ? null : Instant.parse(reviewed));
    }

    private static String text(JsonObject object, String name) {
        var value = object.get(name);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : "";
    }
}

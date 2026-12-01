package org.veltismc.security.resourceguard.inspection;

import java.util.Locale;
import java.util.regex.Pattern;
import org.veltismc.security.resourceguard.archive.ArchiveInspector;
import org.veltismc.security.resourceguard.font.FontInspector;
import org.veltismc.security.resourceguard.model.Confidence;
import org.veltismc.security.resourceguard.model.DetectionFinding;
import org.veltismc.security.resourceguard.model.Severity;

/** Inspects the resource-pack structure and the retained bytes of archive entries. */
public final class ResourcePackInspector {

    private static final Pattern NAMESPACE = Pattern.compile("[a-z0-9_.-]{1,64}");
    private static final int MAX_UNFAMILIAR_FINDINGS = 8;

    private final InspectionContext context;

    public ResourcePackInspector(InspectionContext context) {
        this.context = context;
    }

    public void inspect(ArchiveInspector.Result archive) {
        if (!archive.usable()) {
            context.add(new DetectionFinding("VRG-SCAN-001", Severity.MEDIUM, Confidence.HIGH,
                    "<archive>", "archive structure could not be fully verified",
                    "VRG-SCAN-INCOMPLETE"));
            return;
        }
        boolean hasMeta = false;
        int unfamiliar = 0;
        JsonInspector json = new JsonInspector(context);
        TextureInspector textures = new TextureInspector(context);
        FileInspector files = new FileInspector(context);
        FontInspector fonts = new FontInspector(context);
        for (ArchiveInspector.Entry entry : archive.entries()) {
            context.checkActive();
            String path = entry.name();
            if (path.endsWith("/")) continue;
            if (path.equals("pack.mcmeta") || path.equals("pack.mcmeta.json")) hasMeta = true;
            byte[] bytes = entry.content();
            if (entry.truncated()) {
                context.add(new DetectionFinding("VRG-SCAN-002", Severity.HIGH, Confidence.HIGH,
                        path, "entry exceeded the inspection byte budget and was not verified",
                        "VRG-SCAN-INCOMPLETE"));
                continue;
            }

            if (path.toLowerCase(Locale.ROOT).endsWith(".json")) {
                json.inspect(path, bytes);
            }
            files.inspect(path, bytes);
            textures.inspect(path, bytes);
            fonts.inspect(path, bytes);
            validateResourceLocation(path);
            if (path.indexOf('.') < 0 && unfamiliar++ < MAX_UNFAMILIAR_FINDINGS) {
                context.add(new DetectionFinding("VRG-RP-015", Severity.INFO, Confidence.MEDIUM,
                        path, "extension-less file; content checked by magic bytes only",
                        "VRG-CONTENT-UNKNOWN"));
            }
        }
        if (!hasMeta) {
            context.add(new DetectionFinding("VRG-RP-016", Severity.HIGH, Confidence.HIGH,
                    "pack.mcmeta", "resource pack has no pack.mcmeta metadata file",
                    "VRG-CONTENT-METADATA"));
        }
    }

    private void validateResourceLocation(String path) {
        if (!path.startsWith("assets/") && !path.startsWith("data/")) return;
        String[] parts = path.split("/", 3);
        if (parts.length < 2 || !NAMESPACE.matcher(parts[1]).matches()) {
            context.add(new DetectionFinding("VRG-RP-017", Severity.LOW, Confidence.MEDIUM,
                    path, "invalid resource-pack namespace", "VRG-CONTENT-RESOURCE-LOCATION"));
        }
    }
}

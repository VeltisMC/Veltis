package org.veltismc.security.resourceguard.inspection;

import java.util.Locale;
import java.util.Set;
import org.veltismc.security.resourceguard.model.Confidence;
import org.veltismc.security.resourceguard.model.DetectionFinding;
import org.veltismc.security.resourceguard.model.Severity;

/** Detects executable payloads and records unfamiliar content without naming it malicious. */
public final class FileInspector {

    private static final Set<String> EXECUTABLE_EXTENSIONS = Set.of(
            ".exe", ".dll", ".so", ".dylib", ".bat", ".cmd", ".ps1", ".vbs", ".jar", ".class");
    private static final Set<String> UNFAMILIAR_EXTENSIONS = Set.of(
            ".js", ".jsp", ".php", ".py", ".rb", ".sh", ".msi", ".scr", ".com", ".lnk");

    private final InspectionContext context;

    public FileInspector(InspectionContext context) {
        this.context = context;
    }

    public void inspect(String path, byte[] bytes) {
        String lower = path.toLowerCase(Locale.ROOT);
        String executableMagic = executableMagic(bytes);
        if (executableMagic != null) {
            context.add(new DetectionFinding("VRG-RP-011", Severity.CRITICAL, Confidence.CONFIRMED,
                    path, "executable payload detected: " + executableMagic,
                    "VRG-CONTENT-EXECUTABLE"));
            return;
        }
        if (EXECUTABLE_EXTENSIONS.stream().anyMatch(lower::endsWith)) {
            context.add(new DetectionFinding("VRG-RP-012", Severity.HIGH, Confidence.HIGH,
                    path, "executable file extension in a resource pack", "VRG-CONTENT-EXECUTABLE"));
        } else if (UNFAMILIAR_EXTENSIONS.stream().anyMatch(lower::endsWith)) {
            context.add(new DetectionFinding("VRG-RP-013", Severity.INFO, Confidence.MEDIUM,
                    path, "unfamiliar extension; no executable payload identified",
                    "VRG-CONTENT-UNKNOWN"));
        }
        if (startsWith(bytes, new byte[]{'P', 'K', 3, 4})) {
            context.add(new DetectionFinding("VRG-RP-014", Severity.HIGH, Confidence.MEDIUM,
                    path, "nested ZIP data found inside an archive entry; content is not verified",
                    "VRG-CONTENT-UNKNOWN"));
        }
    }

    private static String executableMagic(byte[] bytes) {
        if (startsWith(bytes, new byte[]{'M', 'Z'})) return "PE/COFF executable";
        if (startsWith(bytes, new byte[]{0x7F, 'E', 'L', 'F'})) return "ELF executable";
        if (startsWith(bytes, new byte[]{(byte) 0xCA, (byte) 0xFE, (byte) 0xBA, (byte) 0xBE})) {
            return "Java class file";
        }
        if (startsWith(bytes, new byte[]{(byte) 0xFE, (byte) 0xED, (byte) 0xFA, (byte) 0xCE})
                || startsWith(bytes, new byte[]{(byte) 0xCF, (byte) 0xFA, (byte) 0xED, (byte) 0xFE})) {
            return "Mach-O executable";
        }
        if (startsWith(bytes, new byte[]{'#', '!'})) return "script with interpreter directive";
        return null;
    }

    private static boolean startsWith(byte[] bytes, byte[] magic) {
        if (bytes.length < magic.length) return false;
        for (int i = 0; i < magic.length; i++) {
            if (bytes[i] != magic[i]) return false;
        }
        return true;
    }
}

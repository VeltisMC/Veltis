package org.veltismc.security.resourceguard.inspection;

import java.util.Locale;
import org.veltismc.security.resourceguard.model.Confidence;
import org.veltismc.security.resourceguard.model.DetectionFinding;
import org.veltismc.security.resourceguard.model.Severity;

/** Checks image headers and dimensions without decoding image data. */
public final class TextureInspector {

    private static final int MAX_DIMENSION = 16_384;
    private static final long MAX_TEXTURE_BYTES = 16L * 1024 * 1024;
    private static final byte[] PNG_MAGIC = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
    private static final byte[] JPEG_MAGIC = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF};

    private final InspectionContext context;

    public TextureInspector(InspectionContext context) {
        this.context = context;
    }

    public void inspect(String path, byte[] bytes) {
        String lower = path.toLowerCase(Locale.ROOT);
        boolean image = lower.endsWith(".png") || lower.endsWith(".jpg")
                || lower.endsWith(".jpeg") || lower.endsWith(".gif");
        if (!image) return;
        if (bytes.length > MAX_TEXTURE_BYTES) {
            context.add(new DetectionFinding("VRG-RP-008", Severity.MEDIUM, Confidence.HIGH,
                    path, "texture exceeds " + MAX_TEXTURE_BYTES + " bytes", "VRG-CONTENT-OVERSIZED"));
            return;
        }
        if (startsWith(bytes, PNG_MAGIC) && bytes.length >= 24) {
            checkDimensions(path, be32(bytes, 16), be32(bytes, 20));
            return;
        }
        if (startsWith(bytes, JPEG_MAGIC)) {
            int[] dimensions = jpegDimensions(bytes);
            if (dimensions != null) {
                checkDimensions(path, dimensions[0], dimensions[1]);
            }
            return;
        }
        if (startsWith(bytes, new byte[]{'G', 'I', 'F', '8'}) && bytes.length >= 10) {
            checkDimensions(path, u16(bytes, 6), u16(bytes, 8));
            return;
        }
        context.add(new DetectionFinding("VRG-RP-009", Severity.INFO, Confidence.MEDIUM,
                path, "unrecognised image header; format left unverified", "VRG-CONTENT-IMAGE"));
    }

    private void checkDimensions(String path, int width, int height) {
        if (width <= 0 || height <= 0 || width > MAX_DIMENSION || height > MAX_DIMENSION) {
            context.add(new DetectionFinding("VRG-RP-010", Severity.HIGH, Confidence.HIGH,
                    path, "texture dimensions " + width + "x" + height
                    + " are invalid or exceed " + MAX_DIMENSION, "VRG-CONTENT-TEXTURE"));
        }
    }

    private static int[] jpegDimensions(byte[] bytes) {
        int p = 2;
        while (p + 9 < bytes.length) {
            if (bytes[p] != (byte) 0xFF) {
                p++;
                continue;
            }
            int marker = bytes[p + 1] & 0xFF;
            if (marker == 0xD8 || marker == 0xD9 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                p += 2;
                continue;
            }
            int length = ((bytes[p + 2] & 0xFF) << 8) | (bytes[p + 3] & 0xFF);
            if (length < 2 || p + 2 + length > bytes.length) return null;
            if ((marker >= 0xC0 && marker <= 0xC3) || (marker >= 0xC5 && marker <= 0xC7)
                    || (marker >= 0xC9 && marker <= 0xCB) || (marker >= 0xCD && marker <= 0xCF)) {
                int height = ((bytes[p + 5] & 0xFF) << 8) | (bytes[p + 6] & 0xFF);
                int width = ((bytes[p + 7] & 0xFF) << 8) | (bytes[p + 8] & 0xFF);
                return new int[]{width, height};
            }
            p += 2 + length;
        }
        return null;
    }

    private static boolean startsWith(byte[] bytes, byte[] magic) {
        if (bytes.length < magic.length) return false;
        for (int i = 0; i < magic.length; i++) {
            if (bytes[i] != magic[i]) return false;
        }
        return true;
    }

    private static int be32(byte[] bytes, int p) {
        return ((bytes[p] & 0xFF) << 24) | ((bytes[p + 1] & 0xFF) << 16)
                | ((bytes[p + 2] & 0xFF) << 8) | (bytes[p + 3] & 0xFF);
    }

    private static int u16(byte[] bytes, int p) {
        return ((bytes[p] & 0xFF) << 8) | (bytes[p + 1] & 0xFF);
    }
}

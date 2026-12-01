package org.veltismc.security.resourceguard.font;

import java.util.Locale;
import org.veltismc.security.resourceguard.inspection.InspectionContext;
import org.veltismc.security.resourceguard.model.Confidence;
import org.veltismc.security.resourceguard.model.DetectionFinding;
import org.veltismc.security.resourceguard.model.Severity;

/** Entry point for font analysis. Unsupported formats are reported as unverified. */
public final class FontInspector {

    private final InspectionContext context;

    public FontInspector(InspectionContext context) {
        this.context = context;
    }

    public FontAnalysisResult inspect(String path, byte[] bytes) {
        String lower = path.toLowerCase(Locale.ROOT);
        boolean namedFont = lower.endsWith(".ttf") || lower.endsWith(".otf")
                || lower.endsWith(".ttc") || lower.endsWith(".woff") || lower.endsWith(".woff2");
        boolean magicFont = bytes.length >= 4
                && ((bytes[0] == 'O' && bytes[1] == 'T' && bytes[2] == 'T' && bytes[3] == 'O')
                || (bytes[0] == 't' && bytes[1] == 't' && bytes[2] == 'c' && bytes[3] == 'f')
                || (bytes[0] == 'w' && bytes[1] == 'O' && bytes[2] == 'F' && bytes[3] == 'F'));
        if (!namedFont && !magicFont) return null;

        if (bytes.length >= 4 && bytes[0] == 'w' && bytes[1] == 'O' && bytes[2] == 'F'
                && (bytes[3] == 'F' || bytes[3] == '2')) {
            context.add(new DetectionFinding("VRG-FONT-UNSUPPORTED", Severity.MEDIUM,
                    Confidence.MEDIUM, path, 0,
                    "WOFF/WOFF2 compressed fonts are left unverified", "VRG-FONT-UNSUPPORTED"));
            return new FontAnalysisResult(false, "WOFF", 0, 0, false);
        }
        try {
            SfntParser.Result font = new SfntParser(context).parse(bytes, path);
            if (font == null) {
                return new FontAnalysisResult(false, "unknown", 0, 0, false);
            }
            if (font.format().startsWith("OpenType")) {
                return new OpenTypeAnalyzer(context).analyze(font, path);
            }
            return new TrueTypeAnalyzer(context).analyze(font, path);
        } catch (InspectionContext.InspectionAbortedException e) {
            throw e;
        } catch (RuntimeException e) {
            context.add(new DetectionFinding("VRG-FONT-006", Severity.MEDIUM, Confidence.HIGH,
                    path, 0, "font parser failed safely: " + e.getClass().getSimpleName(),
                    "VRG-FONT-STRUCTURE"));
            return new FontAnalysisResult(false, "unknown", 0, 0, false);
        }
    }
}

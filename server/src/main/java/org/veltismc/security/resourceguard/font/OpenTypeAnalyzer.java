package org.veltismc.security.resourceguard.font;

import org.veltismc.security.resourceguard.inspection.InspectionContext;
import org.veltismc.security.resourceguard.model.Confidence;
import org.veltismc.security.resourceguard.model.DetectionFinding;
import org.veltismc.security.resourceguard.model.Severity;

/** Bounded validation for CFF-based OpenType fonts used in resource packs. */
public final class OpenTypeAnalyzer {

    private final InspectionContext context;

    public OpenTypeAnalyzer(InspectionContext context) {
        this.context = context;
    }

    public FontAnalysisResult analyze(SfntParser.Result font, String path) {
        FontTable cff = font.tables().get("CFF ");
        if (cff == null) {
            context.add(new DetectionFinding("VRG-FONT-UNSUPPORTED", Severity.MEDIUM,
                    Confidence.MEDIUM, path, font.baseOffset(),
                    "OpenType font has no supported CFF table; left unverified",
                    "VRG-FONT-UNSUPPORTED"));
            return new FontAnalysisResult(false, font.format(), font.tables().size(), 0,
                    font.collection());
        }
        byte[] data = cff.data();
        if (data.length < 4) {
            finding(path, cff.offset(), "truncated CFF header", "VRG-FONT-STRUCTURE",
                    Severity.HIGH);
            return new FontAnalysisResult(false, font.format(), font.tables().size(), 0,
                    font.collection());
        }
        int major = data[0] & 0xFF;
        int headerSize = data[2] & 0xFF;
        if (major != 1 || headerSize < 4 || headerSize > data.length) {
            finding(path, cff.offset(), "invalid CFF header", "VRG-FONT-STRUCTURE",
                    Severity.HIGH);
            return new FontAnalysisResult(false, font.format(), font.tables().size(), 0,
                    font.collection());
        }
        int nameCount = data[headerSize] & 0xFF;
        if (nameCount > 255 || 1L + headerSize + nameCount > data.length) {
            finding(path, cff.offset() + headerSize, "invalid CFF Name INDEX", "VRG-FONT-STRUCTURE",
                    Severity.MEDIUM);
        }
        return new FontAnalysisResult(true, font.format(), font.tables().size(), 0,
                font.collection());
    }

    private void finding(String path, long offset, String explanation, String ruleId,
                         Severity severity) {
        context.add(new DetectionFinding("VRG-FONT-001", severity, Confidence.HIGH, path,
                offset, explanation, ruleId));
    }
}

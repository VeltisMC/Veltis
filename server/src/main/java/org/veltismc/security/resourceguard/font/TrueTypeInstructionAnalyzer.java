package org.veltismc.security.resourceguard.font;

import org.veltismc.security.resourceguard.VRGConfig;
import org.veltismc.security.resourceguard.inspection.InspectionContext;
import org.veltismc.security.resourceguard.model.Confidence;
import org.veltismc.security.resourceguard.model.DetectionFinding;
import org.veltismc.security.resourceguard.model.Severity;

/**
 * Linear, non-executing TrueType instruction validator. It checks operand
 * availability, approximate branch targets and bounded complexity. It never
 * emulates the hinting virtual machine.
 */
public final class TrueTypeInstructionAnalyzer {

    private static final int CALL = 0x2D;
    private static final int CALLI = 0x2E;
    private static final int JMPR = 0x1C;

    private final InspectionContext context;
    private final VRGConfig config;
    private long totalInstructions;

    public TrueTypeInstructionAnalyzer(InspectionContext context) {
        this.context = context;
        this.config = context.config();
    }

    /** Returns the number of instructions examined, or -1 when the stream was truncated. */
    public long analyze(byte[] code, String table, long tableOffset, String path) {
        if (code.length == 0) return 0;
        int position = 0;
        long instructions = 0;
        long calls = 0;
        long jumps = 0;
        long recursionLikeCalls = 0;
        long largePushes = 0;
        long lastPush = -1;
        while (position < code.length) {
            context.checkActive();
            if (++instructions > config.maxFontInstructions()
                    || totalInstructions + instructions > config.maxFontInstructions()) {
                finding("VRG-FONT-004", Severity.HIGH, Confidence.HIGH, path,
                        tableOffset + position, "instruction complexity limit exceeded in " + table,
                        "VRG-FONT-INSTRUCTION-COMPLEXITY");
                return -1;
            }
            int opcode = code[position] & 0xFF;
            int absolute = position;
            position++;
            int operandBytes = operandLength(opcode, code, position);
            if (operandBytes < 0) {
                finding("VRG-FONT-003", Severity.HIGH, Confidence.HIGH, path,
                        tableOffset + absolute, "truncated instruction operands in " + table,
                        "VRG-FONT-INSTRUCTIONS");
                return -1;
            }
            if (position + operandBytes > code.length) {
                finding("VRG-FONT-003", Severity.HIGH, Confidence.HIGH, path,
                        tableOffset + absolute, "instruction operands extend past " + table,
                        "VRG-FONT-INSTRUCTIONS");
                return -1;
            }
            if (opcode >= 0xB0 && opcode <= 0xBF) {
                int count = opcode <= 0xB7 ? opcode - 0xB0 + 1 : (opcode - 0xB8 + 1) * 2;
                lastPush = readPush(code, position, count, opcode <= 0xB7);
                if (lastPush >= 0x8000) largePushes++;
            }
            if (opcode == CALL || opcode == CALLI || opcode == JMPR) {
                long target = opcode == CALLI ? absolute + lastPush : lastPush;
                if (lastPush >= 0 && (target < 0 || target >= code.length)) {
                    finding("VRG-FONT-003", Severity.HIGH, Confidence.HIGH, path,
                            tableOffset + absolute,
                            "instruction branch target outside " + table + ": " + target,
                            "VRG-FONT-INSTRUCTIONS");
                }
                if (opcode == CALL) {
                    calls++;
                    if (lastPush == 0 || lastPush == absolute) recursionLikeCalls++;
                } else {
                    jumps++;
                }
            }
            position += operandBytes;
        }
        if (calls + jumps > config.maxFontInstructions() / 2) {
            finding("VRG-FONT-004", Severity.HIGH, Confidence.HIGH, path, tableOffset,
                    "excessive control-flow instructions in " + table,
                    "VRG-FONT-INSTRUCTION-COMPLEXITY");
        }
        // Versioned indicator: repeated entry-point recursion plus large pushed
        // constants is a structural pattern seen in malicious hinting payloads.
        // It is deliberately not a confirmed-malicious verdict on its own.
        if (recursionLikeCalls >= 8 && largePushes >= 2) {
            finding("VRG-FONT-005", Severity.HIGH, Confidence.MEDIUM, path, tableOffset,
                    "versioned indicator VRG-FONT-005: recursive hinting control flow with large constants",
                    "VRG-FONT-KNOWN-INDICATOR");
        }
        totalInstructions += instructions;
        return instructions;
    }

    /** Operand byte count for supported instructions; -1 signals unknown length. */
    private static int operandLength(int opcode, byte[] code, int position) {
        if (opcode >= 0xB0 && opcode <= 0xB7) return opcode - 0xB0 + 1;
        if (opcode >= 0xB8 && opcode <= 0xBF) return (opcode - 0xB8 + 1) * 2;
        // A small set of instructions with explicitly encoded operands.
        return switch (opcode) {
            case 0x17 -> 1; // SLOOP
            case 0x1F, 0x20, 0x21 -> 1; // DELTAP1/2/3 point count
            case 0x2F -> 2; // INSTCTRL
            default -> 0;
        };
    }

    private static long readPush(byte[] code, int position, int count, boolean bytes) {
        long value = 0;
        if (bytes) {
            for (int i = 0; i < count && position + i < code.length; i++) {
                value = code[position + i] & 0xFF;
            }
        } else {
            for (int i = 0; i < count && position + i * 2 + 1 < code.length; i++) {
                int high = code[position + i * 2] & 0xFF;
                int low = code[position + i * 2 + 1] & 0xFF;
                value = (short) ((high << 8) | low);
            }
        }
        return value;
    }

    private void finding(String id, Severity severity, Confidence confidence, String path,
                         long offset, String explanation, String ruleId) {
        context.add(new DetectionFinding(id, severity, confidence, path, offset, explanation, ruleId));
    }
}

package org.veltismc.security.resourceguard.font;

/** Summary metadata for a parsed font; findings themselves live in the inspection context. */
public record FontAnalysisResult(boolean supported, String format, int tableCount,
                                 long instructionCount, boolean collection) {
}

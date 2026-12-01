package org.veltismc.security.resourceguard.inspection;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.veltismc.security.resourceguard.VRGConfig;
import org.veltismc.security.resourceguard.model.Confidence;
import org.veltismc.security.resourceguard.model.DetectionFinding;
import org.veltismc.security.resourceguard.model.Severity;

/** Bounded, cancellation-aware collection of findings for one scan. */
public final class InspectionContext {

    private static final int MAX_FINDINGS = 512;

    private final VRGConfig config;
    private final List<DetectionFinding> findings = new ArrayList<>();
    private final AtomicBoolean overflowReported = new AtomicBoolean();
    private volatile boolean cancelled;

    public InspectionContext(VRGConfig config) {
        this.config = config;
    }

    public VRGConfig config() {
        return config;
    }

    public void add(DetectionFinding finding) {
        synchronized (findings) {
            if (findings.size() >= MAX_FINDINGS) {
                if (overflowReported.compareAndSet(false, true)) {
                    findings.add(new DetectionFinding("VRG-SCAN-003", Severity.HIGH,
                            Confidence.HIGH, "<scanner>",
                            "finding limit exceeded; the verdict is incomplete",
                            "VRG-SCAN-INCOMPLETE"));
                }
                return;
            }
            findings.add(finding);
        }
    }

    public List<DetectionFinding> findings() {
        synchronized (findings) {
            return List.copyOf(findings);
        }
    }

    public void cancel() {
        cancelled = true;
    }

    public boolean isCancelled() {
        return cancelled || Thread.currentThread().isInterrupted();
    }

    /** Called inside tight parsing loops; aborts work as soon as a limit or timeout hits. */
    public void checkActive() {
        if (isCancelled()) {
            throw new InspectionAbortedException("scan cancelled or timed out");
        }
    }

    public static final class InspectionAbortedException extends RuntimeException {
        public InspectionAbortedException(String message) {
            super(message);
        }
    }
}

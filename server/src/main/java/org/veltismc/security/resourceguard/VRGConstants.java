package org.veltismc.security.resourceguard;

/** Stable identifiers shared by VRG's scanner, policy engine and audit trail. */
public final class VRGConstants {

    /** Bumped whenever scanning behaviour changes in a security-relevant way. */
    public static final String SCANNER_VERSION = "1.0.0";
    /** Bumped whenever font parsing or instruction analysis changes. */
    public static final String FONT_ANALYZER_VERSION = "1.0.0";
    /** Bumped whenever the default risk policy changes. */
    public static final String POLICY_VERSION = "1.0.0";

    public static final String CONFIG_FILE = "resource-guard.properties";
    public static final String SECURITY_DIR = "security/vrg";
    public static final String STAGED_DIR = SECURITY_DIR + "/staged";
    public static final String QUARANTINE_DIR = SECURITY_DIR + "/quarantine";
    public static final String REPORTS_DIR = SECURITY_DIR + "/reports";
    public static final String RULES_DIR = SECURITY_DIR + "/rules";
    public static final String AUDIT_LOG = "logs/vrg/security-audit.log";

    public static final String PERM_STATUS = "veltis.vrg.status";
    public static final String PERM_SCAN = "veltis.vrg.scan";
    public static final String PERM_INSPECT = "veltis.vrg.inspect";
    public static final String PERM_QUARANTINE_VIEW = "veltis.vrg.quarantine.view";
    public static final String PERM_QUARANTINE_APPROVE = "veltis.vrg.quarantine.approve";
    public static final String PERM_QUARANTINE_REJECT = "veltis.vrg.quarantine.reject";
    public static final String PERM_RULES_RELOAD = "veltis.vrg.rules.reload";

    private VRGConstants() {
    }
}
